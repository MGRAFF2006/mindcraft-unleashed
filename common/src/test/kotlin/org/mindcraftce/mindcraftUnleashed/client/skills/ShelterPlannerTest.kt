package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Cell
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Plan

class ShelterPlannerTest {
    private val feet = BlockPos(0, -60, 0)

    private fun terrain(overrides: Map<BlockPos, Cell> = emptyMap()): (BlockPos) -> Cell = { p ->
        overrides[p] ?: when {
            p.y >= -60 -> Cell.AIR
            p.y == -64 -> Cell.HARD
            else -> Cell.SOLID
        }
    }

    @Test
    fun openFlatGroundDigsThree() {
        val plan = ShelterPlanner.plan(feet, terrain(), blocks = 0, drops = { true })
        assertEquals(Plan.Pocket("dug-down", listOf(feet.below(), feet.below(2), feet.below(3)), feet.below(3), listOf(feet.below())), plan)
    }

    @Test
    fun dugPocketIsEnclosedOnceRoofed() {
        val sealed = terrain(mapOf(feet.below(2) to Cell.AIR, feet.below(3) to Cell.AIR))
        assertTrue(ShelterPlanner.enclosed(feet.below(3), sealed))
        assertEquals(Plan.Enclosed, ShelterPlanner.plan(feet.below(3), sealed, 0))
    }

    @Test
    fun diggingDownNeedsBlockForRoof() {
        val plan = ShelterPlanner.plan(feet, terrain(), blocks = 0, drops = { false })
        assertNull(plan)
        assertEquals(9, ShelterPlanner.wallsNeeded(feet, terrain()))
    }

    @Test
    fun waterNextToPocketMeansWallsInstead() {
        val wet = terrain(mapOf(BlockPos(1, -62, 0) to Cell.FLUID))
        val plan = ShelterPlanner.plan(feet, wet, blocks = 32)
        assertTrue(plan is Plan.Walls, plan.toString())
        plan as Plan.Walls
        assertEquals(9, plan.place.size)
        assertEquals(feet.above(2), plan.place.last())
        assertTrue(plan.place.take(4).all { it.y == feet.y })
    }

    @Test
    fun caveUnderFloorBlocksDigging() {
        val cave = terrain(mapOf(feet.below(4) to Cell.AIR))
        assertTrue(ShelterPlanner.plan(feet, cave, blocks = 32) is Plan.Walls)
        assertNull(ShelterPlanner.plan(feet, cave, blocks = 3))
    }

    @Test
    fun digsTwoBlockPocketIntoAdjacentHillside() {
        val hill: (BlockPos) -> Cell = { p ->
            when {
                p.x >= 1 && p.y <= -55 -> Cell.SOLID
                p.y >= -60 -> Cell.AIR
                p.y == -64 -> Cell.HARD
                else -> Cell.SOLID
            }
        }
        val east = feet.east()
        assertEquals(Plan.Pocket("hillside", listOf(east.above(), east), east, listOf(feet, feet.above())),
            ShelterPlanner.plan(feet, hill, blocks = 2))
    }

    @Test
    fun existingWallsAreNotPlacedAgain() {
        val corner = terrain(mapOf(feet.north() to Cell.SOLID, feet.north().above() to Cell.SOLID, feet.below(2) to Cell.FLUID))
        val plan = ShelterPlanner.plan(feet, corner, blocks = 7) as Plan.Walls
        assertEquals(7, plan.place.size)
        assertTrue(feet.north() !in plan.place)
    }

    @Test
    fun sandRoofIsNotTrusted() {
        val sandRoof = terrain(mapOf(feet.above(2) to Cell.FALLING) + listOf(feet.north(), feet.south(), feet.east(), feet.west())
            .flatMap { listOf(it to Cell.SOLID, it.above() to Cell.SOLID) })
        assertTrue(!ShelterPlanner.enclosed(feet, sandRoof))
    }

    @Test
    fun buildsWallsInsteadOfDigging() {
        val thin = terrain(mapOf(feet.below(3) to Cell.HARD))
        val plan = ShelterPlanner.plan(feet, thin, blocks = 32, drops = { true }, minY = -64)
        assertTrue(plan is Plan.Walls, plan.toString())
    }

    @Test
    fun doesNotDig() {
        val bottomless: (BlockPos) -> Cell = { p -> if (p.y >= -60) Cell.AIR else Cell.SOLID }
        assertTrue(ShelterPlanner.plan(feet, bottomless, blocks = 0, drops = { true }) is Plan.Pocket)
        assertNull(ShelterPlanner.plan(feet, bottomless, blocks = 0, drops = { true }, minY = -63))
        assertTrue(ShelterPlanner.plan(feet, bottomless, blocks = 9, drops = { true }, minY = -63) is Plan.Walls)
        assertTrue(ShelterPlanner.plan(feet, terrain(), blocks = 0, drops = { true }, minY = -64) is Plan.Pocket)
    }

    @Test
    fun placesOnlyOpenWalls() {
        assertTrue(ShelterPlanner.plan(feet, terrain(), blocks = 9, drops = { true }, allowDig = false) is Plan.Walls)
        val inShaft = feet.below()
        val dug = terrain(mapOf(inShaft to Cell.AIR))
        val plan = ShelterPlanner.plan(inShaft, dug, blocks = 9, allowDig = false) as Plan.Walls
        assertEquals(5, plan.place.size)
        assertTrue(plan.place.all { it.y >= feet.y })
    }
}
