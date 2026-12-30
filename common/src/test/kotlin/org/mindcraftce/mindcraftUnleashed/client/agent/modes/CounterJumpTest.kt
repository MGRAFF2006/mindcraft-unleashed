package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CounterJumpTest {
    private val start = Vec3(0.5, 65.0, -0.5)
    private val jump = CounterJump()
    private val sword = Any()

    private fun allowed(
        elapsed: Int = 4, period: Float = 12.5f, type: String = "zombie", distance: Double = 2.4,
        level: Double = 0.0, healthy: Boolean = true, isolated: Boolean = true, enabled: Boolean = true, targetGrounded: Boolean = true,
    ) = jump.canLaunch(elapsed, ((elapsed + 0.5f) / period).coerceAtMost(1f), period, type, distance,
        level, healthy, isolated, enabled, targetGrounded)

    @Test fun neverDelaysFirstHitOrAnAlreadyChargedSwing() {
        assertFalse(allowed())
        jump.struck(true, true, 0.0)
        assertFalse(allowed(12))
        assertFalse(allowed(6))
        assertFalse(allowed(1))
        assertTrue(allowed())
    }

    @Test fun swordAndAxeComeReadyDuringDescent() {
        jump.struck(true, true, 0.0)
        for (period in listOf(12.5f, 20f, 22.222f, 25f)) {
            val charged = (0..30).first { it + 0.5f >= period }
            val launches = (0..charged).filter { allowed(it, period) }
            assertTrue(launches.isNotEmpty())
            for (launch in launches) assertTrue(charged - launch in 7..10)
        }
    }

    @Test fun swordWindowToleratesOrdinaryKnockbackFromLevelGround() {
        jump.struck(true, true, 0.0)
        for ((i, rise) in listOf(0.83, 0.94, 0.97).withIndex()) {
            assertTrue(allowed(elapsed = 3 + i, level = rise, targetGrounded = false))
            assertFalse(allowed(elapsed = 3 + i, level = rise, targetGrounded = true))
        }
        assertFalse(allowed(level = 1.4, targetGrounded = false))
        jump.struck(true, true, 1.0)
        assertFalse(allowed(level = 0.9, targetGrounded = false))
    }

    @Test fun skipsDangerousOrDisabledCounters() {
        jump.struck(true, true, 0.0)
        assertFalse(allowed(enabled = false))
        assertFalse(allowed(isolated = false))
        assertFalse(allowed(healthy = false))
        assertFalse(allowed(distance = 1.0))
        assertFalse(allowed(distance = 3.2))
        assertFalse(allowed(level = -1.0))
        for (type in listOf("spider", "creeper", "skeleton", "drowned", "mod:zombie"))
            assertFalse(allowed(type = type))
        assertTrue(allowed(type = "husk"))
    }

    @Test fun everyColumnIncludingCornersMustBeSafe() {
        assertTrue(clearLanding { _, _ -> true })
        for (x in -1..1) for (z in -1..1)
            assertFalse(clearLanding { dx, dz -> dx != x || dz != z })
    }

    @Test fun onlyOurOwnJumpCanExcuseBeingAirborne() {
        val high = start.add(0.0, 1.25, 0.0)
        assertNull(jump.airborneOrigin(1, high, false))
        jump.launched(4, start, 2, sword)
        assertNull(jump.airborneOrigin(4, start, true))
        assertEquals(start, jump.airborneOrigin(10, high, false))
        assertEquals(start, jump.airborneOrigin(13, high.add(0.0, -0.3, 0.0), false))
        jump.struck(false, true, 0.0)
        assertNull(jump.airborneOrigin(16, start, true))
        assertNull(jump.airborneOrigin(17, high, false))
        assertFalse(allowed(16, 25f))
    }

    @Test fun switchingItemsDisablesTheSwingButDoesNotRevokeSafeFlight() {
        jump.launched(4, start, 2, sword)
        assertTrue(jump.stillArmed(2, sword))
        assertFalse(jump.stillArmed(3, sword))
        assertFalse(jump.stillArmed(2, Any()))
        assertEquals(start, jump.airborneOrigin(9, start.add(0.0, 1.1, 0.0), false))
    }

    @Test fun knockbackFallsAndTimeoutRetireTheException() {
        for (offset in listOf(Vec3(0.3, 0.4, 0.3), Vec3(0.0, -0.1, 0.0), Vec3(0.0, 1.6, 0.0))) {
            jump.launched(4, start, 2, sword)
            assertNull(jump.airborneOrigin(9, start.add(offset), false))
            assertNull(jump.airborneOrigin(10, start, false))
        }
        jump.launched(4, start, 2, sword)
        assertNull(jump.airborneOrigin(18, start, false))
    }
}
