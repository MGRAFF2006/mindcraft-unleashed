package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WaterCurrentTest {
    private val flow = BlockPos(3, -27, 4)
    private val inlet = flow.east()
    private val water = setOf(flow, flow.below(), inlet)
    private val floor = setOf(flow.below(2), inlet.below())

    @Test
    fun aimAtTheSupportUnderTheSourceEvenWhenBobbing() {
        for (feet in listOf(flow, flow.above())) {
            val support = currentSupport(feet, water::contains, { it == inlet }, floor::contains)
            assertEquals(BlockPos(4, -28, 4), support)
        }
    }

    @Test
    fun refuseDeepDropsUnsupportedSourcesAndAmbiguousCurrents() {
        for (missing in floor) {
            assertNull(currentSupport(flow, water::contains, { it == inlet }, (floor - missing)::contains))
        }
        assertNull(currentSupport(flow, water::contains, { false }, floor::contains))
        assertNull(currentSupport(flow, water::contains, { true }, floor::contains))
        for (extra in listOf(flow.west(), flow.above(), inlet.above())) {
            assertNull(currentSupport(flow, (water + extra)::contains, { it == inlet }, floor::contains))
        }
    }
}
