package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCall
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.MindcraftClient.Companion.envelope
import org.mindcraftce.mindcraftUnleashed.core.llm.MindcraftClient.Companion.protocolHeaders
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

class MindcraftDecisionClient(
    private val config: DecisionConfig,
    private val apiKey: String,
    private val caller: LlmCaller,
) : DecisionClient {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(config.timeoutMs)).build()
    private val base = config.url.trim().trimEnd('/')

    internal fun urlFor(kind: String) = "$base/mindcraft/v1/decision/${kind.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "unknown" }}"

    internal fun body(request: DecisionRequest, call: LlmCall) = DecisionWire.encodeMindcraft(config.model, request, caller.frameSource) {
        envelope(call, request.purpose, config.dataLogAllowed)
    }

    override suspend fun decide(request: DecisionRequest): DecisionResult {
        val call = LlmCall(caller, UUID.randomUUID().toString())
        val httpRequest = HttpRequest.newBuilder(URI.create(urlFor(request.purpose)))
            .protocolHeaders(call, config.dataLogAllowed, apiKey)
            .header("X-Mindcraft-Decision", request.purpose)
            .header("Accept", "application/json")
            .timeout(Duration.ofMillis(config.timeoutMs))
            .POST(HttpRequest.BodyPublishers.ofString(body(request, call).toString()))
            .build()
        val response = runInterruptible(Dispatchers.IO) { http.send(httpRequest, HttpResponse.BodyHandlers.ofString()) }
        if (response.statusCode() !in 200..299) throw IOException("HTTP ${response.statusCode()}: ${response.body().take(300)}")
        return DecisionWire.decodeMindcraft(response.body(), request.questions)
    }
}
