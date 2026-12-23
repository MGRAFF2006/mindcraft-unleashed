package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ObsidianCastGeometryTest {

    @Test
    fun avoidSteppingOnOrThroughDiscardedStacksWhenAnotherDryStandWorks() {
        val feet = BlockPos(277, -54, -612)
        val near = feet.west(2)
        val across = feet.west(5)
        val clear = near.north(3)
        val pile = AABB(274.3, -54.0, -610.9, 274.55, -53.75, -610.65)
        fun choose(stands: List<BlockPos>, piles: List<AABB>, wet: BlockPos? = null) =
            ObsidianCasting.chooseMiningStand(feet, stands, piles) { it == wet }

        assertEquals(near, choose(listOf(near, clear), emptyList()))
        assertEquals(clear, choose(listOf(near, clear), listOf(pile)))
        assertEquals(near, choose(listOf(near, clear), listOf(pile), wet = clear))
        assertEquals(near, choose(listOf(near), listOf(pile)))
        val detour = feet.north(5).west(1)
        assertEquals(detour, choose(listOf(across, detour), listOf(pile)))
    }

    @Test
    fun repeatedApproachesWithoutObsidianEndTheScan() {
        val scan = ObsidianScan()
        val decisions = listOf(0L, 20_000L, 42_000L, 64_000L).map { elapsed ->
            scan.next(0, elapsed, alreadyThere = false, failedRoute = false)
        }
        assertEquals(listOf(ObsidianScan.Decision.TRY, ObsidianScan.Decision.TRY,
            ObsidianScan.Decision.TRY, ObsidianScan.Decision.EXHAUSTED), decisions)
    }

    @Test
    fun skipFailedRoutesButKeepMiningFromCurrentFootingAndRenewOnPickup() {
        val scan = ObsidianScan()
        assertEquals(ObsidianScan.Decision.SKIP, scan.next(0, 0, alreadyThere = false, failedRoute = true))
        assertEquals(ObsidianScan.Decision.SKIP,
            scan.next(0, 25_000, alreadyThere = true, failedRoute = false, hazard = true))
        assertEquals(ObsidianScan.Decision.TRY, scan.next(0, 50_000, alreadyThere = true, failedRoute = true))
        assertEquals(ObsidianScan.Decision.TRY, scan.next(1, 65_000, alreadyThere = false, failedRoute = false))
        assertEquals(ObsidianScan.Decision.EXHAUSTED, scan.next(1, 130_000, alreadyThere = true, failedRoute = false))
    }

    private val cast = BlockPos(100, 64, -20)

    @Test
    fun testTroughGeometryHas6UniqueWallsEnclosing() {
        for (facing in Direction.Plane.HORIZONTAL) {
            val water = ObsidianCastGeometry.waterCell(cast, facing)
            val walls = ObsidianCastGeometry.wallPositions(cast, facing)
            val floor = ObsidianCastGeometry.floorPositions(cast, facing)
            val stand = ObsidianCastGeometry.standPosition(cast, facing)

            assertEquals(6, walls.size)
            assertEquals(6, walls.toSet().size)
            assertEquals(8, floor.size)
            assertEquals(8, floor.toSet().size)
            assertFalse(cast in walls)
            assertFalse(water in walls)
            assertTrue(stand.below() in walls)
            assertEquals(1, cast.distManhattan(water))
            assertTrue(walls.all { it.y == cast.y })
            assertTrue(floor.all { it.y == cast.y - 1 })
        }
    }

    @Test
    fun allWaterLava() {
        for (facing in Direction.Plane.HORIZONTAL) {
            val stand = ObsidianCastGeometry.standPosition(cast, facing)
            val eye = Vec3(stand.x + 0.5, stand.y + 1.62, stand.z + 0.5)

            for ((_, aim) in ObsidianCastGeometry.waterAims(cast, facing)) {
                assertTrue(eye.distanceTo(aim) <= 4.3, "water aim out of reach for $facing")
            }
            for (aim in ObsidianCastGeometry.lavaAims(cast, facing)) {
                assertTrue(eye.distanceTo(aim) <= 4.3, "lava aim out of reach for $facing")
            }
            for (aim in ObsidianCastGeometry.scoopAims(cast, facing)) {
                assertTrue(eye.distanceTo(aim) <= 4.3, "scoop aim out of reach for $facing")
            }
        }
    }

    @Test
    fun testSunkenMoldAcceptsSolidGround() {
        val groundY = cast.y
        assertTrue(ObsidianCastGeometry.isSunkenValid(
            cast, Direction.EAST,
            isSolid = { it.y <= groundY },
            isDiggableOrAir = { true },
            isAir = { it.y in (groundY + 1)..(groundY + 2) },
        ))
        val stand = ObsidianCastGeometry.standPosition(cast, Direction.EAST)
        assertFalse(ObsidianCastGeometry.isSunkenValid(
            cast, Direction.EAST,
            isSolid = { it.y <= groundY },
            isDiggableOrAir = { true },
            isAir = { it.y > groundY },
            isBurnHazard = { it == stand.north() },
        ))
    }

    @Test
    fun aboveGroundMoldAcceptsFlatGround() {
        val groundY = cast.y - 1
        assertTrue(ObsidianCastGeometry.isAboveGroundValid(
            cast, Direction.NORTH,
            isSolid = { it.y <= groundY },
            isAir = { it.y > groundY },
        ))
        val walls = ObsidianCastGeometry.wallPositions(cast, Direction.NORTH).toSet()
        assertTrue(ObsidianCastGeometry.isAboveGroundValid(
            cast, Direction.NORTH,
            isSolid = { it.y <= groundY || it in walls },
            isAir = { it.y > groundY && it !in walls },
        ))
        assertFalse(ObsidianCastGeometry.isAboveGroundValid(
            cast, Direction.NORTH,
            isSolid = { it.y <= groundY && it != cast.below() },
            isAir = { it.y > groundY || it == cast.below() },
        ))
    }

    @Test
    fun poolFloodPlannerFindsFlushRim() {
        val pool = (0..3).flatMap { x -> (0..3).map { z -> BlockPos(x, 10, z) } }.toSet()
        val rimPour = PoolFloodPlanner.findRimPour(
            poolCells = pool,
            isSource = { true },
            isSolidNonWaterlog = { it.y <= 10 && it !in pool },
            isWaterPassable = { it.y > 10 },
            isAir = { it.y > 10 },
            isLava = { it in pool },
            standOk = { it.y == 11 && it.below() !in pool },
            canPourAndScoop = { _, _, _, _ -> true },
            playerPos = BlockPos(-3, 11, 1),
            needed = 10,
        )
        assertNotNull(rimPour)
        assertEquals(10, rimPour!!.rim.y)
        assertEquals(11, rimPour.waterCell.y)
        assertTrue(rimPour.estimatedSources >= 10)

        val sparseSources = setOf(BlockPos(0, 10, 0), BlockPos(1, 10, 0))
        val rejected = PoolFloodPlanner.findRimPour(
            poolCells = pool,
            isSource = { it in sparseSources },
            isSolidNonWaterlog = { it.y <= 10 && it !in pool },
            isWaterPassable = { it.y > 10 },
            isAir = { it.y > 10 },
            isLava = { it in pool },
            standOk = { it.y == 11 && it.below() !in pool },
            canPourAndScoop = { _, _, _, _ -> true },
            playerPos = BlockPos(-3, 11, 1),
            needed = 4,
        )
        assertNull(rejected)
    }

    @Test
    fun poolFloodPlannerFindsSunkenBank() {
        val pool = (0..2).flatMap { x -> (0..2).map { z -> BlockPos(x, 10, z) } }.toSet()
        val rimPour = PoolFloodPlanner.findRimPour(
            poolCells = pool,
            isSource = { true },
            isSolidNonWaterlog = { it.y <= 11 && it !in pool && it.below() !in pool },
            isWaterPassable = { it.y >= 11 && (it.y >= 12 || it.below() in pool) },
            isAir = { it.y >= 12 || (it.y == 11 && it.below() in pool) },
            isLava = { it in pool },
            standOk = { it.y == 12 && it.below() !in pool && it.below(2) !in pool },
            canPourAndScoop = { _, _, _, _ -> true },
            playerPos = BlockPos(-3, 12, 1),
            needed = 4,
        )
        assertNotNull(rimPour)
        assertEquals(11, rimPour!!.rim.y)

        val entry = BlockPos(0, 10, 0)
        val order = PoolFloodPlanner.trenchOrder(entry, pool) { it.x == 2 }
        assertEquals(entry, order.first())
        assertEquals(pool.size, order.size)
    }
}
