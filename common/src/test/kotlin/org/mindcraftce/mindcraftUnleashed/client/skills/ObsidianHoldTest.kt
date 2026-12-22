package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ObsidianHoldTest {
    private var ready = true
    private var aimed = false
    private var starts = 0
    private val hold = ObsidianHold({ ready }, { aimed }, { starts++; true })

    @AfterEach fun cleanup() = hold.release()

    @Test fun vanillaReceivesOneContinuousPressOnlyOnTheChosenBlock() {
        assertTrue(hold.start())
        assertFalse(ObsidianHold.attack(false))
        assertFalse(ObsidianHold.attack(false))
        assertEquals(0, starts)
        aimed = true
        repeat(188) { assertTrue(ObsidianHold.attack(false)) }
        assertEquals(1, starts)
        aimed = false
        assertFalse(ObsidianHold.attack(false))
        aimed = true
        assertFalse(ObsidianHold.attack(false))
    }

    @Test fun safetyOrCancellationEndsTheDigEvenBeforeTheCoroutinePolls() {
        aimed = true
        assertTrue(hold.start())
        assertFalse(ObsidianHold.attack(false), "Clear vanilla attack delay even if already on target")
        assertTrue(ObsidianHold.attack(false))
        ready = false
        assertFalse(ObsidianHold.attack(false))
        ready = true
        assertFalse(ObsidianHold.attack(false))
    }

    @Test fun manualInputTakesOverAndTheBotDoesNotResumeOnRelease() {
        aimed = true
        assertTrue(hold.start())
        assertTrue(ObsidianHold.attack(true))
        assertEquals(0, starts)
        assertFalse(ObsidianHold.attack(false))
        assertTrue(ObsidianHold.attack(true))
    }

    @Test fun refusedStartNeverBecomesAHeldAttack() {
        val refused = ObsidianHold({ true }, { true }, { false })
        try {
            assertTrue(refused.start())
            assertFalse(ObsidianHold.attack(false))
            assertFalse(ObsidianHold.attack(false))
            assertFalse(refused.running())
        } finally {
            refused.release()
        }
    }
}
