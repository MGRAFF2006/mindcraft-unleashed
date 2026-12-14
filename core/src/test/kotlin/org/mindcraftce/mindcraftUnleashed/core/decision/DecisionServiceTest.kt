package org.mindcraftce.mindcraftUnleashed.core.decision

import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import java.io.IOException

class DecisionServiceTest {
    private fun service(config: DecisionConfig = DecisionConfig(enabled = true), client: DecisionClient?) =
        DecisionService(config, client, AgentEvents())

    private val triageAnswer = DecisionClient {
        DecisionResult(mapOf(
            "addressed" to Answer.YesNo(0.97),
            "intent" to Answer.Choice("stop", mapOf("stop" to 0.9), 0.9),
            "mood" to Answer.Score(0.2, 0.8)
        ), model = "fake")
    }

    private suspend fun DecisionService.triage() = triageChat("Andy", "Steve", "stop it", emptyList(), "idle", listOf("Steve"))

    @Test
    fun returnsNullWhenDisabled() = runBlocking {
        assertNull(service(DecisionConfig(enabled = false), triageAnswer).triage())
        assertNull(service(client = null).triage())
        assertFalse(service(client = null).enabled)
    }

    @Test
    fun respectsPerFeatureToggles() = runBlocking {
        val s = service(DecisionConfig(enabled = true, chatTriage = false, goalCheck = false), triageAnswer)
        assertNull(s.triage())
        assertTrue(s.goalsAchieved(mapOf("g" to "build a hut"), buildJsonObject {}, null).isEmpty())
    }

    @Test
    fun chatTriageMapsAnswers() = runBlocking {
        val t = service(client = triageAnswer).triage()!!
        assertEquals(0.97, t.addressed)
        assertEquals("stop", t.intent!!.choice)
        assertEquals(0.2, t.mood!!.score)
    }

    @Test
    fun returnsNullOnClientError() = runBlocking {
        val failing = DecisionClient { throw IOException("HTTP 500") }
        assertNull(service(client = failing).triage())
        val slow = DecisionClient {
            delay(5_000)
            error("unreachable")
        }
        assertNull(service(DecisionConfig(enabled = true, timeoutMs = 50), slow).triage())
    }

    @Test
    fun appliesProbability() {
        val s = service(DecisionConfig(enabled = true, minProbability = 0.85, minConfidence = 0.6), triageAnswer)
        assertTrue(s.isYes(0.9))
        assertFalse(s.isYes(0.8))
        assertTrue(s.isNo(0.1))
        assertFalse(s.isNo(0.2))
        assertFalse(s.isNo(null))
        assertTrue(s.isConfident(Answer.Choice("x", emptyMap(), 0.7)))
        assertFalse(s.isConfident(Answer.Choice("x", emptyMap(), 0.5)))
    }

    @Test
    fun testMapsGoalCheckProbabilitiesById() = runBlocking {
        val client = DecisionClient { req ->
            assertEquals(setOf("goal_a", "goal_b"), req.questions.keys)
            DecisionResult(mapOf("goal_a" to Answer.YesNo(0.95), "goal_b" to Answer.YesNo(0.1)), "fake")
        }
        val p = service(client = client).goalsAchieved(mapOf("a" to "build a hut", "b" to "find a village"), buildJsonObject {}, null)
        assertEquals(mapOf("a" to 0.95, "b" to 0.1), p)
    }

    @Test
    fun reportsMissingAPIKey() {
        val (none, problem) = HttpDecisionClient.create(DecisionConfig(enabled = true)) { null }
        assertNull(none)
        assertTrue(problem!!.contains("OPENROUTER_API_KEY"))
        assertTrue(HttpDecisionClient.create(DecisionConfig(provider = "nope")) { "k" }.second!!.contains("unknown"))
        assertNull(HttpDecisionClient.create(DecisionConfig(provider = "openai")) { "k" }.second)
    }
}
