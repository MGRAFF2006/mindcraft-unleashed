package org.mindcraftce.mindcraftUnleashed.core.llm

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmPricing
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import java.net.InetSocketAddress

class LlmClientParsingTest {
    private val openAi = OpenAiClient(LlmConfig(provider = "ollama"))
    private val claude = ClaudeClient(LlmConfig(provider = "claude"))
    private val gemini = GeminiClient(LlmConfig(provider = "gemini"))

    private val messages = listOf(
        ChatMessage("system", "rules"),
        ChatMessage("system", "Previous conversation summary: x"),
        ChatMessage("user", "hi")
    )

    @Test
    fun testOpenaiParsesContent() {
        val r = openAi.parseResponse("""{"choices":[{"finish_reason":"tool_calls","message":{"content":"ok","reasoning":"think",
            "tool_calls":[{"id":"c1","type":"function","function":{"name":"goTo","arguments":"{\"x\":1}"}}]}}],
            "usage":{"prompt_tokens":10,"completion_tokens":3}}""")
        assertEquals("ok", r.content)
        assertEquals("think", r.reasoning)
        assertEquals("goTo", r.toolCalls!!.single().function.name)
        assertEquals("{\"x\":1}", r.toolCalls.single().function.arguments)
        assertEquals(10, r.usage!!.promptTokens)
        assertEquals("tool_calls", r.finishReason)
    }

    @Test
    fun openaiStreamAssemblesDeltas() {
        val tokens = mutableListOf<String>()
        val sse = """
            data: {"choices":[{"delta":{"reasoning_content":"hm"}}]}
            data: {"choices":[{"delta":{"content":"Hel"}}]}
            : keep-alive
            data: {"choices":[{"delta":{"content":"lo"}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a","function":{"name":"mine","arguments":"{\"b\""}}]}}]}
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":":2}"}}]},"finish_reason":"tool_calls"}]}
            data: {"choices":[],"usage":{"prompt_tokens":5,"completion_tokens":7}}
            data: [DONE]
        """.trimIndent()
        val r = openAi.parseStreamResponse(sse.reader().buffered()) { tokens += it }
        assertEquals("Hello", r.content)
        assertEquals("hm", r.reasoning)
        assertEquals(listOf("hm", "Hel", "lo"), tokens)
        assertEquals("{\"b\":2}", r.toolCalls!!.single().function.arguments)
        assertEquals(7, r.usage!!.completionTokens)
        assertEquals("tool_calls", r.finishReason)
    }

    @Test
    fun claudeJoinsEveryTextBlock() {
        val r = claude.parseResponse("""{"stop_reason":"end_turn","content":[{"type":"thinking","thinking":"t"},
            {"type":"text","text":"a"},{"type":"tool_use","id":"u1","name":"look","input":{"r":3}},{"type":"text","text":"b"}],
            "usage":{"input_tokens":4,"output_tokens":2}}""")
        assertEquals("ab", r.content)
        assertEquals("t", r.reasoning)
        assertEquals("""{"r":3}""", r.toolCalls!!.single().function.arguments)
        assertEquals("stop", r.finishReason)
    }

    @Test
    fun claudeStreamCollectsText() {
        val sse = """
            event: message_start
            data: {"type":"message_start","message":{"usage":{"input_tokens":9}}}
            data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"why"}}
            data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"go"}}
            data: {"type":"content_block_start","content_block":{"type":"tool_use","id":"t1","name":"dig"}}
            data: {"type":"content_block_delta","delta":{"type":"input_json_delta","partial_json":"{\"d\":1}"}}
            data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":3}}
        """.trimIndent()
        val r = claude.parseStreamResponse(sse.reader().buffered(), null)
        assertEquals("go", r.content)
        assertEquals("why", r.reasoning)
        assertEquals("dig", r.toolCalls!!.single().function.name)
        assertEquals("{\"d\":1}", r.toolCalls.single().function.arguments)
        assertEquals("tool_calls", r.finishReason)
        assertEquals(9, r.usage!!.promptTokens)
    }

