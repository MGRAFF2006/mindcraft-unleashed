package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class ReachableLogTest {
    @Test
    fun leafUnderAnOverheadLogHidesTheCentreButLeavesOneSideExposed() {
        val eye = Vec3(0.5, 1.62, 0.5)
        val log = BlockPos(-1, 3, 0)
        val leaves = AABB(log.below())
        assertTrue(leaves.clip(eye, Vec3.atCenterOf(log)).isPresent)
        val face = ReachableLog.exposedFace(log, eye, 4.5) { leaves.clip(eye, it.aim).isEmpty }
        assertEquals(Direction.EAST, face?.side)
        assertNull(ReachableLog.exposedFace(log, eye, 4.5) { false })
        assertNull(ReachableLog.exposedFace(log.above(4), eye, 4.5) { true })
    }

    @Test
    fun breakingAReachableLogOnlyCountsWhenItsItemIsCollected() {
        val missed = ReachableLog.outcome("mangrove_log", 0, 1)
        assertEquals(ToolStatus.BLOCKED, missed.status)
        assertEquals(ToolCodes.NO_TARGET_DROPS, missed.code)
        assertEquals(ToolStatus.PARTIAL, ReachableLog.outcome("mangrove_log", 1, 2).status)
        assertEquals(ToolStatus.OK, ReachableLog.outcome("mangrove_log", 1, 1).status)
    }
}
