package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class GoToBlockArrivalTest {
    @Test
    fun stoppingShortOfSolidTargetReportsFailure() {
        val r = GoToBlockTool.arrival(BlockPos(-32, -61, -201), BlockPos(0, -61, -169), BlockPos(-30, -61, -199), targetSolid = true)
        assertEquals(ToolStatus.FAILED, r.status)
        assertEquals(ToolCodes.INCOMPLETE, r.code)
        assertTrue(r.text.contains("stopped at (-30, -61, -199)"), r.text)
        assertTrue(r.text.contains("go to (-32, -60, -201)"), r.text)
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
