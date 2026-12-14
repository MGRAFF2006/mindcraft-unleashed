package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NetProgressGuardTest {
    private fun guard() = NetProgressGuard(totalMs = 180_000, windowMs = 45_000, minGain = 10.0, startMs = 0)

    @Test
    fun tripThatKeepsClosingInGoes() {
        val g = guard()
        for (t in 0L..170_000L step 1_000) assertNull(g.check(t, 1_000.0 - t / 200.0))
    }

    @Test
    fun stopsOnceDistanceHasNotDropped() {
        val g = guard()
        assertNull(g.check(0, 500.0))
        assertNull(g.check(20_000, 480.0))
        assertNull(g.check(40_000, 475.0))
        assertNull(g.check(60_000, 485.0))
        assertEquals(PathResult.TIMEOUT, g.check(65_000, 472.0))
    }

    @Test
    fun closerGoalFoundMidTripCounts() {
        val g = guard()
        assertNull(g.check(0, 500.0))
        assertNull(g.check(44_000, 120.0))
        assertNull(g.check(80_000, 118.0))
        assertEquals(PathResult.TIMEOUT, g.check(89_000, 118.0))
    }

    @Test
    fun totalCapEndsEvenSteadilyClosingTrip() {
        assertEquals(PathResult.TIMEOUT, guard().check(180_000, 1.0))
    }

    @Test
    fun noGoalYetStartsWindow() {
        val g = guard()
        assertNull(g.check(0, null))
        assertNull(g.check(50_000, null))
        assertNull(g.check(60_000, 300.0))
        assertNull(g.check(100_000, 299.0))
        assertEquals(PathResult.TIMEOUT, g.check(105_000, 299.0))
    }
}
