package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TunnelExitTest {
    @Test fun rankAwayFromLavaAndRequireEveryCellAndDestination() {
        val start = BlockPos(279, 18, -591)
        val lava = BlockPos(277, 23, -593)
        fun eastOnly(blocked: BlockPos?) = GoToYLevelTool.tunnelExit(start, lava,
            { it.x > start.x }, { it != blocked })
        assertEquals(start.east(16), eastOnly(null))
        assertNull(eastOnly(start.east(8)))
        assertNull(eastOnly(start.east(16)))
        assertNull(GoToYLevelTool.tunnelExit(start, lava, { false }, { true }))
        assertEquals(start.south(16), GoToYLevelTool.tunnelExit(start, start.north(), { true }, { true }))
    }
}
