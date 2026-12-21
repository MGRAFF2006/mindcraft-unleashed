package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.slf4j.LoggerFactory
import java.io.BufferedReader
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class LlmCall(val caller: LlmCaller, val requestId: String)

object RetryPolicy {
    val DEFAULT_RETRYABLE = setOf(429, 500, 502, 503)

    fun backoffMs(attempt: Int): Long = (1L shl attempt) * 1000L

    fun shouldRetry(status: Int, attempt: Int, maxRetries: Int, retryable: Set<Int> = DEFAULT_RETRYABLE): Boolean =
        status in retryable && attempt < maxRetries
}

abstract class HttpLlmClient(
    protected val config: LlmConfig,
    protected val tuning: LlmTuning = LlmTuning.NONE
) : LlmClient {
    protected val logger = LoggerFactory.getLogger("MindcraftLLM")

    private val httpClient: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()

    internal abstract fun requestUrl(): String

    internal abstract fun buildRequestBody(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        stream: Boolean
    ): JsonObject

    protected open fun headers(): Map<String, String> = emptyMap()

    protected open fun headers(call: LlmCall): Map<String, String> = headers()

    protected open fun refreshAuthOnUnauthorized(failedRequest: HttpRequest): Boolean = false

    internal abstract fun parseResponse(responseText: String): LlmResponse

    internal open fun parseStreamResponse(reader: BufferedReader, onToken: ((String) -> Unit)?): LlmResponse =
        throw UnsupportedOperationException("$providerName does not stream")

    protected open val supportsStreaming: Boolean = true

    protected open fun buildRequest(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, stream: Boolean, call: LlmCall
    ): HttpRequest = HttpRequest.newBuilder(URI.create(requestUrl()))
        .header("Content-Type", "application/json")
        .timeout(Duration.ofSeconds(config.timeoutSeconds.toLong()))
        .POST(HttpRequest.BodyPublishers.ofString(buildRequestBody(messages, tools, temperature, maxTokens, stream).toString()))
        .apply { this@HttpLlmClient.headers(call).forEach { (k, v) -> header(k, v) } }
        .build()

    protected open val retryableStatuses: Set<Int> = RetryPolicy.DEFAULT_RETRYABLE

    protected fun logEndpoint(target: String, vararg details: Pair<String, Any?>) {
        val extra = (details.toList() + ("apiKey" to if (config.apiKey.isNotBlank()) "set" else "none"))
            .joinToString(", ") { "${it.first}=${it.second}" }
        logger.info("LLM endpoint [$providerName]: POST $target  ($extra)")
    }

    final override suspend fun chatCompletion(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        onToken: ((String) -> Unit)?
    ): LlmResponse {
        val stream = onToken != null && supportsStreaming
        val startedNs = System.nanoTime()
        val firstTokenNs = AtomicLong()
        val timedOnToken = onToken?.let { cb ->
            { chunk: String ->
                firstTokenNs.compareAndSet(0, System.nanoTime())
                cb(chunk)
            }
        }
        val call = LlmCall(LlmCaller.current() ?: LlmCaller(tuning.loop ?: "unknown"), UUID.randomUUID().toString())
        var request = runInterruptible(Dispatchers.IO) { buildRequest(messages, tools, temperature, maxTokens, stream, call) }
        val url = request.uri().toString()

        val maxRetries = config.maxRetries.coerceAtLeast(0)
        var attempt = 0
        var refreshedAuth = false
        while (attempt <= maxRetries) {
            try {
                val (status, errorText, response) = runInterruptible(Dispatchers.IO) {
                    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream())
                    val reader = response.body().bufferedReader()
                    when {
                        response.statusCode() !in 200..299 -> Triple(response.statusCode(), reader.use { it.readText() }, null)
                        stream -> Triple(200, null, parseStreamResponse(reader, timedOnToken))
                        else -> Triple(200, null, parseResponse(reader.use { it.readText() }))
                    }
                }
                if (response != null) return response.measured(startedNs, firstTokenNs.get())
                if (status == 401 && !refreshedAuth && runInterruptible(Dispatchers.IO) { refreshAuthOnUnauthorized(request) }) {
                    refreshedAuth = true
                    request = runInterruptible(Dispatchers.IO) { buildRequest(messages, tools, temperature, maxTokens, stream, call) }
                    continue
                }
                if (!RetryPolicy.shouldRetry(status, attempt, maxRetries, retryableStatuses)) {
                    // A provider can echo a private planning transcript or credentials on failure.
                    if (call.caller.role == "planner") return LlmResponse.error("HTTP $status")
                    logger.error("$providerName request to $url failed: $status - ${errorText?.take(500)}")
                    return LlmResponse.error("$status - $errorText")
                }
                logger.warn("$providerName request failed ($status), retrying in ${RetryPolicy.backoffMs(attempt)}ms...")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == maxRetries) {
                    if (call.caller.role == "planner") return LlmResponse.error("Planning request failed")
                    logger.error("$providerName request failed after ${attempt + 1} attempts", e)
                    return LlmResponse.error(e.message)
                }
                logger.warn("$providerName request exception: ${e.message}, retrying in ${RetryPolicy.backoffMs(attempt)}ms...")
            }
            delay(RetryPolicy.backoffMs(attempt))
            attempt++
        }
        error("unreachable")
    }

    private fun LlmResponse.measured(startedNs: Long, firstTokenNs: Long): LlmResponse = copy(usage = (usage ?: Usage()).copy(
        latencyMs = (System.nanoTime() - startedNs) / 1_000_000,
        timeToFirstTokenMs = firstTokenNs.takeIf { it != 0L }?.let { (it - startedNs) / 1_000_000 }
    ).priced(config.pricing))
}
