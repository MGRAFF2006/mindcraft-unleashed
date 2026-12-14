package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment

class DecisionWireTest {
    private val questions = mapOf(
        "addressed" to Question.YesNo("Is it for the bot?", ifYes = "yes", ifNo = "no"),
        "intent" to Question.Choice("What?", mapOf("chat" to "small talk", "task" to "a request")),
        "mood" to Question.Score("Tone?", listOf("hostile", "neutral", "friendly"))
    )
    private val request = DecisionRequest(JsonPrimitive("hey bot get me logs"), questions)

    @Test
    fun encodesSystemOneQuestionsWithTypedCriteria() {
        val body = DecisionWire.encodeSystemOne("jev", request, DecisionWire.ImageMode.ASSETS)
        val q = body["questions"]!!.jsonObject
        assertEquals("noul", q["addressed"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("yes", q["addressed"]!!.jsonObject["criteria"]!!.jsonObject["true"]!!.jsonPrimitive.content)
        assertEquals("a request", q["intent"]!!.jsonObject["criteria"]!!.jsonObject["task"]!!.jsonPrimitive.content)
        assertEquals(3, q["mood"]!!.jsonObject["criteria"]!!.jsonArray.size)
        assertEquals("hey bot get me logs", body["state"]!!.jsonPrimitive.content)
    }

    @Test
    fun testEncodesImagesPerImageMode() {
        val withImage = request.copy(image = ImageAttachment("QUJD", "image/jpeg"))
        val typesafe = DecisionWire.encodeSystemOne("jev", withImage, DecisionWire.ImageMode.ASSETS)
        assertEquals("QUJD", typesafe["assets"]!!.jsonObject["frame"]!!.jsonObject["data_base64"]!!.jsonPrimitive.content)
        assertEquals("frame", typesafe["state"]!!.jsonObject["view"]!!.jsonPrimitive.content)

        val openRouter = DecisionWire.encodeSystemOne("jev", withImage, DecisionWire.ImageMode.CONTENT_PARTS)
        val parts = openRouter["state"]!!.jsonArray
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("data:image/jpeg;base64,QUJD", parts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)
        assertNull(openRouter["assets"])
    }

    @Test
    fun decodesOpenRouterSystemOneResponse() {
        val body = """{"model":"typesafe/jev-1.14-20261014","answers":{"addressed":{"type":"noul","noul":0.95},
            "intent":{"type":"choice","choice":"task","probabilities":{"chat":0,"task":1},"confidence":1},
            "mood":{"type":"score","score":1.86,"legend":{"0":"hostile","1":"neutral","2":"friendly"},
            "probabilities":{"0":0,"1":0.14,"2":0.86},"confidence":0.79}},
            "usage":{"input_tokens":451,"output_tokens":70,"cost":0.000018942},"provider":"TypeSafe"}"""
        val r = DecisionWire.decodeSystemOne(body, questions)
        assertEquals(0.95, r.yesNo("addressed"))
        assertEquals("task", r.choice("intent")!!.choice)
        assertEquals(1.0, r.choice("intent")!!.probabilities["task"])
        assertEquals(1.86, r.score("mood")!!.score)
        assertEquals(0.79, r.score("mood")!!.confidence)
        assertEquals(451, r.inputTokens)
        assertEquals("typesafe/jev-1.14-20261014", r.model)
    }

    @Test
    fun encodesOpenAIDecisionPayload() {
        val body = DecisionWire.encodeOpenAi("gpt-6-luna", request)
        val qs = body["questions"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("addressed", "intent", "mood"), qs.map { it["name"]!!.jsonPrimitive.content })
        assertEquals("predicate", qs[0]["type"]!!.jsonPrimitive.content)
        assertTrue("True when: yes" in qs[0]["instructions"]!!.jsonPrimitive.content)
        assertEquals("task", qs[1]["choices"]!!.jsonArray[1].jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("friendly", qs[2]["levels"]!!.jsonArray[2].jsonObject["label"]!!.jsonPrimitive.content)
        assertEquals("hey bot get me logs", body["input"]!!.jsonPrimitive.content)
    }

    @Test
    fun decodesOpenAIAnswers() {
        val body = """{"model":"gpt-6-luna","answers":[
            {"name":"addressed","type":"predicate","probability":0.2},
            {"name":"intent","type":"choice","choice":"chat","confidence":0.7,
             "probabilities":[{"value":"chat","probability":0.85},{"value":"task","probability":0.15}]},
            {"name":"mood","type":"refusal"}],"usage":{"input_tokens":12}}"""
        val r = DecisionWire.decodeOpenAi(body, questions)
        assertEquals(0.2, r.yesNo("addressed"))
        assertEquals(0.85, r.choice("intent")!!.probabilities["chat"])
        assertNull(r.score("mood"))
        assertEquals(12, r.inputTokens)
    }
}
