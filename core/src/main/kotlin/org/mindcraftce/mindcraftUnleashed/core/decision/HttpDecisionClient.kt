package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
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
    private val timeoutMs: Long
) : DecisionClient {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build()

    override suspend fun decide(request: DecisionRequest): DecisionResult {
        val httpRequest = HttpRequest.newBuilder(URI.create(url))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://github.com/mindcraft-ce/mindcraft-unleashed")
            .header("X-Title", "Mindcraft Unleashed")
            .timeout(Duration.ofMillis(timeoutMs))
            .POST(HttpRequest.BodyPublishers.ofString(provider.body(model, request)))
            .build()
        val response = runInterruptible(Dispatchers.IO) { http.send(httpRequest, HttpResponse.BodyHandlers.ofString()) }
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
            if (key.isBlank()) return null to "no API key: set decisions.apiKey or ${provider.apiKeyEnv}"
            val model = config.model.ifBlank { provider.defaultModel }
            return HttpDecisionClient(provider, model, key, config.url.ifBlank { provider.url }, config.timeoutMs) to null
        }
    }
}
