package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HazardAbortGuardTest {
    @Test
    fun ordinaryCooldownsKeepTheirSafetyAnchorsButHideBothSourcesOfCoordinatesAfterSwitching() {
        val guard = HazardAbortGuard()
        val feet = BlockPos(10, 64, 10)
        val lava = feet.east()
        val target = feet.north(8)
        val names = listOf("iron_ore")
        val detail = "hazard: lava near (11, 64, 10)"
        val cause = StopCause(StopKind.HAZARD, detail, lava, 1000, lava = true)
        guard.recordYAbort(16, 64, lava, detail, 1000)
        guard.recordBlockAbort(target, lava, detail, 1000)
        guard.recordMineAbort(names, "overworld", feet, cause)

        val descent = checkNotNull(guard.recentYAbort(16, feet, 2000))
        val walk = checkNotNull(guard.recentBlockAbort(target, feet, 2000))
        val mine = checkNotNull(guard.recentMineAbort(names, "overworld", feet, 2000))
        assertEquals(lava, descent.hazardPos)
        assertEquals(lava, walk.hazardPos)
        assertEquals(lava, mine.forTools(true).pos)
        for (report in listOf(descent.description(true), walk.description(true), mine.forTools(true).detail)) {
            assertFalse(report.any { it.isDigit() }, report)
            assertTrue("hazard" in report, report)
        }
        assertTrue(detail in descent.description(false))
        assertTrue(detail in walk.description(false))
        assertEquals(detail, mine.forTools(false).detail)
    }

    @Test fun climbingAfterRelocationKeepsTheNewColumnPastTheRefusalCooldown() {
        val guard = HazardAbortGuard()
        val start = BlockPos(295, 18, -591)
        val lava = BlockPos(277, 23, -593)
        guard.rememberClimb("overworld", 69, lava, 1000)
        fun target(from: BlockPos = start, y: Int = 69, now: Long = 120000) =
            guard.climbTarget("overworld", from, y, now)
        assertTrue(target() == BlockPos(295, 69, -591))
        assertNull(target(lava.east(4)))
        assertNull(target(start.above(8)))
        assertNull(target(start.east(48)))
        assertNull(target(y = 3))
        assertNull(target(now = 181001))
        assertNull(guard.climbTarget("nether", start, 69, 120000))
        guard.clear()
        assertNull(target())
    }

    @Test
    fun ordinaryMiningTimeoutEnablesOneStationaryAttemptButManualStopDoesNot() {
        val guard = HazardAbortGuard()
        val pos = BlockPos(4, 68, 11)
        val names = listOf("oak_log")
        guard.recordMineOutcome(names, "overworld", pos, PathOutcome(PathResult.CANCELLED, StopCause(StopKind.STOPPED, "stop", pos)))
        assertNull(guard.recentMineAbort(names, "overworld", pos))
        guard.recordMineOutcome(names, "overworld", pos, PathOutcome(PathResult.TIMEOUT))
        val cause = guard.recentMineAbort(names, "overworld", pos)!!
        assertTrue(guard.tryInPlaceOnce(cause, pos))
        assertFalse(guard.tryInPlaceOnce(cause, pos))
    }

    @Test
    fun miningRecoveryFollowsTheActualStallAndExpiresAfterMovementOrWorldChange() {
        val guard = HazardAbortGuard()
        val start = BlockPos(4, 68, 11)
        val names = listOf("minecraft:mangrove_log", "oak_log")
        val cause = StopCause(StopKind.HAZARD, "No new ground", start, atMs = 1_000L)
        guard.recordMineOutcome(names, "overworld", start, PathOutcome(PathResult.CANCELLED, cause))
        assertFalse(guard.tryInPlaceOnce(cause, start.east()))
        assertTrue(guard.tryInPlaceOnce(cause, start))
        assertFalse(guard.tryInPlaceOnce(cause, start))
        val same = listOf("oak_log", "mangrove_log")
        assertNotNull(guard.recentMineAbort(same, "overworld", start.above(), 30_000L))
        assertNull(guard.recentMineAbort(same, "overworld", start.east(3), 30_000L))
        assertNull(guard.recentMineAbort(same, "nether", start, 30_000L))
        assertNull(guard.recentMineAbort(listOf("oak_log"), "overworld", start, 30_000L))
        assertNull(guard.recentMineAbort(same, "overworld", start, 62_000L))
        guard.recordMineAbort(names, "overworld", start, cause.copy(kind = StopKind.STOPPED))
        assertNull(guard.recentMineAbort(same, "overworld", start, 2_000L))
        guard.recordMineAbort(names, "overworld", start, cause.copy(pos = null))
        assertNull(guard.recentMineAbort(same, "overworld", start, 2_000L))
        val lava = cause.copy(pos = start.east())
        guard.recordMineAbort(names, "overworld", start, lava)
        assertFalse(guard.tryInPlaceOnce(lava, start))
        guard.clear()
        assertNull(guard.recentMineAbort(same, "overworld", start, 2_000L))
    }

    @Test
    fun refusesRepeatedDescentNearRecentLavaAbort() {
        val guard = HazardAbortGuard(ttlMs = 60_000L, yClearanceBlocks = 12)
        guard.recordYAbort(targetY = -59, startY = 64, hazardPos = BlockPos(-62, 29, 121), detail = "hazard: lava", nowMs = 1_000L)

        assertNotNull(guard.recentYAbort(-59, BlockPos(-58, 29, 121), nowMs = 5_000L))
        assertNotNull(guard.recentYAbort(-50, BlockPos(-58, 29, 121), nowMs = 5_000L))
        assertNull(guard.recentYAbort(64, BlockPos(-58, 29, 121), nowMs = 5_000L))
        assertNull(guard.recentYAbort(-59, BlockPos(-49, 29, 121), nowMs = 5_000L))
        assertNull(guard.recentYAbort(-59, BlockPos(-58, 29, 121), nowMs = 62_000L))
    }

    @Test
    fun refusesRepeatedGoToBlockNearHazardAbortedTarget() {
        val guard = HazardAbortGuard(ttlMs = 60_000L, blockClearanceBlocks = 12)
        val target = BlockPos(10, 5, 20)
        guard.recordBlockAbort(target, BlockPos(10, 8, 20), "hazard: lava", nowMs = 1_000L)

        assertNotNull(guard.recentBlockAbort(target, BlockPos(12, 8, 20), nowMs = 5_000L))
        assertNotNull(guard.recentBlockAbort(BlockPos(11, 5, 20), BlockPos(12, 8, 20), nowMs = 5_000L))
        assertNull(guard.recentBlockAbort(BlockPos(30, 5, 20), BlockPos(12, 8, 20), nowMs = 5_000L))
        assertNull(guard.recentBlockAbort(target, BlockPos(25, 8, 20), nowMs = 5_000L))

        guard.clear()
        assertNull(guard.recentBlockAbort(target, BlockPos(12, 8, 20), nowMs = 5_000L))
    }
}
