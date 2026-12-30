package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.AABB
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.RequiredDimension
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class SightMiningTest {
    @Test
    fun fullAndPartialSupportsAreProtectedAcrossTheEntireFootprint() {
        val block = BlockPos(2, -59, 4)
        for (height in listOf(0.5, 0.875, 1.0)) {
            val feet = block.y + height
            val bounds = AABB(2.6, feet, 4.2, 3.2, feet + 1.8, 4.8)
            assertTrue(SightMining.supportsPlayer(block, bounds))
            assertTrue(SightMining.supportsPlayer(block.east(), bounds))
            assertFalse(SightMining.supportsPlayer(block.south(), bounds))
            assertFalse(SightMining.supportsPlayer(block.above(), bounds))
        }
    }

    @Test
    fun cropPickupAndProgressCountOnlyProduceEvenWhenSeedsAlsoDrop() {
        for ((crop, item) in listOf("minecraft:wheat" to "wheat", "beetroots" to "beetroot")) {
            val targets = listOf(crop)
            val produce = Identifier.parse(item)
            val seeds = Identifier.parse("${item}_seeds")
            assertEquals(setOf(produce), MiningOutcome.dropsOf(targets))
            assertEquals(0, MiningOutcome.targetGain(targets, mapOf(seeds to 4)))
            assertEquals(2, MiningOutcome.targetGain(targets, mapOf(seeds to 4, produce to 2)))
        }
    }

    @Test
    fun onlyARecognizedOreFamilySuggestsTunnelingAtDepth() {
        val surface = RequiredDimension.OVERWORLD
        assertEquals(-59, SightMining.depth(listOf("minecraft:deepslate_diamond_ore"), surface))
        assertEquals(16, SightMining.depth(listOf("iron_ore", "deepslate_iron_ore"), surface))
        assertEquals(15, SightMining.depth(listOf("ancient_debris"), RequiredDimension.NETHER))
        assertNull(SightMining.depth(listOf("ancient_debris"), surface))
        assertNull(SightMining.depth(listOf("diamond_ore"), RequiredDimension.NETHER))
        assertNull(SightMining.depth(listOf("diamond_ore", "oak_log"), surface))
        assertNull(SightMining.depth(listOf("stone"), surface))
        assertNull(SightMining.depth(emptyList(), surface))
    }

    @Test
    fun tunnelRevealsOnlyTheNextColumnFromTheTopDown() {
        val feet = BlockPos(2, -58, 4)
        val next = feet.east()
        val open = mutableSetOf<BlockPos>()
        val visible = mutableSetOf<BlockPos>()
        fun step() = SightMining.nextColumn(feet, Direction.EAST,
            air = { check(it == next || it == next.above()); it in open },
            visibleRock = { it in visible },
            supported = { check(it == next.below()); it in visible })

        visible += next.east()
        assertNull(step(), "A hidden rock behind the wall must not steer the dig")
        visible += next.above()
        assertEquals(SightMining.Step(next.above(), true), step())
        open += next.above()
        assertNull(step(), "Never dig an unobserved, protected or non-rock lower cell")
        visible += next
        assertEquals(SightMining.Step(next, true), step())
        open += next
        assertNull(step(), "Do not step over a drop")
        visible += next.below()
        assertEquals(SightMining.Step(next, false), step())
    }

    @Test
    fun onlyTargetDropsCountAndAMissCanTriggerTheExistingDepthStrategy() {
        val miss = SightMining.report("diamond_ore", 2, 0, 16, "Look elsewhere")
        assertEquals(ToolStatus.FAILED, miss.status)
        assertEquals(SightMining.EMPTY_BRANCH, miss.code)
        assertEquals(ToolCodes.NOT_FOUND, SightMining.report("diamond_ore", 2, 0, 15, "Stopped").code)
        assertEquals(ToolStatus.PARTIAL, SightMining.report("diamond_ore", 2, 1, 16, "Next vein").status)
        assertEquals(ToolStatus.OK, SightMining.report("diamond_ore", 2, 3, 5, "").status)
    }
}
