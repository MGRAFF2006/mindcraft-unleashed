package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.TargetFailures

class SightMiningSelectionTest {
    private val feet = BlockPos(10, 64, 10)
    private val failures = TargetFailures()
    private fun targets() = SightMining.Targets(failures::count) { failures.record(it, PathResult.FAILED) }

    @Test
    fun nearestSafeMatchWinsWithoutProbingUnrelatedOrMoreDistantFaces() {
        val unsafe = feet.east()
        val safe = feet.west(2)
        val survey = linkedMapOf(
            feet.below() to "ore", feet.north() to "stone", feet.east(25) to "ore",
            feet.south(4) to "ore", unsafe to "ore", safe to "ore", feet.east(5) to "ore"
        )
        val checked = mutableListOf<BlockPos>()
        val selection = targets()
        val result = selection.next(feet, survey, { it == "ore" }) {
            checked += it
            if (it == unsafe) "Unsafe face" else null
        }
        assertEquals(safe, result)
        assertEquals(listOf(feet.south(4), unsafe, safe), checked)
        assertNull(selection.reason)
    }

    @Test
    fun failedRoutesAndUnbreakableFacesAreSkippedAcrossCallsEvenWithinReach() {
        val timedOut = feet.east()
        val missed = feet.east(2)
        val alternative = feet.east(3)
        val survey = listOf(timedOut, missed, alternative).associateWith { "ore" }
        fun next(selection: SightMining.Targets) = selection.next(feet, survey, { true }) { null }
        val first = targets()
        assertEquals(timedOut, next(first))
        failures.record(timedOut, PathResult.TIMEOUT)
        first.missed("Route timed out")
        assertEquals(missed, next(first))
        first.missedDig(missed)
        assertEquals(alternative, next(first))
        assertNull(next(first), "A stale observation must not cause another attempt")
        assertEquals(alternative, next(targets()))
        failures.clear()
        assertEquals(timedOut, next(targets()))
    }

    @Test
    fun repeatedMissesStopBeforeTryingEveryVisibleFace() {
        val selection = targets()
        val survey = (1..12).associate { feet.east(it) to "ore" }
        fun next() = selection.next(feet, survey, { true }) { null }
        repeat(3) { selection.missedDig(checkNotNull(next())) }
        assertNull(next())
        assertTrue(selection.reason.orEmpty().contains("another side"))
        assertEquals(feet.east(4), targets().next(feet, survey, { true }) { null })
    }

    @Test
    fun onlyFullyGrownCropsAreEligibleAndYoungPlantsCanRipenWithoutAPathCooldown() {
        val young = feet.east()
        val ripe = feet.east(2)
        for (max in listOf(2, 3, 4, 7)) {
            val field = mutableMapOf(young to max - 1, ripe to max)
            val selection = targets()
            fun next() = selection.next(feet, field, { true }) { SightMining.cropBlocker(field.getValue(it), max) }
            assertEquals(ripe, next())
            assertNull(next())
            assertTrue(selection.reason.orEmpty().contains("mature"))
            field[young] = max
            assertEquals(young, next())
        }
    }
}
