package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FieldHydrationTest {
    private fun field(x1: Int, z1: Int, x2: Int, z2: Int, y: Int = -61) =
        (x1..x2).flatMap { x -> (z1..z2).map { z -> BlockPos(x, y, z) } }

    @Test
    fun testWaterReaches4Blocks() {
        val w = BlockPos(0, -61, 0)
        assertTrue(FieldHydration.reaches(w, BlockPos(4, -61, -4)))
        assertTrue(!FieldHydration.reaches(w, BlockPos(5, -61, 0)))
        assertTrue(FieldHydration.reaches(BlockPos(0, -60, 0), BlockPos(1, -61, 0)), "water one above")
        assertTrue(!FieldHydration.reaches(BlockPos(0, -62, 0), BlockPos(1, -61, 0)), "water below the farmland does not count")
    }

    @Test
    fun oneSourceInMiddle() {
        val cells = field(0, 0, 8, 8)
        val dry = FieldHydration.dryCells(cells) { false }
        assertEquals(81, dry.size)
        val w = FieldHydration.waterCell(cells, dry)
        assertEquals(BlockPos(4, -61, 4), w)
        assertTrue(FieldHydration.dryCells(cells) { it == w }.isEmpty())
    }

    @Test
    fun widerFieldGetsCellThatWetsMost() {
        val cells = field(0, 0, 12, 4)
        val w = FieldHydration.waterCell(cells, cells)!!
        val left = FieldHydration.dryCells(cells) { it == w }
        assertEquals(4 * 5, left.size, "a 13x5 field keeps a 4-wide strip dry")
    }

    @Test
    fun noWaterCellWhenNothingIsDry() {
        assertNull(FieldHydration.waterCell(field(0, 0, 2, 2), emptyList()))
    }
}
