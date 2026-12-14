package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class FluidLogisticsTest {

    @Test
    fun lavaStandOffsetsStayOutsideAdjacentDy() {
        val lavaOffsets = FluidScoop.standOffsets(isLava = true)
        assertTrue(lavaOffsets.filter { it.second == 0 }.all { maxOf(abs(it.first), abs(it.third)) >= 2 })
        val waterOffsets = FluidScoop.standOffsets(isLava = false)
        assertTrue(waterOffsets.any { it == Triple(1, 0, 0) })
    }

    @Test
    fun safeStandChecks3x2x3HazardBoxCeiling() {
        val stand = BlockPos(10, 64, 10)
        fun ok(
            burn: Set<BlockPos> = emptySet(),
            fluid: Set<BlockPos> = emptySet(),
            solidFloor: Boolean = true,
            isLava: Boolean = true,
        ) = FluidScoop.isSafeStand(
            pos = stand,
            isLava = isLava,
            sturdyFloor = { solidFloor && it == stand.below() },
            unsafeFloor = { it in burn },
            passable = { it !in burn },
            isBurnHazard = { it in burn },
            isFluid = { it in fluid },
        )

        assertTrue(ok())
        assertFalse(ok(solidFloor = false))
        assertFalse(ok(burn = setOf(stand.north())))
        assertFalse(ok(burn = setOf(stand.east().above())))
        assertFalse(ok(burn = setOf(stand.above(2))))
        assertFalse(ok(fluid = setOf(stand), isLava = true))
        assertTrue(ok(fluid = setOf(stand), isLava = false))
    }

    @Test
    fun rankSpotsPrefersElevatedRim() {
        val player = BlockPos(0, 65, 0)
        val low = ScoopSpot(BlockPos(2, 64, 0), BlockPos(4, 64, 0), Vec3.ZERO, true, dy = 0, horizSq = 4, cardinal = true, escapeNeighbors = 3)
        val highFew = ScoopSpot(BlockPos(1, 65, 0), BlockPos(2, 64, 0), Vec3.ZERO, true, dy = 1, horizSq = 1, cardinal = true, escapeNeighbors = 1)
        val highMany = ScoopSpot(BlockPos(1, 65, 1), BlockPos(2, 64, 1), Vec3.ZERO, true, dy = 1, horizSq = 1, cardinal = true, escapeNeighbors = 3)

        val ranked = FluidScoop.rankSpots(listOf(low, highFew, highMany), player, isLava = true)
        assertEquals(listOf(highMany, highFew, low), ranked)
    }

    @Test
    fun maxBatchFillRespectsStackedBuckets() {
        assertEquals(1, FluidScoop.maxBatchFill(listOf(1), freeSlots = 0, want = 4))
        assertEquals(2, FluidScoop.maxBatchFill(listOf(4), freeSlots = 2, want = 4))
        assertEquals(4, FluidScoop.maxBatchFill(listOf(4), freeSlots = 3, want = 4))
        assertEquals(2, FluidScoop.maxBatchFill(listOf(2, 1, 1), freeSlots = 0, want = 4))
        assertEquals(0, FluidScoop.maxBatchFill(emptyList(), freeSlots = 10, want = 2))
    }

    @Test
    fun findWellSiteLocatesContained2x2Pocket() {
        val origin = BlockPos(0, 64, 0)
        val site = FluidScoop.findWellSite(
            origin = origin,
            radius = 5,
            isSolid = { it.y <= 63 },
            isDiggableOrAir = { it.y == 63 },
            isAir = { it.y > 63 },
            isHazard = { false },
        )
        assertNotNull(site)
        assertEquals(4, site!!.cells.size)
        assertEquals(site.cells[0], site.pourA)
        assertEquals(site.cells[3], site.pourB)

        val blocked = FluidScoop.findWellSite(
            origin = origin,
            radius = 3,
            isSolid = { it.y <= 63 },
            isDiggableOrAir = { it.y == 63 },
            isAir = { it.y > 63 },
            isHazard = { true },
        )
        assertNull(blocked)
    }
}
