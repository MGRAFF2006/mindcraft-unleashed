package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.Question
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall

class ShareGptTest {
    private fun tc(id: String, name: String, args: String) = ToolCall(id, function = FunctionCall(name, args))

    private fun call(messages: List<TraceMessage>, reply: TraceReply) = TraceCall(
        callId = "c1", role = "task", ts = 0, latencyMs = 0, provider = "p", model = "m",
        messages = messages, reply = reply, eventsBefore = 0, eventsAfter = 0,
    )

    private fun turns(r: JsonObject) = r["conversations"]!!.jsonArray.map {
        it.jsonObject["from"]!!.jsonPrimitive.content to it.jsonObject["value"]!!.jsonPrimitive.content
    }

    @Test
    fun formatsToolCallTrace() {
        val r = ShareGpt.record(call(listOf(
            TraceMessage("user", "Player: get 3 logs"),
            TraceMessage("assistant", toolCalls = listOf(tc("a", "findBlocks", """{"block":"oak_log"}"""))),
            TraceMessage("tool", "found 4 at 10 64 3", toolCallId = "a"),
            TraceMessage("user", "[status] health 20"),
        ), TraceReply("On my way.", reasoning = "logs are close")), "You are a bot.", """[{"type":"function","function":{"name":"findBlocks","description":"d","parameters":{}}}]""")!!

        assertEquals(listOf(
            "human" to "Player: get 3 logs",
            "function_call" to """{"name":"findBlocks","arguments":{"block":"oak_log"}}""",
            "observation" to "found 4 at 10 64 3\n\n[status] health 20",
            "gpt" to "<think>\nlogs are close\n</think>\n\nOn my way.",
        ), turns(r))
        assertEquals("You are a bot.", r["system"]!!.jsonPrimitive.content)
        val tools = LenientJson.parseToJsonElement(r["tools"]!!.jsonPrimitive.content) as JsonArray
        assertEquals("findBlocks", tools[0].jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun packsMultipleToolCalls() {
        val r = ShareGpt.record(call(listOf(TraceMessage("user", "go")),
            TraceReply(toolCalls = listOf(tc("a", "say", """{"text":"ok"}"""), tc("b", "mine", "not json")))), null, null)!!
        val (from, value) = turns(r).last()
        assertEquals("function_call", from)
        assertEquals("""[{"name":"say","arguments":{"text":"ok"}},{"name":"mine","arguments":"not json"}]""", value)
        assertNull(r["system"])
        assertNull(r["tools"])
    }

    @Test
    fun leadingModelTurnsAreDropped() {
        val r = ShareGpt.record(call(listOf(
            TraceMessage("assistant", "summary of earlier turns"),
            TraceMessage("user", "what do you see?", images = listOf("f1", "gone")),
        ), TraceReply("A tree.")), null, null, imagePath = { id -> "blobs/$id.jpg".takeIf { id == "f1" } })!!
        assertEquals(listOf("human" to "<image>what do you see?", "gpt" to "A tree."), turns(r))
        assertEquals(listOf("blobs/f1.jpg"), r["images"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun skipsErrorsEmptyReplies() {
        val ask = listOf(TraceMessage("user", "hi"))
        assertNull(ShareGpt.record(call(ask, TraceReply("Error: timeout", finishReason = "error")), null, null))
        assertNull(ShareGpt.record(call(ask, TraceReply("   ")), null, null))
        assertNull(ShareGpt.record(call(listOf(TraceMessage("assistant", "x")), TraceReply("y")), null, null))
    }

    @Test
    fun mergesConsecutiveSameSideTurns() {
        val r = ShareGpt.record(call(listOf(
            TraceMessage("user", "a"), TraceMessage("user", "b"),
            TraceMessage("assistant", "c"), TraceMessage("assistant", "d"),
            TraceMessage("assistant", toolCalls = listOf(tc("x", "wait", "{}"))),
            TraceMessage("tool", "done", toolCallId = "x"),
        ), TraceReply("e")), null, null)!!
        val froms = turns(r).map { it.first }
        assertEquals(listOf("human", "function_call", "observation", "gpt"), froms)
        assertTrue(turns(r)[0].second == "a\n\nb")
    }

    @Test
    fun testPlainFormatEmbedsToolCalls() {
        val r = ShareGpt.record(call(listOf(
            TraceMessage("user", "get logs"),
            TraceMessage("assistant", "Looking.", toolCalls = listOf(tc("a", "findBlocks", """{"block":"oak_log"}"""))),
            TraceMessage("tool", "found 4", toolCallId = "a"),
        ), TraceReply("Got it.", toolCalls = listOf(tc("b", "collect", """{"n":3}""")))),
            "You are a bot.", """[{"type":"function","function":{"name":"findBlocks","description":"d","parameters":{}}}]""",
            flavour = ShareGpt.Flavour.PLAIN)!!
        assertEquals(listOf(
            "human" to "get logs",
            "gpt" to "Looking.\n\n<tool_call>\n{\"name\":\"findBlocks\",\"arguments\":{\"block\":\"oak_log\"}}\n</tool_call>",
            "human" to "<tool_response>\nfound 4\n</tool_response>",
            "gpt" to "Got it.\n\n<tool_call>\n{\"name\":\"collect\",\"arguments\":{\"n\":3}}\n</tool_call>",
        ), turns(r))
        assertNull(r["tools"])
        val system = r["system"]!!.jsonPrimitive.content
        assertTrue(system.startsWith("You are a bot.\n\n# Tools\n<tools>\n") && "\"name\":\"findBlocks\"" in system, system)
    }

    @Test
    fun testExportsDecisionRecordInBothTools() {
        val d = TraceDecision(
            callId = "d1", purpose = "task_status", ts = 0, latencyMs = 300, provider = "openrouter", model = "jev",
            state = JsonPrimitive("mining stone, 3 of 10"),
            questions = DecisionJson.questions(mapOf(
                "stuck" to Question.YesNo("Is the bot stuck?", ifYes = "no progress"),
                "progress" to Question.Score("How far along?", listOf("none", "some", "done")),
            )),
            answers = DecisionJson.answers(mapOf(
                "stuck" to Answer.YesNo(0.1),
                "progress" to Answer.Score(0.6, 0.9),
            )),
            image = "f1", eventsAfter = 0,
        )
        val tools = ShareGpt.decision(d)!!
        val (inFrom, inValue) = turns(tools)[0]
        val (outFrom, outValue) = turns(tools)[1]
        assertEquals("human", inFrom)
        assertTrue(inValue.startsWith("<image>{\"purpose\":\"task_status\""), inValue)
        assertEquals("function_call", outFrom)
        assertEquals("""{"name":"answer","arguments":{"stuck":{"probability":0.1},"progress":{"score":0.6,"confidence":0.9}}}""", outValue)
        val schema = (LenientJson.parseToJsonElement(tools["tools"]!!.jsonPrimitive.content) as JsonArray)[0].jsonObject
        assertEquals(listOf("stuck", "progress"), schema["parameters"]!!.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("blobs/f1.jpg"), tools["images"]!!.jsonArray.map { it.jsonPrimitive.content })

        val plain = ShareGpt.decision(d, flavour = ShareGpt.Flavour.PLAIN)!!
        assertEquals(listOf("human", "gpt"), turns(plain).map { it.first })
        assertTrue("- stuck (yes/no; yes = no progress): Is the bot stuck?" in turns(plain)[0].second)
        assertTrue("- progress (score, lowest to highest: none, some, done): How far along?" in turns(plain)[0].second)
        assertNull(plain["tools"])
    }
}
