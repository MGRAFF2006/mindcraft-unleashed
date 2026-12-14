package org.mindcraftce.mindcraftUnleashed.core.llm

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import java.net.InetSocketAddress
import java.util.Base64
import java.util.Collections

class MindcraftClientTest {
    private val messages = listOf(
        ChatMessage("system", "rules"),
        ChatMessage("user", "look", images = listOf(ImageAttachment("AAAA", "image/png"))),
        ChatMessage("assistant", null, toolCalls = listOf(ToolCall("c1", function = FunctionCall("mine", """{"n":1}""")))),
        ChatMessage("tool", "done", toolCallId = "c1"),
    )
    private val tools = listOf(ToolSchema(function = ToolFunction("mine", "Mine blocks", buildJsonObject {})))

    private fun client(dataLog: Boolean = false, url: String = "http://x") =
        MindcraftClient(LlmConfig(provider = "mindcraft", baseUrl = url, model = "m", dataLogAllowed = dataLog))

    @Test
    fun buildsRequestEnvelopeWithCaller() {
        val call = LlmCall(LlmCaller("brain", "Andy", "s1"), "r1")
        val body = client(dataLog = true).body(messages, tools, null, null, false, call)
        assertEquals(MindcraftClient.PROTOCOL, body["protocol"]!!.jsonPrimitive.content)
        assertEquals("r1", body["requestId"]!!.jsonPrimitive.content)
        val caller = body["caller"]!!.jsonObject
        assertEquals("brain", caller["role"]!!.jsonPrimitive.content)
        assertEquals("Andy", caller["agent"]!!.jsonPrimitive.content)
        assertTrue(body["dataLog"]!!.jsonObject["allowed"]!!.jsonPrimitive.boolean)
        val contains = body["contains"]!!.jsonObject
        assertEquals(4, contains["messages"]!!.jsonPrimitive.int)
        assertEquals(1, contains["screenshots"]!!.jsonPrimitive.int)
        assertEquals(1, contains["toolResults"]!!.jsonPrimitive.int)
        assertEquals(1, contains["tools"]!!.jsonPrimitive.int)
        val sent = body["input"]!!.jsonObject["messages"]!!.jsonArray
        assertEquals("mine", sent[2].jsonObject["toolCalls"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("c1", sent[3].jsonObject["toolCallId"]!!.jsonPrimitive.content)
        assertEquals("s0", sent[1].jsonObject["screenshots"]!!.jsonArray[0].jsonPrimitive.content)
        val shot = body["screenshots"]!!.jsonArray.single().jsonObject
        assertEquals("image/png", shot["mimeType"]!!.jsonPrimitive.content)
        assertEquals("AAAA", shot["base64"]!!.jsonPrimitive.content)
        assertEquals(1, shot["messages"]!!.jsonArray.single().jsonPrimitive.int)
        assertFalse(client().body(messages, null, null, null, false, call)["dataLog"]!!.jsonObject["allowed"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun deduplicatesScreenshotsWithDimensions() {
        // tiny 2x3 png (IHDR) and 640x360 jpeg (SOF0)
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10,
            0, 0, 0, 13, 'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(), 0, 0, 0, 2, 0, 0, 0, 3)
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 0, 4, 0, 0,
            0xff.toByte(), 0xc0.toByte(), 0, 17, 8, 1, 0x68, 2, 0x80.toByte(), 3, 0, 0, 0, 0)
        assertEquals(2 to 3, MindcraftScreenshots.dimensions(png))
        assertEquals(640 to 360, MindcraftScreenshots.dimensions(jpeg))
        val frame = ImageAttachment(Base64.getEncoder().encodeToString(jpeg))
        val twice = listOf(ChatMessage("user", "a", images = listOf(frame)), ChatMessage("user", "b", images = listOf(frame)))
        val call = LlmCall(LlmCaller("task", frameSource = { "raycast" }), "r")
        val shots = client().body(twice, null, null, null, false, call)["screenshots"]!!.jsonArray
        val shot = shots.single().jsonObject
        assertEquals(640, shot["width"]!!.jsonPrimitive.int)
        assertEquals("raycast", shot["source"]!!.jsonPrimitive.content)
        assertEquals(listOf(0, 1), shot["messages"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(64, shot["sha256"]!!.jsonPrimitive.content.length)
    }

    @Test
    fun testParsesText() {
        val r = client().parseResponse("""{"output":{"text":"ok","reasoning":"hm","toolCalls":[
            {"id":"a","name":"mine","arguments":{"n":2}},{"name":"look","arguments":"{}"}]},
            "usage":{"promptTokens":10,"completionTokens":3,"costUsd":0.01}}""")
        assertEquals("ok", r.content)
        assertEquals("hm", r.reasoning)
        assertEquals("tool_calls", r.finishReason)
        assertEquals("""{"n":2}""", r.toolCalls!![0].function.arguments)
        assertEquals("call_1", r.toolCalls[1].id)
        assertEquals(10, r.usage!!.promptTokens)
        assertEquals(0.01, r.usage.costUsd)
        assertTrue(client().parseResponse("""{"error":{"message":"nope"}}""").isError)
    }

    @Test
    fun streamsTextDeltas() {
        val sse = "event: text\ndata: {\"delta\":\"he\"}\n\nevent: text\ndata: {\"delta\":\"y\"}\n\n" +
            "event: done\ndata: {\"output\":{\"text\":\"hey\"},\"finish\":\"stop\"}\n\n"
        val tokens = mutableListOf<String>()
        val r = client().parseStreamResponse(sse.reader().buffered()) { tokens += it }
        assertEquals(listOf("he", "y"), tokens)
        assertEquals("hey", r.content)
        assertEquals("stop", r.finishReason)
        val cut = client().parseStreamResponse("event: text\ndata: {\"delta\":\"par\"}\n\n".reader().buffered(), null)
        assertEquals("par", cut.content)
        assertTrue(client().parseStreamResponse("event: error\ndata: {\"error\":{\"message\":\"x\"}}\n\n".reader().buffered(), null).isError)
    }

    @Test
    fun routesByCallerRoleWithRequestHeaders() {
        val seen = Collections.synchronizedList(mutableListOf<Triple<String, String?, JsonObject>>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mindcraft/v1/") { ex ->
            val body = LenientJson.parseToJsonElement(ex.requestBody.bufferedReader().readText()).jsonObject
            seen += Triple(ex.requestURI.path, ex.requestHeaders.getFirst("X-Mindcraft-Data-Log"), body)
            assertEquals(ex.requestHeaders.getFirst("X-Mindcraft-Request-Id"), body["requestId"]!!.jsonPrimitive.content)
            val out = """{"output":{"text":"hi"}}""".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()
        try {
            val base = client(dataLog = true, url = "http://127.0.0.1:${server.address.port}")
            runBlocking {
                CallerTaggedLlmClient(base, LlmCaller("rp", "Andy")).chatCompletion(messages.take(1))
                CallerTaggedLlmClient(base, LlmCaller("summary")).chatCompletion(messages.take(1))
                assertNull(base.chatCompletion(messages.take(1)).toolCalls)
            }
            assertEquals(listOf("/mindcraft/v1/rp", "/mindcraft/v1/summary", "/mindcraft/v1/unknown"), seen.map { it.first })
            assertEquals("allowed", seen[0].second)
            assertEquals("rp", seen[0].third["caller"]!!.jsonObject["role"]!!.jsonPrimitive.content)
        } finally {
            server.stop(0)
        }
    }
}
