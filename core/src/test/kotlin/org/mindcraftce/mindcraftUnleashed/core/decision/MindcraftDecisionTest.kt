package org.mindcraftce.mindcraftUnleashed.core.decision

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import java.net.InetSocketAddress

class MindcraftDecisionTest {
    private val questions = mapOf(
        "addressed" to Question.YesNo("Is it for the bot?", ifYes = "it names the bot"),
        "intent" to Question.Choice("What is it?", mapOf("command" to "an order", "chat" to "small talk")),
        "mood" to Question.Score("How friendly?", listOf("hostile", "neutral", "warm")),
    )
    private val request = DecisionRequest(JsonPrimitive("Steve: hi Andy"), questions, ImageAttachment("AAAA"), purpose = "chat_triage")

    @Test
    fun encodesDecisionRequest() {
        val body = DecisionWire.encodeMindcraft("m", request, null)
        val decision = body["decision"]!!.jsonObject
        assertEquals("chat_triage", decision["kind"]!!.jsonPrimitive.content)
        assertEquals("s0", decision["screenshot"]!!.jsonPrimitive.content)
        val q = decision["questions"]!!.jsonObject
        assertEquals("yesno", q["addressed"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("an order", q["intent"]!!.jsonObject["options"]!!.jsonObject["command"]!!.jsonPrimitive.content)
        assertEquals(3, q["mood"]!!.jsonObject["levels"]!!.jsonArray.size)
        assertEquals("AAAA", body["screenshots"]!!.jsonArray.single().jsonObject["base64"]!!.jsonPrimitive.content)
    }

    @Test
    fun decodesAnswers() {
        val r = DecisionWire.decodeMindcraft("""{"answers":{"addressed":{"probability":0.9},
            "intent":{"choice":"dance","confidence":1},"mood":{"score":1.5,"confidence":0.7}},
            "model":"x","usage":{"promptTokens":12,"costUsd":0.001}}""", questions)
        assertEquals(0.9, r.yesNo("addressed"))
        assertNull(r.choice("intent"))
        assertEquals(1.5, r.score("mood")!!.score)
        assertEquals(12, r.inputTokens)
    }

    @Test
    fun testPostsToDecisionRoute() {
        var path = ""
        var header: String? = null
        var allowed: Boolean? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mindcraft/v1/decision/") { ex ->
            path = ex.requestURI.path
            header = ex.requestHeaders.getFirst("X-Mindcraft-Data-Log")
            val body = LenientJson.parseToJsonElement(ex.requestBody.bufferedReader().readText()).jsonObject
            allowed = body["dataLog"]!!.jsonObject["allowed"]!!.jsonPrimitive.boolean
            assertEquals("decision", body["caller"]!!.jsonObject["role"]!!.jsonPrimitive.content)
            val out = """{"answers":{"addressed":{"probability":0.2}}}""".toByteArray()
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()
        try {
            val config = DecisionConfig(enabled = true, provider = "mindcraft", url = "http://127.0.0.1:${server.address.port}/", dataLogAllowed = true)
            val (client, problem) = HttpDecisionClient.create(config, env = { null }, caller = LlmCaller("decision", "Andy"))
            assertNull(problem)
            val r = runBlocking { client!!.decide(request) }
            assertEquals("/mindcraft/v1/decision/chat_triage", path)
            assertEquals("allowed", header)
            assertEquals(true, allowed)
            assertEquals(0.2, r.yesNo("addressed"))
        } finally {
            server.stop(0)
        }
        assertNotNull(HttpDecisionClient.create(DecisionConfig(provider = "mindcraft"), env = { null }).second)
        assertTrue(HttpDecisionClient.create(DecisionConfig(provider = "mindcraft", url = "http://x"), env = { null }).first is MindcraftDecisionClient)
    }
}
