package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlacementCellsTest {
    private val feet = BlockPos(0, 64, 0)
    private val eye = Vec3(0.5, 65.62, 0.5)
    private val player = AABB(0.2, 64.0, 0.2, 0.8, 65.8, 0.8)

    private fun world(solid: Set<BlockPos> = emptySet()): Pair<(BlockPos) -> Boolean, (BlockPos) -> Boolean> {
        val isSolid = { p: BlockPos -> p.y <= 63 || p in solid }
        return Pair({ p: BlockPos -> !isSolid(p) }, isSolid)
    }

    private fun pick(bodies: List<AABB> = listOf(player), solid: Set<BlockPos> = emptySet()): List<BlockPos> {
        val (air, floor) = world(solid)
        return PlacementCells.candidates(feet, eye, bodies, air, floor)
    }

    @Test
    fun testOnOpenGroundNearestCell() {
        val first = pick().first()
        assertEquals(64, first.y)
        assertEquals(1, first.distManhattan(feet))
    }

    @Test
    fun neverBotSOwnFeet() {
        val cells = pick()
        assertFalse(feet in cells)
        assertFalse(feet.above() in cells)
    }

    @Test
    fun playerStraddlingTwoCellsBlocks() {
        val straddling = AABB(0.7, 64.0, 0.2, 1.3, 65.8, 0.8)
        val cells = pick(bodies = listOf(straddling))
        assertFalse(BlockPos(0, 64, 0) in cells)
        assertFalse(BlockPos(1, 64, 0) in cells)
    }

    @Test
    fun skipsCellAnotherEntityStands() {
        val cow = AABB(1.05, 64.0, 0.05, 1.95, 65.4, 0.95)
        assertFalse(BlockPos(1, 64, 0) in pick(bodies = listOf(player, cow)))
    }

    @Test
    fun testNeedsSturdyFloorUnderCell() {
        val (air, _) = world()
        val cells = PlacementCells.candidates(feet, eye, listOf(player), air, sturdyFloor = { it != BlockPos(1, 63, 0) && it.y <= 63 })
        assertFalse(BlockPos(1, 64, 0) in cells)
        assertTrue(BlockPos(-1, 64, 0) in cells)
    }

    @Test
    fun placesOnRimWhenSurrounded() {
        val walls = buildSet { for (dx in -3..3) for (dz in -3..3) if (dx != 0 || dz != 0) add(BlockPos(dx, 64, dz)) }
        val first = pick(solid = walls).first()
        assertEquals(65, first.y)
        assertEquals(1, Math.abs(first.x) + Math.abs(first.z))
    }

    @Test
    fun neverCellBehindWall() {
        val (air, floor) = world()
        val cells = PlacementCells.candidates(feet, eye, listOf(player), air, floor, floorVisible = { it.x < 2 })
        assertTrue(cells.isNotEmpty())
        assertTrue(cells.none { it.x >= 2 })
    }

    @Test
    fun nothingInClosedPocket() {
        val shell = buildSet {
            for (dx in -3..3) for (dy in 0..2) for (dz in -3..3) {
                val p = BlockPos(dx, 64 + dy, dz)
                if (p != feet && p != feet.above()) add(p)
            }
        }
        assertTrue(pick(solid = shell).isEmpty())
    }

    @Test
    fun staysWithinReach() {
        val cells = pick()
        assertTrue(cells.isNotEmpty())
        cells.forEach {
            assertTrue(eye.distanceToSqr(Vec3.atCenterOf(it)) <= PlacementCells.REACH * PlacementCells.REACH)
            assertTrue(feet.distManhattan(it) <= PlacementCells.MAX_MANHATTAN)
        }
    }
}
