package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlacedBlocksTest {
    private val chest = "minecraft:chest"
    private val turtle = "mod:turtle"

    @Test
    fun tracksExactBlockType() {
        val placed = PlacedBlocks()
        val p = BlockPos(1, 64, 1)
        placed.record(p, "minecraft:dirt", hasBlockEntity = false)
        assertTrue(placed.isOwn(p, "minecraft:dirt", false))
        assertFalse(placed.isOwn(p, "minecraft:farmland", false))
        assertFalse(placed.isOwn(BlockPos(2, 64, 1), "minecraft:dirt", false))
        placed.forget(p)
        assertFalse(placed.isOwn(p, "minecraft:dirt", false))
    }

    @Test
    fun matchesPlacedBlockEntityTypeWithinEntityRadius() {
        val placed = PlacedBlocks(entityRadius = 24)
        placed.record(BlockPos(0, 64, 0), turtle, hasBlockEntity = true)
        assertTrue(placed.isOwn(BlockPos(9, 66, -5), turtle, true))
        assertFalse(placed.isOwn(BlockPos(30, 64, 0), turtle, true))
        assertFalse(placed.isOwn(BlockPos(3, 64, 0), chest, true))
    }

    @Test
    fun evictsOldestEntriesPastCapacity() {
        val placed = PlacedBlocks(capacity = 3)
        (0..4).forEach { placed.record(BlockPos(it, 64, 0), "minecraft:stone", false) }
        assertEquals(3, placed.size)
        assertFalse(placed.isOwn(BlockPos(0, 64, 0), "minecraft:stone", false))
        assertTrue(placed.isOwn(BlockPos(4, 64, 0), "minecraft:stone", false))
        placed.record(BlockPos(0, 64, 9), chest, true)
        placed.clear()
        assertEquals(0, placed.size)
        assertFalse(placed.isOwn(BlockPos(0, 64, 9), chest, true))
    }

    @Test
    fun refusalMessageIncludesBlockDescription() {
        val text = PlacedBlocks.refusal("the chest at (1, 2, 3) was")
        assertTrue(text.startsWith("Refused: the chest at (1, 2, 3) was placed by you"), text)
        assertTrue(text.contains("breakPlaced=true"), text)
    }
}
