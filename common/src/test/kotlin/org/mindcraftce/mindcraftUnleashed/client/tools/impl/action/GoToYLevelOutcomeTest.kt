package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class GoToYLevelOutcomeTest {
    @Test
    fun idleFinishWithoutVerticalMovementReportsUnreachable() {
        val r = GoToYLevelTool.outcome(PathResult.SUCCESS, targetY = 62, startY = -61, finalY = -61)
        assertEquals(ToolStatus.FAILED, r.status)
        assertEquals(ToolCodes.UNREACHABLE, r.code)
        assertTrue(r.text.contains("still at Y=-61"), r.text)
    }

    @Test
    fun reachingTargetReportsFinalY() {
        val r = GoToYLevelTool.outcome(PathResult.SUCCESS, targetY = 16, startY = 64, finalY = 16)
        assertEquals(ToolStatus.OK, r.status)
        assertEquals("Reached Y=16 (was at Y=64)", r.text)
        assertEquals(ToolStatus.OK, GoToYLevelTool.outcome(PathResult.SUCCESS, 62, -40, 61).status)
    }

    @Test
    fun stoppingShortOfTargetReportsIncomplete() {
        val r = GoToYLevelTool.outcome(PathResult.SUCCESS, targetY = 62, startY = -61, finalY = -30)
        assertEquals(ToolStatus.FAILED, r.status)
        assertEquals(ToolCodes.INCOMPLETE, r.code)
    }

    @Test
    fun preservesTimeout() {
        assertEquals(ToolCodes.TIMEOUT, GoToYLevelTool.outcome(PathResult.TIMEOUT, 62, 0, 10).code)
        assertEquals(ToolStatus.CANCELLED, GoToYLevelTool.outcome(PathResult.CANCELLED, 62, 0, 10).status)
    }

    @Test
    fun fairPlayKeepsLavaForClimbAvoidanceAndOutOfToolTextAndBlockers() {
        val lava = BlockPos(-612, 29, 121)
        val cause = StopCause(StopKind.HAZARD, "hazard: in lava at (-612, 29, 121)", lava, lava = true)
        val safe = cause.forTools(true)
        assertTrue(safe.lava)
        assertEquals(lava, safe.pos)
        val climb = GoToYLevelTool.outcome(PathResult.CANCELLED, 70, 25, 28, safe)
        val mining = MiningOutcome.interrupted("iron_ore", 0, "0 collected", safe.detail)
        for (result in listOf(climb, mining)) {
            assertEquals(ToolStatus.BLOCKED, result.status)
            assertEquals(safe.detail, result.blocker)
            for (coordinate in listOf("-612", "29", "121")) {
                assertFalse(coordinate in result.text, result.text)
                assertFalse(coordinate in result.blocker.orEmpty())
            }
        }
        assertEquals(cause, cause.forTools(false))
    }

    @Test
    fun surfacesHazardCancelCause() {
        val cause = StopCause(StopKind.HAZARD, "hazard: lava near (-62, 29, 121)", BlockPos(-62, 29, 121))
        val r = GoToYLevelTool.outcome(PathResult.CANCELLED, targetY = -59, startY = 64, finalY = 29, cause = cause)
        assertEquals(ToolStatus.BLOCKED, r.status)
        assertEquals(cause.detail, r.blocker)
        assertTrue(r.text.contains("lava"), r.text)
        assertTrue(r.text.contains("Y=29"), r.text)
        assertTrue(r.text.contains("horizontally"), r.text)
    }
}
