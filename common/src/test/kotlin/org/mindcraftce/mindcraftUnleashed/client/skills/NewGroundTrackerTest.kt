package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class NewGroundTrackerTest {
    @Test
    fun straightSwimKeepsFindingNewGround() {
        val t = NewGroundTracker(60_000)
        for (i in 0 until 200) assertTrue(t.visit(-113, 62, -688 - i, i * 250L), "block $i")
    }

    @Test
    fun circlingInOpenWaterStopsCounting() {
        val t = NewGroundTracker(60_000)
        fun cell(step: Int): Triple<Int, Int, Int> {
            val a = step * 2 * Math.PI / 40
            return Triple((-113 + 6 * cos(a)).roundToInt(), 62 + step % 2, (-688 + 6 * sin(a)).roundToInt())
        }
        var fresh = 0
        for (step in 0 until 40) cell(step).let { (x, y, z) -> if (t.visit(x, y, z, step * 200L)) fresh++ }
        assertTrue(fresh > 0)
        for (step in 40 until 600) cell(step).let { (x, y, z) -> assertFalse(t.visit(x, y, z, step * 200L), "lap step $step") }
    }

    @Test
    fun bobbingInPlaceIsNoProgress() {
        val t = NewGroundTracker(60_000)
        assertTrue(t.visit(0, 62, 0, 0))
        assertTrue(t.visit(0, 63, 0, 500))
        for (ms in 1_000L..59_000L step 500) assertFalse(t.visit(0, 62 + (ms / 500 % 2).toInt(), 0, ms))
        assertTrue(t.visit(5, 62, 5, 60_000))
        assertTrue(t.visit(0, 62, 0, 200_000))
    }

    @Test
    fun negativeCoordinatesDoNotCollide() {
        val t = NewGroundTracker(60_000)
        assertTrue(t.visit(-1, -60, -1, 0))
        assertTrue(t.visit(1, -60, 1, 0))
        assertTrue(t.visit(-1, 60, -1, 0))
        assertTrue(t.visit(-1, -60, 1, 0))
    }
}
