package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.ChatAddressing.PreCheck
import org.mindcraftce.mindcraftUnleashed.core.agent.ChatAddressing.Route

class ChatAddressingTest {
    private val bots = setOf("Andy", "MrElmida")
    private val players = setOf("Steve", "Alex")

    private fun pre(message: String, whisper: Boolean = false) = ChatAddressing.preCheck(message, bots, players, whisper)

    @Test
    fun botName() {
        assertEquals(PreCheck.ADDRESSED, pre("andy, can you get some wood?"))
        assertEquals(PreCheck.ADDRESSED, pre("hey MrElmida come here"))
        assertEquals(PreCheck.ADDRESSED, pre("Andy tell Steve to come back"))
    }

    @Test
    fun whisperIsAlwaysAddressed() {
        assertEquals(PreCheck.ADDRESSED, pre("Steve said hi", whisper = true))
    }

    @Test
    fun otherPlayerNamedFirstMarksProbably() {
        assertEquals(PreCheck.PROBABLY_NOT, pre("lol Steve did you see that sunset earlier"))
        assertEquals(PreCheck.PROBABLY_NOT, pre("Alex, ask Andy for wood"))
        assertEquals(PreCheck.UNKNOWN, pre("what time is it?"))
        assertEquals(PreCheck.UNKNOWN, pre("Steven is not a player here"))
    }

    @Test
    fun routesByAddressedProbabilityBands() {
        val n = Chattiness.NORMAL
        assertEquals(Route.IGNORE, ChatAddressing.route(PreCheck.UNKNOWN, 0.1, n))
        assertEquals(Route.BRAIN_MAYBE, ChatAddressing.route(PreCheck.UNKNOWN, 0.22, n))
        assertEquals(Route.BRAIN, ChatAddressing.route(PreCheck.UNKNOWN, 0.9, n))
        assertEquals(Route.BRAIN, ChatAddressing.route(PreCheck.UNKNOWN, null, n))
    }

    @Test
    fun preCheckOverridesProbabilityBands() {
        val n = Chattiness.NORMAL
        assertEquals(Route.BRAIN, ChatAddressing.route(PreCheck.ADDRESSED, 0.02, n))
        assertEquals(Route.BRAIN_MAYBE, ChatAddressing.route(PreCheck.PROBABLY_NOT, 0.95, n))
        assertEquals(Route.IGNORE, ChatAddressing.route(PreCheck.PROBABLY_NOT, 0.1, n))
        assertEquals(Route.BRAIN_MAYBE, ChatAddressing.route(PreCheck.PROBABLY_NOT, null, n))
    }

    @Test
    fun chattinessShiftsThresholds() {
        assertEquals(Route.IGNORE, ChatAddressing.route(PreCheck.UNKNOWN, 0.3, Chattiness.QUIET))
        assertEquals(Route.IGNORE, ChatAddressing.route(PreCheck.PROBABLY_NOT, null, Chattiness.QUIET))
        assertEquals(Route.BRAIN, ChatAddressing.route(PreCheck.UNKNOWN, 0.75, Chattiness.CHATTY))
        assertEquals(Route.BRAIN_MAYBE, ChatAddressing.route(PreCheck.UNKNOWN, 0.1, Chattiness.CHATTY))
        assertEquals(Chattiness.QUIET, Chattiness.parse(" Quiet "))
        assertEquals(null, Chattiness.parse("loud"))
    }
}
