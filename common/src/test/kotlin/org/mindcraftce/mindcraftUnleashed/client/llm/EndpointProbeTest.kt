package org.mindcraftce.mindcraftUnleashed.client.llm

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter

class EndpointProbeTest {
    private class Meter(override var paused: Boolean = false) : SpendMeter {
        var tokens = 0
        override fun record(costUsd: Double?, tokens: Int) { this.tokens += tokens }
    }

    private fun client(response: LlmResponse, seen: MutableList<LlmConfig>? = null): (LlmConfig) -> LlmClient = { cfg ->
        seen?.add(cfg)
        object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = response
        }
    }

    private val config = LlmConfig(provider = "openrouter", model = "m", apiKey = "sk-very-secret", maxTokens = 8192, maxRetries = 3)

    @Test
    fun successfulProbeRecordsUsage() = runBlocking {
        val meter = Meter()
        val seen = mutableListOf<LlmConfig>()
        val out = EndpointProbe.run(config, meter, client(LlmResponse("OK", null, "stop", Usage(promptTokens = 12, completionTokens = 1)), seen))
        assertTrue(out["ok"]!!.jsonPrimitive.boolean)
        assertEquals("OK", out["reply"]!!.jsonPrimitive.content)
        assertEquals(13, meter.tokens)
        assertEquals(EndpointProbe.MAX_TOKENS, seen.single().maxTokens)
        assertEquals(0, seen.single().maxRetries)
    }

    @Test
    fun redactsApiKeyInErrors() = runBlocking {
        val err = EndpointProbe.run(config, Meter(), client(LlmResponse("HTTP 401: bad key sk-very-secret", null, "error", null)))
        assertFalse(err["ok"]!!.jsonPrimitive.boolean)
        assertEquals("HTTP 401: bad key ***", err["error"]!!.jsonPrimitive.content)

        val calls = mutableListOf<LlmConfig>()
        val paused = EndpointProbe.run(config, Meter(paused = true), client(LlmResponse("OK", null, "stop", null), calls))
        assertFalse(paused["ok"]!!.jsonPrimitive.boolean)
        assertTrue(calls.isEmpty())
    }
}
