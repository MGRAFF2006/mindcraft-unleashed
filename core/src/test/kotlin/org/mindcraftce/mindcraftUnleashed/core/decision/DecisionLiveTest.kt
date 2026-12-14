package org.mindcraftce.mindcraftUnleashed.core.decision

import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig

@EnabledIfEnvironmentVariable(named = "OPENROUTER_API_KEY", matches = ".+")
class DecisionLiveTest {
    private val service = DecisionConfig(
        enabled = true,
        model = System.getenv("DECISION_LIVE_MODEL").orEmpty(),
        timeoutMs = 15_000
    ).let { DecisionService(it, HttpDecisionClient.create(it).first, AgentEvents()) }

    @Test
    fun triagesDirectedTaskRequest() = runBlocking {
        val t = service.triageChat("Andy", "Steve", "Andy can you get me 10 oak logs please?", emptyList(), "idle", listOf("Steve", "Alex"))
        assertNotNull(t)
        assertTrue(service.isYes(t!!.addressed), "addressed=${t.addressed}")
        assertEquals(DecisionService.INTENT_TASK, t.intent!!.choice)
    }

    @Test
    fun ignoresChatBetweenOtherPlayers() = runBlocking {
        val t = service.triageChat("Andy", "Steve", "Alex, want to go to the nether later?", listOf("Alex: anyone up for the nether?"),
            "mining iron", listOf("Steve", "Alex"))!!
        assertTrue(service.isNo(t.addressed) || (t.addressed ?: 1.0) < 0.5, "addressed=${t.addressed}")
    }

    @Test
    fun testDistinguishesClearSpeechFromGarbledNoise() = runBlocking {
        val clear = service.voiceClear("Andy", "Hey, can you come over here and help me mine?", emptyList())
        val garbled = service.voiceClear("Andy", "Hhh. Mm, hrm... k-k the. Ugh.", emptyList())
        assertTrue((clear ?: 0.0) >= 0.5, "clear=$clear")
        assertTrue((garbled ?: 1.0) < 0.5, "garbled=$garbled")
    }

    @Test
    fun marksCompletedObjectiveAsDone() = runBlocking {
        val status = service.settings.copy(taskStatus = true).let { DecisionService(it, HttpDecisionClient.create(it).first, AgentEvents()) }
            .taskStatus("craft a wooden pickaxe", "Crafted the wooden pickaxe!", listOf("craft: Crafted 1 wooden_pickaxe"),
                "wooden_pickaxe (59/59), oak_planks x2", null)
        assertEquals(DecisionService.STATUS_DONE, status?.choice)
    }
}
