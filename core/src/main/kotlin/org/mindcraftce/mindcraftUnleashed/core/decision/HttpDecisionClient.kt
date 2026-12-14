package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAuth
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

enum class DecisionProvider(
    val id: String,
    val url: String,
    val defaultModel: String,
    val apiKeyEnv: String,
    private val encode: (String, DecisionRequest) -> JsonObject,
    private val decode: (String, Map<String, Question>) -> DecisionResult
) {
    ANDY("andy", "https://andy.mindcraft-ce.com/api/v1/decisions", "auto", "ANDY_API_KEY",
        { m, r -> DecisionWire.encodeSystemOne(m, r, DecisionWire.ImageMode.CONTENT_PARTS) }, DecisionWire::decodeSystemOne),
    OPENROUTER("openrouter", "https://openrouter.ai/api/alpha/decisions", "~typesafe/jev-latest", "OPENROUTER_API_KEY",
        { m, r -> DecisionWire.encodeSystemOne(m, r, DecisionWire.ImageMode.CONTENT_PARTS) }, DecisionWire::decodeSystemOne),
    TYPESAFE("typesafe", "https://api.typesafe.ai/v1/systemone", "jev-latest", "TYPESAFE_API_KEY",
        { m, r -> DecisionWire.encodeSystemOne(m, r, DecisionWire.ImageMode.ASSETS) }, DecisionWire::decodeSystemOne),
    OPENAI("openai", "https://api.openai.com/v1/decisions", "gpt-6-luna", "OPENAI_API_KEY",
        DecisionWire::encodeOpenAi, DecisionWire::decodeOpenAi),
    MINDCRAFT("mindcraft", "", "", "MINDCRAFT_API_KEY",
        { m, r -> DecisionWire.encodeMindcraft(m, r, null) }, DecisionWire::decodeMindcraft);

    fun body(model: String, request: DecisionRequest): String = encode(model, request).toString()
    fun parse(body: String, questions: Map<String, Question>): DecisionResult = decode(body, questions)

    companion object {
        fun find(id: String): DecisionProvider? = entries.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
    }
}

class HttpDecisionClient(
    private val provider: DecisionProvider,
    private val model: String,
    private val apiKey: String,
    private val url: String,
    private val timeoutMs: Long,
    private val caller: LlmCaller = LlmCaller("decision"),
    private val dataLogAllowed: Boolean = false,
) : DecisionClient {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build()

    private fun buildRequest(request: DecisionRequest, token: String): HttpRequest {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofMillis(timeoutMs))
            .POST(HttpRequest.BodyPublishers.ofString(provider.body(model, request)))
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        if (provider == DecisionProvider.ANDY) {
            builder.header("X-Title", AndyAuth.CLIENT_TITLE)
            caller.role.trim().takeIf { it.isNotEmpty() }?.let { builder.header("X-Mindcraft-Agent-Type", it) }
            AndyAuth.sanitizeSessionId(caller.session)?.let { builder.header("X-Mindcraft-Session-Id", it) }
            if (dataLogAllowed) builder.header("X-Mindcraft-Data-Log", "allowed")
        } else {
            builder.header("HTTP-Referer", "https://github.com/mindcraft-ce/mindcraft-unleashed")
            builder.header("X-Title", "Mindcraft Unleashed")
        }
        return builder.build()
    }

    override suspend fun decide(request: DecisionRequest): DecisionResult {
        val initialToken = apiKey.trim().ifEmpty {
            if (provider == DecisionProvider.ANDY) runInterruptible(Dispatchers.IO) { AndyAuth.validAccessToken(url).orEmpty() } else ""
        }
        var response = runInterruptible(Dispatchers.IO) { http.send(buildRequest(request, initialToken), HttpResponse.BodyHandlers.ofString()) }
        if (response.statusCode() == 401 && provider == DecisionProvider.ANDY && apiKey.isBlank() && initialToken.isNotBlank()) {
            val refreshed = runInterruptible(Dispatchers.IO) {
                AndyAuth.validAccessToken(url, forceRefresh = true, failedToken = initialToken)
            }
            if (!refreshed.isNullOrBlank()) {
                response = runInterruptible(Dispatchers.IO) { http.send(buildRequest(request, refreshed), HttpResponse.BodyHandlers.ofString()) }
            }
        }
        if (response.statusCode() !in 200..299) throw IOException("HTTP ${response.statusCode()}: ${response.body().take(300)}")
        return provider.parse(response.body(), request.questions)
    }

    companion object {
        fun create(
            config: DecisionConfig, caller: LlmCaller = LlmCaller("decision"), env: (String) -> String? = System::getenv
        ): Pair<DecisionClient?, String?> {
            val provider = DecisionProvider.find(config.provider)
                ?: return null to "unknown decisions.provider '${config.provider}' (use ${DecisionProvider.entries.joinToString { it.id }})"
            val key = config.apiKey.ifBlank { env(provider.apiKeyEnv).orEmpty() }
            if (provider == DecisionProvider.MINDCRAFT) {
                if (config.url.isBlank()) return null to "provider 'mindcraft' needs decisions.url (your server's root URL)"
                return MindcraftDecisionClient(config, key, caller) to null
            }
            val url = config.url.ifBlank { provider.url }
            if (provider != DecisionProvider.ANDY && key.isBlank()) {
                return null to "no API key: set decisions.apiKey or ${provider.apiKeyEnv}"
            }
            val model = config.model.ifBlank { provider.defaultModel }
            return HttpDecisionClient(provider, model, key, url, config.timeoutMs, caller, config.dataLogAllowed) to null
        }
    }
}
