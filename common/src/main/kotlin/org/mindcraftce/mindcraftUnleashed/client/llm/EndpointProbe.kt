package org.mindcraftce.mindcraftUnleashed.client.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.CallerTaggedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter

// short health check completion against an endpoint, billed to SpendMeter
object EndpointProbe {
    const val MAX_TOKENS = 64
    private const val TIMEOUT_SECONDS = 30

    suspend fun run(config: LlmConfig, meter: SpendMeter, create: (LlmConfig) -> LlmClient = { LlmProvider.create(it) }): JsonObject {
        val label = "${config.provider}/${config.model}"
        fun failed(error: String, latencyMs: Long? = null) = buildJsonObject {
            put("ok", false)
            put("model", label)
            put("error", scrub(error, config.apiKey))
            latencyMs?.let { put("latencyMs", it) }
        }
        if (LlmProviders.kindOf(config.provider) == LlmProviders.Kind.REPLAY) return failed("a replay transcript has no endpoint to test")
        if (meter.paused) return failed("the LLM budget is used up; raise or reset it first")
        val probe = config.copy(
            maxTokens = MAX_TOKENS,
            timeoutSeconds = config.timeoutSeconds.coerceIn(5, TIMEOUT_SECONDS),
            maxRetries = 0,
            record = "",
            replay = "",
            budget = null,
        )
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        return try {
            val client = CallerTaggedLlmClient(BudgetedLlmClient(create(probe), meter), LlmCaller("probe"))
            val response = withTimeout((TIMEOUT_SECONDS + 5) * 1000L) {
                client.chatCompletion(listOf(ChatMessage("user", "Reply with the single word OK.")), maxTokens = MAX_TOKENS)
            }
            when {
                response.finishReason == BudgetedLlmClient.PAUSED -> failed("the LLM budget is used up; raise or reset it first")
                response.isError -> failed(response.content?.lineSequence()?.firstOrNull()?.take(300) ?: "request failed", elapsed())
                else -> buildJsonObject {
                    put("ok", true)
                    put("model", label)
                    put("latencyMs", elapsed())
                    put("reply", scrub(response.content.orEmpty().trim().take(80), config.apiKey))
                    response.finishReason?.let { put("finishReason", it) }
                    response.usage?.let { u ->
                        put("tokens", u.promptTokens + u.completionTokens)
                        u.costUsd?.let { put("costUsd", it) }
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            failed("no reply within ${TIMEOUT_SECONDS + 5} s", elapsed())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e.message ?: e.toString(), elapsed())
        }
    }

    private val JWT_RE = Regex("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]*")
    private val ANDY_KEY_RE = Regex("\\bandy_(?:bot_)?[A-Za-z0-9_-]{12,}")

    // error bodies sometimes echo the key or bearer token back
    fun scrub(text: String, apiKey: String): String {
        var out = if (apiKey.length < 6) text else text.replace(apiKey, "***")
        out = JWT_RE.replace(out, "***")
        out = ANDY_KEY_RE.replace(out, "andy_***")
        return out
    }
}