    @Test
    fun geminiJoinsTextParts() {
        val r = gemini.parseResponse("""{"candidates":[{"finishReason":"STOP","content":{"parts":[
            {"text":"plan","thought":true},{"text":"one "},{"text":"two"},{"functionCall":{"name":"eat","args":{}}}]}}],
            "usageMetadata":{"promptTokenCount":8,"candidatesTokenCount":1}}""")
        assertEquals("one two", r.content)
        assertEquals("plan", r.reasoning)
        assertEquals("eat", r.toolCalls!!.single().function.name)
        assertEquals("stop", r.finishReason)
    }

    @Test
    fun testMissingCandidates() {
        assertNull(openAi.parseResponse("{}").content)
        assertNull(claude.parseResponse("{}").content)
        assertNull(gemini.parseResponse("{}").content)
    }

    @Test
    fun testSingleSystemProvidersReceiveEverySystemMessage() {
        val claudeBody = claude.buildRequestBody(messages, null, null, null, false)
        assertEquals(listOf("rules", "Previous conversation summary: x"),
            claudeBody["system"]!!.jsonArray.map { it.jsonObject["text"]!!.jsonPrimitive.content })
        assertEquals(1, claudeBody["messages"]!!.jsonArray.size)

        val geminiBody = gemini.buildRequestBody(messages, null, null, null, false)
        val system = geminiBody["system_instruction"]!!.jsonObject["parts"]!!.jsonArray.single().jsonObject
        assertEquals("rules\n\nPrevious conversation summary: x", system["text"]!!.jsonPrimitive.content)

        assertEquals(3, openAi.buildRequestBody(messages, null, null, null, false)["messages"]!!.jsonArray.size)
    }

    private val toolSchema = ToolSchema(function = ToolFunction("mine", "Mine blocks", buildJsonObject { put("type", "object") }))

    private fun JsonElement.cached() = jsonObject["cache_control"]?.jsonObject?.get("type")?.jsonPrimitive?.content == "ephemeral"

