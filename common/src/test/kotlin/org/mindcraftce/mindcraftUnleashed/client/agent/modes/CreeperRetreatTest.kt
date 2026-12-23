package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.CombatTactics

class CreeperRetreatTest {
    @Test
    fun incomingCreeperInterruptsAnExistingRouteAfterReleasingItsControls() = runBlocking {
        var approaching = false
        var released = false
        var stopped = false
        val interrupted = withTimeout(2_000) {
            retreatUntilCreeper(
                danger = { CombatTactics.urgentCreeper(if (approaching) 5.0 else 8.0, false, true, false) },
                stopNavigation = {
                    assertTrue(released)
                    stopped = true
                },
                retreat = {
                    approaching = true
                    try {
                        awaitCancellation()
                    } finally {
                        released = true
                    }
                },
            )
        }
        assertTrue(interrupted)
        assertTrue(stopped)
    }

    @Test
    fun immediateDangerSkipsTheRouteAndClearRoutesFinish() = runBlocking {
        var shelterPathActive = true
        assertTrue(retreatUntilCreeper({ true }, { shelterPathActive = false }) { error("Started a path during a fuse") })
        assertFalse(shelterPathActive)
        var arrived = false
        assertFalse(retreatUntilCreeper({ false }, { error("Stopped a clear route") }) { arrived = true })
        assertTrue(arrived)
    }

    @Test
    fun fleeBeyondFuseRangeWithoutReactingToHiddenOrDistantCreepers() {
        assertFalse(CombatTactics.urgentCreeper(3.0, fusing = false, visible = false, escaping = false))
        assertTrue(CombatTactics.urgentCreeper(6.5, fusing = true, visible = false, escaping = false))
        assertFalse(CombatTactics.urgentCreeper(6.5, fusing = false, visible = true, escaping = false))
        assertTrue(CombatTactics.urgentCreeper(6.5, fusing = false, visible = true, escaping = true))
        assertFalse(CombatTactics.urgentCreeper(8.0, fusing = true, visible = true, escaping = true))
    }
}
