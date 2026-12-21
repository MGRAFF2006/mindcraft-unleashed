package org.mindcraftce.mindcraftUnleashed.core.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetGuard
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.CallerTaggedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage

// Only the browser owns thread history. This service has no agent, tools or event bus.
internal class PlanningService(private val budget: BudgetGuard, private val create: (LlmConfig) -> LlmClient) {
    @Serializable private data class Message(val role: String, val content: String)
    @Serializable private data class Request(val messages: List<Message>)
    data class Result(val status: Int, val body: JsonObject)

    private val busy = Mutex()
    private var cached: Pair<LlmConfig, LlmClient>? = null

    suspend fun plan(config: LlmConfig, body: ByteArray): Result {
        if (body.size > MAX_BYTES) return error(413, "Planning request too large.")
        val turns = try {
            Json.decodeFromString<Request>(body.decodeToString(throwOnInvalidSequence = true)).messages
        } catch (_: IllegalArgumentException) {
            return error(400, "Expected a list of text messages.")
        } catch (_: java.nio.charset.CharacterCodingException) {
            return error(400, "Expected UTF-8 text.")
        }
        if (turns.size !in 1..31 || turns.size % 2 == 0 || turns.sumOf { it.content.length } > 32_000) {
            return error(400, "Send up to 31 messages and 32,000 characters, ending with your question.")
        }
        val messages = mutableListOf(ChatMessage("system", PROMPT))
        for ((i, turn) in turns.withIndex()) {
            val role = if (i % 2 == 0) "user" else "assistant"
            if (turn.role != role || turn.content.isBlank()) return error(400, "Expected alternating user and assistant text.")
            messages += ChatMessage(role, turn.content)
        }

        // ACP agents can run external tools even without schemas. Replay consumes the main recording.
        when (LlmProviders.kindOf(config.provider)) {
            LlmProviders.Kind.ACP, LlmProviders.Kind.REPLAY ->
                return error(409, "Planning requires an HTTP model. ACP and replay cannot run isolated plans.")
            else -> Unit
        }
        if (!busy.tryLock()) return error(429, "Another planning request is running. Try again shortly.")
        try {
            val timeout = config.timeoutSeconds.coerceIn(1, 120)
            val settings = config.copy(
                maxTokens = config.maxTokens.coerceIn(1, 2048), maxRetries = 0, timeoutSeconds = timeout,
                record = "", replay = "", dataLogAllowed = false, acpExposeTools = false
            )
            val client = cached?.takeIf { it.first == settings }?.second ?: run {
                val metered = BudgetedLlmClient(create(settings), budget.quietMeter)
                CallerTaggedLlmClient(metered, LlmCaller("planner")).also { cached = settings to it }
            }
            val response = withTimeout(timeout * 1000L) { client.chatCompletion(messages) }
            if (response.finishReason == BudgetedLlmClient.PAUSED) return error(429, "The model budget is exhausted.")
            val reply = response.content?.trim()
            if (response.isError || reply.isNullOrEmpty() || !response.toolCalls.isNullOrEmpty()) {
                return error(502, "The model did not return a text plan. Check the model settings and retry.")
            }
            return Result(200, buildJsonObject { put("reply", reply) })
        } catch (_: TimeoutCancellationException) {
            return error(504, "The planner timed out. Try again.")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Provider failures can contain credentials and request bodies.
            return error(502, "Planning failed. Check the model settings and retry.")
        } finally {
            busy.unlock()
        }
    }

    private fun error(status: Int, message: String) = Result(status, buildJsonObject { put("error", message) })

    companion object {
        const val MAX_BYTES = 200_000 // 32,000 JSON-escaped UTF-16 code units plus message envelopes
        private const val PROMPT = "Help plan a Minecraft task. You can only advise. You have no game state, tools or " +
            "connection to the player. Never claim to perform actions. Ask for missing details where needed. " +
            "Suggest concise, practical steps in the user's language. The user decides what to send to the player."
    }
}
