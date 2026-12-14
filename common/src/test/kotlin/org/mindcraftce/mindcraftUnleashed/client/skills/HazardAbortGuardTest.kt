package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HazardAbortGuardTest {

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
