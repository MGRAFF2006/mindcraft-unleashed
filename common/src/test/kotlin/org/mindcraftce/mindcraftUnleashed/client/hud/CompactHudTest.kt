package org.mindcraftce.mindcraftUnleashed.client.hud

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

class CompactHudTest {
    @Test
    fun visibilityToggleRestoresTheStyleChosenInTheEditor() {
        val display = HudDisplay()
        display.toggle()
        assertEquals(HudMode.HIDDEN, display.mode)
        display.toggle()
        assertEquals(HudMode.COMPACT, display.mode)
        display.mode = HudMode.DETAILED
        display.mode = HudMode.HIDDEN
        display.toggle()
        assertEquals(HudMode.DETAILED, display.mode)
        display.toggle()
        assertEquals(HudMode.HIDDEN, display.mode)
    }

    @Test
    fun pauseKeepsTheInFlightActionVisibleUntilItFinishes() {
        assertEquals("Mining  1s · Pause next", actionLabel("mine", 1800, paused = true, busy = true))
        assertEquals("Paused", actionLabel(null, -1, paused = true, busy = true))
        assertEquals("Changing depth  12s", actionLabel("goToYLevel", 12500, paused = false, busy = true))
        assertEquals("Planning", actionLabel(null, -1, paused = false, busy = true))
        assertEquals("Idle", actionLabel(null, -1, paused = false, busy = false))
    }

    @Test
    fun awaitingApprovalKeepsTheMilestoneReadable() {
        assertEquals("Paused · Mine lapis", taskLabel("Mine lapis", paused = true))
        assertEquals("Mine lapis", taskLabel("Mine lapis", paused = false))
    }

    @Test
    fun compactKeepsImportantAlertsWhileDetailsCanStillShowRoutineEvents() {
        val feed = HudFeed()
        feed.subscribe()
        try {
            BrainEventBus.emit("mode_triggered", mapOf("mode_name" to "autoEat"), replay = false)
            BrainEventBus.emit("mode_triggered", mapOf("mode_name" to "selfDefense"), replay = false)
            BrainEventBus.emit("death", emptyMap(), replay = false)
            BrainEventBus.emit("paused", emptyMap(), replay = false)
            BrainEventBus.emit("error", mapOf("message" to "No path"), replay = false)
            assertEquals(listOf("selfDefense", "DEATH", "PAUSED", "ERROR"), feed.alertsSnapshot(false).map { it.title })
            assertEquals("autoEat", feed.alertsSnapshot(true).first().title)
        } finally {
            feed.unsubscribe()
        }
    }
}
