package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.TargetFailures
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class GoToBlockArrivalTest {
    @Test
    fun stoppingAboveTheTargetCountsAsAMissEvenIfThePathfinderWentIdle() {
        val goal = BlockPos(-56, 29, -53)
        val ledge = BlockPos(-55, 59, -53)
        val first = GoToBlockTool.arrival(goal, BlockPos(-62, 76, -62), ledge, false)
        val retry = GoToBlockTool.arrival(goal, ledge, ledge, false)
        val reached = GoToBlockTool.arrival(goal, ledge, goal.above(), false)
        val failures = TargetFailures()
        for (miss in listOf(first, retry)) {
            failures.record(goal, PathResult.SUCCESS, deferSuccess = true)
            failures.record(goal, checkNotNull(GoToBlockTool.arrivalUpdate(miss, deferred = true)))
        }
        assertEquals(2, failures.count(goal))
        failures.record(goal, PathResult.CANCELLED)
        assertEquals(2, failures.count(goal))
        failures.record(goal, checkNotNull(GoToBlockTool.arrivalUpdate(reached, deferred = true)))
        assertEquals(0, failures.count(goal))
        failures.record(goal, PathResult.TIMEOUT)
        failures.record(goal, PathResult.SUCCESS)
        assertEquals(0, failures.count(goal))
        assertEquals(null, GoToBlockTool.arrivalUpdate(reached, deferred = false))
        assertEquals(PathResult.FAILED, GoToBlockTool.arrivalUpdate(retry, deferred = false))
    }

    @Test
    fun stoppingShortOfSolidTargetReportsFailure() {
        val r = GoToBlockTool.arrival(BlockPos(-32, -61, -201), BlockPos(0, -61, -169), BlockPos(-30, -61, -199), targetSolid = true)
        assertEquals(ToolStatus.FAILED, r.status)
        assertEquals(ToolCodes.INCOMPLETE, r.code)
        assertTrue(r.text.contains("stopped at (-30, -61, -199)"), r.text)
        assertTrue(r.text.contains("go to (-32, -60, -201)"), r.text)
    }

    @Test
    fun shortStopChoosesAnOpenNeighborWithoutRetryingTheObstruction() {
        val goal = BlockPos(4, 64, 0)
        val start = BlockPos(0, 64, 0)
        assertEquals(BlockPos(3, 64, 0), GoToBlockTool.landing(start, goal) { it != goal })
        assertEquals(null, GoToBlockTool.landing(start, goal) { it.x != 2 })
        assertEquals(null, GoToBlockTool.landing(start, goal.above(3)) { true })
        assertEquals(null, GoToBlockTool.landing(start, goal.east(8)) { true })
        assertEquals(null, GoToBlockTool.landing(goal.west(), goal) { true })
    }

    @Test
    fun arrivesWhenAtAdjacent() {
        val t = BlockPos(10, 64, 10)
        assertEquals(ToolStatus.OK, GoToBlockTool.arrival(t, BlockPos.ZERO, t, false).status)
        assertEquals(ToolStatus.OK, GoToBlockTool.arrival(t, BlockPos.ZERO, BlockPos(11, 64, 9), false).status)
        assertEquals(ToolStatus.OK, GoToBlockTool.arrival(t, BlockPos.ZERO, BlockPos(10, 65, 10), true).status)
    }

    @Test
    fun zeroMovementReportsUnreachable() {
        val here = BlockPos(0, 64, 0)
        val r = GoToBlockTool.arrival(BlockPos(20, 64, 0), here, here, targetSolid = false)
        assertEquals(ToolCodes.UNREACHABLE, r.code)
        assertTrue(!r.text.contains("solid"), r.text)
    }
}