    @Test
    fun testClaudeCachesTools() {
        val conversation = listOf(
            ChatMessage("system", "identity and rules"),
            ChatMessage("user", "[BRAIN]: Begin the assigned task."),
            ChatMessage("assistant", toolCalls = listOf(ToolCall("t1", function = FunctionCall("mine", """{"block":"stone"}""")))),
            ChatMessage("tool", "Mined 3 stone", toolCallId = "t1", name = "mine"),
            ChatMessage("user", "=== CURRENT STATE ===")
        )
        val body = claude.buildRequestBody(conversation, listOf(toolSchema, toolSchema), null, null, false)

        val tools = body["tools"]!!.jsonArray
        assertEquals(listOf(false, true), tools.map { it.cached() })
        assertTrue(body["system"]!!.jsonArray.single().cached())

        val turns = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), turns.map { it["role"]!!.jsonPrimitive.content })
        val mergedUserBlocks = turns[2]["content"]!!.jsonArray
        assertEquals(2, mergedUserBlocks.size)
        assertEquals("tool_result", mergedUserBlocks[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(mergedUserBlocks[0].cached())
        assertEquals("text", mergedUserBlocks[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("=== CURRENT STATE ===", mergedUserBlocks[1].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(false, mergedUserBlocks[1].cached())
        assertEquals(1, turns.count { it.toString().contains("cache_control") })
    }

    @Test
    fun claudeConvertsCachedPlainMessage() {
        val body = claude.buildRequestBody(listOf(ChatMessage("user", "history"), ChatMessage("user", "state")), null, null, null, false)
        val merged = body["messages"]!!.jsonArray.single().jsonObject
        assertEquals("user", merged["role"]!!.jsonPrimitive.content)
        val blocks = merged["content"]!!.jsonArray
        assertEquals(2, blocks.size)
        assertEquals("history", blocks[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue(blocks[0].cached())
        assertEquals("state", blocks[1].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(false, blocks[1].cached())

        val lone = claude.buildRequestBody(listOf(ChatMessage("user", "summarize this")), null, null, null, false)
        assertTrue("cache_control" !in lone.toString())
    }

    @Test
    fun claudeMergesMultipleToolResults() {
        val conversation = listOf(
            ChatMessage("user", "help"),
            ChatMessage("assistant", "thinking first"),
            ChatMessage("assistant", toolCalls = listOf(
                ToolCall("t1", function = FunctionCall("recipe", """{"item":"stick"}""")),
                ToolCall("t2", function = FunctionCall("recall", "{}"))
            )),
            ChatMessage("tool", "2 planks -> 4 sticks", toolCallId = "t1", name = "recipe"),
            ChatMessage("tool", "home (0, 64, 0)", toolCallId = "t2", name = "recall"),
            ChatMessage("user", "=== WORLD PULSE ===")
        )
        val body = claude.buildRequestBody(conversation, null, null, null, false)
        val turns = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), turns.map { it["role"]!!.jsonPrimitive.content })

        val assistantBlocks = turns[1]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("text", "tool_use", "tool_use"), assistantBlocks.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("thinking first", assistantBlocks[0]["text"]!!.jsonPrimitive.content)

        val userBlocks = turns[2]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("tool_result", "tool_result", "text"), userBlocks.map { it["type"]!!.jsonPrimitive.content })
        assertEquals(false, userBlocks[0].cached())
        assertTrue(userBlocks[1].cached())
        assertEquals(false, userBlocks[2].cached())
        assertEquals("=== WORLD PULSE ===", userBlocks[2]["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun openrouterCachesStaticSystem() {
        val conversation = listOf(
            ChatMessage("system", "static rules"),
            ChatMessage("system", "=== YOUR CURRENT TASK ==="),
            ChatMessage("user", "[BRAIN]: Begin."),
            ChatMessage("assistant", toolCalls = listOf(ToolCall("t1", function = FunctionCall("mine", "{}")))),
            ChatMessage("tool", "Mined 3 stone", toolCallId = "t1", name = "mine"),
            ChatMessage("user", "=== CURRENT STATE ===")
        )
        val body = OpenAiClient(LlmConfig(provider = "openrouter")).buildRequestBody(conversation, null, null, null, false)
        val sent = body["messages"]!!.jsonArray.map { it.jsonObject }
        val marked = sent.indices.filter { sent[it]["content"] is JsonArray && sent[it]["content"]!!.jsonArray.last().cached() }
        assertEquals(listOf(0, 4), marked)
        assertEquals("=== YOUR CURRENT TASK ===", sent[1]["content"]!!.jsonPrimitive.content)
        assertEquals("t1", sent[4]["tool_call_id"]!!.jsonPrimitive.content)

        val plain = OpenAiClient(LlmConfig(provider = "openai")).buildRequestBody(conversation, null, null, null, false)
        assertTrue("cache_control" !in plain.toString())
    }

    @Test
    fun cacheBreakpointSkipsTextlessToolCallMessage() {
        val conversation = listOf(ChatMessage("user", "event"), ChatMessage("assistant", toolCalls = listOf(ToolCall("t", function = FunctionCall("wait", "{}")))),
            ChatMessage("user", "status"))
        assertEquals(setOf(0), PromptCache.openRouterBreakpoints(conversation))
    }

    @Test
    fun promptCacheKeyGoesOnlyToOpenai() {
        val tuning = LlmTuning(promptCacheKey = LlmTuning.cacheKey("Andy Bot", "task"))
        assertEquals("mindcraft:Andy_Bot:task", tuning.promptCacheKey)
        for (provider in listOf("openrouter", "openai")) {
            val body = OpenAiClient(LlmConfig(provider = provider), tuning).buildRequestBody(messages, null, null, null, false)
            assertEquals("mindcraft:Andy_Bot:task", body["prompt_cache_key"]!!.jsonPrimitive.content)
        }
        assertNull(OpenAiClient(LlmConfig(provider = "mistral"), tuning).buildRequestBody(messages, null, null, null, false)["prompt_cache_key"])
        assertNull(OpenAiClient(LlmConfig(provider = "ollama-cloud"), tuning).buildRequestBody(messages, null, null, null, false)["prompt_cache_key"])
        assertNull(OpenAiClient(LlmConfig(provider = "openrouter")).buildRequestBody(messages, null, null, null, false)["prompt_cache_key"])
    }

    @Test
    fun ollamaCloudPresetResolvesEndpoint() {
        for (name in listOf("ollama-cloud", "ollama_cloud", "ollamacloud")) {
            val preset = LlmProviders.find(name)
            assertNotNull(preset, name)
            assertEquals("ollama-cloud", preset!!.id)
            assertEquals(LlmProviders.Kind.OPENAI, preset.kind)
            assertEquals("https://ollama.com/v1", preset.defaultBaseUrl)
            assertTrue(preset.requiresApiKey)
            assertEquals(false, preset.local)
            assertEquals("https://ollama.com/v1", LlmProviders.resolveBaseUrl(LlmConfig(provider = name)))
        }
        val body = OpenAiClient(
            LlmConfig(provider = "ollama-cloud", model = "deepseek-v4.1-flash", apiKey = "test"),
            LlmTuning(promptCacheKey = "mindcraft:bot:brain")
        ).buildRequestBody(messages, null, null, null, false)
        assertNull(body["prompt_cache_key"])
        assertNull(body["usage"])
        assertTrue("cache_control" !in body.toString())
    }

    @Test
    fun testClaudePrependsUserTurnWhenHistoryStarts() {
        val conversation = listOf(
            ChatMessage("system", "brain rules"),
            ChatMessage("assistant", toolCalls = listOf(ToolCall("t1", function = FunctionCall("wait", "{bad json")))),
            ChatMessage("tool", "Waiting.", toolCallId = "t1", name = "wait"),
            ChatMessage("user", "=== WORLD PULSE ===")
        )
        val body = ClaudeClient(LlmConfig(provider = "claude", model = "m")).buildRequestBody(conversation, null, null, null, false)
        val turns = body["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), turns.map { it["role"]!!.jsonPrimitive.content })
        assertEquals("[turn start]", turns[0]["content"]!!.jsonPrimitive.content)
        val toolUse = turns[1]["content"]!!.jsonArray.single().jsonObject
        assertTrue(toolUse["input"]!!.jsonObject.isEmpty())
    }

    @Test
    fun geminiMergesConsecutiveToolResponses() {
        val conversation = listOf(
            ChatMessage("system", "brain rules"),
            ChatMessage("assistant", content = "checking", toolCalls = listOf(
                ToolCall("c1", function = FunctionCall("recipe", """{"item":"torch"}""")),
                ToolCall("c2", function = FunctionCall("recall", "{}"))
            )),
            ChatMessage("tool", "coal + stick", toolCallId = "c1", name = "recipe"),
            ChatMessage("tool", "home (0, 64, 0)", toolCallId = "c2", name = "recall"),
            ChatMessage("user", "=== WORLD PULSE ===")
        )
        val body = GeminiClient(LlmConfig(provider = "gemini", model = "m")).buildRequestBody(conversation, null, null, null, false)
        val contents = body["contents"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "model", "user"), contents.map { it["role"]!!.jsonPrimitive.content })
        val modelParts = contents[1]["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, modelParts.count { "functionCall" in it })
        val userParts = contents[2]["parts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, userParts.count { "functionResponse" in it })
        assertTrue(userParts.any { it["text"]?.jsonPrimitive?.content == "=== WORLD PULSE ===" })
    }

    @Test
    fun testOneSystemBlockForClaude() {
        val conversation = listOf(
            ChatMessage("system", "frozen L0 task prompt"),
            ChatMessage("user", "=== YOUR CURRENT TASK ===\nMine 8 iron ore"),
            ChatMessage("user", "[SYSTEM]: Previous conversation summary: earlier iron search"),
            ChatMessage("user", "[BRAIN]: Begin the assigned task."),
            ChatMessage("assistant", toolCalls = listOf(ToolCall("t1", function = FunctionCall("mine", """{"block":"iron_ore"}""")))),
            ChatMessage("tool", "Mined 4 iron_ore\n[Δ inv: +4 raw_iron]", toolCallId = "t1", name = "mine"),
            ChatMessage("user", "=== CURRENT STATE ===")
        )
        val claudeBody = ClaudeClient(LlmConfig(provider = "claude", model = "m")).buildRequestBody(conversation, null, null, null, false)
        assertEquals(1, claudeBody["system"]!!.jsonArray.size)
        val claudeTurns = claudeBody["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), claudeTurns.map { it["role"]!!.jsonPrimitive.content })

        val orBody = OpenAiClient(LlmConfig(provider = "openrouter", model = "m")).buildRequestBody(conversation, null, null, null, false)
        val orMsgs = orBody["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(1, orMsgs.count { it["role"]!!.jsonPrimitive.content == "system" })
        assertEquals("system", orMsgs[0]["role"]!!.jsonPrimitive.content)

        val geminiBody = GeminiClient(LlmConfig(provider = "gemini", model = "m")).buildRequestBody(conversation, null, null, null, false)
        assertEquals("frozen L0 task prompt", geminiBody["system_instruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        val geminiRoles = geminiBody["contents"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertEquals(listOf("user", "model", "user"), geminiRoles)
    }

    @Test
    fun testGeminiKeepsApiKeyOutOfUrl() {
        val client = GeminiClient(LlmConfig(provider = "gemini", model = "m", apiKey = "secret"))
        assertEquals(false, "secret" in client.requestUrl())
    }

    // captured from openrouter 2026-10-17 (2nd call of a repeated 2.4k token prompt)
    private val openRouterUsage = """{"prompt_tokens": 2414, "completion_tokens": 5, "total_tokens": 2419, "cost": 2.691e-05,
        "is_byok": false, "prompt_tokens_details": {"cached_tokens": 2411, "cache_write_tokens": 0, "audio_tokens": 0,
        "video_tokens": 0}, "cost_details": {"upstream_inference_cost": 2.691e-05},
        "completion_tokens_details": {"reasoning_tokens": 0, "image_tokens": 0, "audio_tokens": 0}}"""

    @Test
    fun openrouterUsageCarriesCachedTokens() {
        val r = openAi.parseResponse("""{"choices":[{"finish_reason":"stop","message":{"content":"ok"}}],"usage":$openRouterUsage}""")
        assertEquals(Usage(promptTokens = 2414, completionTokens = 5, cachedTokens = 2411, costUsd = 2.691e-05), r.usage)
    }

    @Test
    fun openrouterStreamReadsUsageFromFinalChunk() {
        val sse = """
            data: {"choices":[{"delta":{"content":"ok"}}]}
            data: {"choices":[{"delta":{},"finish_reason":"stop"}]}
            data: {"choices":[],"usage":${openRouterUsage.replace("\n", " ")}}
            data: [DONE]
        """.trimIndent()
        val usage = openAi.parseStreamResponse(sse.reader().buffered(), null).usage!!
        assertEquals(2411, usage.cachedTokens)
        assertEquals(2.691e-05, usage.costUsd)
    }

    @Test
    fun openaiUsageReadsCacheWrites() {
        val usage = openAi.parseResponse("""{"choices":[{"message":{"content":"x"}}],"usage":{"prompt_tokens":2414,
            "completion_tokens":40,"prompt_tokens_details":{"cached_tokens":0,"cache_write_tokens":2411},
            "completion_tokens_details":{"reasoning_tokens":32}}}""").usage!!
        assertEquals(2411, usage.cacheWriteTokens)
        assertEquals(32, usage.reasoningTokens)
        assertNull(usage.costUsd)
    }

    @Test
    fun onlyOpenrouterRequestsAskForUsageAccounting() {
        val openRouter = OpenAiClient(LlmConfig(provider = "openrouter"))
        val body = openRouter.buildRequestBody(messages, null, null, null, false)
        assertTrue(body["usage"]!!.jsonObject["include"]!!.jsonPrimitive.boolean)
        assertNull(openAi.buildRequestBody(messages, null, null, null, true)["usage"])
    }

    @Test
    fun testClaudeStreamCountsCacheReads() {
        val sse = """
            event: message_start
            data: {"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":12,"cache_creation_input_tokens":300,"cache_read_input_tokens":4100,"output_tokens":1}}}
            event: content_block_delta
            data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}
            event: message_delta
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":70}}
            event: message_stop
            data: {"type":"message_stop"}
        """.trimIndent()
        val usage = claude.parseStreamResponse(sse.reader().buffered(), null).usage!!
        assertEquals(Usage(promptTokens = 4412, completionTokens = 70, cachedTokens = 4100, cacheWriteTokens = 300), usage)
    }

    @Test
    fun claudeMessageDeltaUsageOverridesMessageStart() {
        val sse = """
            data: {"type":"message_start","message":{"usage":{"input_tokens":5,"cache_read_input_tokens":0,"output_tokens":1}}}
            data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"input_tokens":5,"cache_read_input_tokens":900,"cache_creation_input_tokens":null,"output_tokens":9}}
        """.trimIndent()
        val usage = claude.parseStreamResponse(sse.reader().buffered(), null).usage!!
        assertEquals(905, usage.promptTokens)
        assertEquals(900, usage.cachedTokens)
        assertEquals(9, usage.completionTokens)
    }

    @Test
    fun claudeResponseUsageIncludesCacheFields() {
        val usage = claude.parseResponse("""{"stop_reason":"end_turn","content":[{"type":"text","text":"a"}],
            "usage":{"input_tokens":4,"cache_creation_input_tokens":0,"cache_read_input_tokens":2000,"output_tokens":2}}""").usage!!
        assertEquals(2004, usage.promptTokens)
        assertEquals(2000, usage.cachedTokens)
    }

    @Test
    fun testGeminiUsageReadsCachedContent() {
        val usage = gemini.parseResponse("""{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"hi"}]}}],
            "usageMetadata":{"promptTokenCount":5000,"candidatesTokenCount":20,"cachedContentTokenCount":4096,
            "thoughtsTokenCount":180,"totalTokenCount":5200}}""").usage!!
        assertEquals(Usage(promptTokens = 5000, completionTokens = 200, cachedTokens = 4096, reasoningTokens = 180), usage)
    }

    @Test
    fun pricingFillsCost() {
        val pricing = LlmPricing(inputPerMillion = 1.0, cachedInputPerMillion = 0.1, outputPerMillion = 4.0)
        val usage = Usage(promptTokens = 4481, completionTokens = 70, cachedTokens = 4100)
        assertEquals(381 * 1e-6 + 4100 * 0.1e-6 + 70 * 4e-6, usage.priced(pricing).costUsd!!, 1e-12)
        assertEquals(2.691e-05, usage.copy(costUsd = 2.691e-05).priced(pricing).costUsd)
        assertNull(usage.priced(null).costUsd)
    }

    @Test
    fun testPricingNeverGuessesMissingRate() {
        val usage = Usage(promptTokens = 1000, completionTokens = 10, cachedTokens = 400)
        assertNull(LlmPricing(inputPerMillion = 1.0).costOf(usage))
        assertEquals(1000 * 1e-6 + 10 * 2e-6, LlmPricing(inputPerMillion = 1.0, outputPerMillion = 2.0).costOf(usage)!!, 1e-12)
        assertEquals(0.0, LlmPricing().costOf(Usage()))
    }

    @Test
    fun summedUsageDropsCost() {
        val a = Usage(promptTokens = 10, costUsd = 0.5, latencyMs = 100)
        val b = Usage(promptTokens = 5, costUsd = 0.25, latencyMs = 50)
        assertEquals(0.75, (a + b).costUsd)
        assertEquals(150L, (a + b).latencyMs)
        assertNull((a + Usage(promptTokens = 1)).costUsd)
        assertNull(Usage().eventFields()["cost_usd"])
        assertEquals("0.5", a.eventFields()["cost_usd"])
    }

    @Test
    fun testRecordsLatency() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            val streaming = "\"stream\":true" in ex.requestBody.bufferedReader().readText()
            val usage = """{"prompt_tokens":1000,"completion_tokens":10}"""
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { out ->
                if (!streaming) return@use out.write("""{"choices":[{"message":{"content":"hi"}}],"usage":$usage}""".toByteArray())
                out.write("data: {\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}\n\n".toByteArray())
                out.flush()
                Thread.sleep(50)
                out.write("data: {\"choices\":[],\"usage\":$usage}\n\ndata: [DONE]\n\n".toByteArray())
            }
        }
        server.start()
        try {
            val client = OpenAiClient(LlmConfig(provider = "custom", baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                pricing = LlmPricing(inputPerMillion = 2.0, outputPerMillion = 8.0)))
            val usage = runBlocking { client.chatCompletion(messages, onToken = {}) }.usage!!
            val ttft = usage.timeToFirstTokenMs
            assertNotNull(ttft)
            assertTrue(usage.latencyMs >= 50 && ttft!! <= usage.latencyMs, "latency=${usage.latencyMs} ttft=$ttft")
            assertEquals(1000 * 2e-6 + 10 * 8e-6, usage.costUsd!!, 1e-12)
            assertNull(runBlocking { client.chatCompletion(messages) }.usage!!.timeToFirstTokenMs)
        } finally {
            server.stop(0)
        }
    }
}
