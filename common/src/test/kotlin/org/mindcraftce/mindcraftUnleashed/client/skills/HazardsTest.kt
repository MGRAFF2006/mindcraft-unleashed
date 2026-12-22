package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HazardsTest {
    private val ground: (BlockPos) -> Boolean = { it.y < 64 }
    private val noLava: (BlockPos) -> Boolean = { false }

    @Test
    fun detourRequiresContinuousFootingAndActualClearance() {
        val origin = BlockPos(0, 64, 0)
        val guard = HazardAbortGuard()
        guard.recordYAbort(64 + 20, 64, origin, "obstruction", 100)
        fun candidate(hole: Int = -1, lava: Int = -1) = Hazards.detour(
            origin, passable = { it.x >= 0 && it.z == 0 && it.y >= 64 },
            holds = { it.y == 63 && it.x != hole }, isHazard = { it.x == lava && it.z == 0 },
            clear = { guard.recentYAbort(84, it, 101) == null })
        assertEquals(BlockPos(12, 64, 0), candidate(lava = -5))
        assertNull(candidate(hole = 7, lava = -5))
        assertNull(candidate(lava = 6))
    }

    @Test
    fun cellAheadFollowsWalkingDirection() {
        assertEquals(BlockPos(1, 64, 0), Hazards.cellAhead(0.5, 64, 0.5, 1.0, 0.0))
        assertEquals(BlockPos(0, 64, -1), Hazards.cellAhead(0.5, 64, 0.5, 0.0, -0.2))
        assertEquals(BlockPos(1, 64, 1), Hazards.cellAhead(0.5, 64, 0.5, 1.0, 1.0))
        assertNull(Hazards.cellAhead(0.5, 64, 0.5, 0.0, 0.0))
    }

    @Test
    fun dropsAreCounted() {
        assertEquals(0, Hazards.dropBelow(BlockPos(0, 64, 0), ground))
        val pit: (BlockPos) -> Boolean = { it.y < 60 }
        assertEquals(4, Hazards.dropBelow(BlockPos(0, 64, 0), pit))
        assertEquals(8, Hazards.dropBelow(BlockPos(0, 64, 0), { false }))
    }

    @Test
    fun testLavaIn() {
        val next = BlockPos(1, 64, 0)
        assertFalse(Hazards.unsafeStep(next, noLava, ground))
        assertTrue(Hazards.unsafeStep(next, { it == next.below() }, ground))
        assertTrue(Hazards.unsafeStep(next, { it == next }, ground))
        assertTrue(Hazards.unsafeStep(next, noLava) { it.y < 60 })
        assertFalse(Hazards.unsafeStep(next, noLava) { it.y < 62 })
    }

    @Test
    fun waterDousePicksFloorUnderFeet() {
        val feet = BlockPos(10, 20, 10)
        val onGround = Hazards.waterDouseAim(feet, solid = { it.y < 20 })
        assertNotNull(onGround)
        assertEquals(feet, onGround!!.waterCell)
        assertEquals(19.95, onGround.aim.y, 0.01)

        val inPool = Hazards.waterDouseAim(feet, solid = { it.y <= 18 })
        assertNotNull(inPool)
        assertEquals(BlockPos(10, 19, 10), inPool!!.waterCell)
        assertEquals(18.95, inPool.aim.y, 0.01)

        val byWall = Hazards.waterDouseAim(feet, solid = { it == feet.east() })
        assertNotNull(byWall)
        assertEquals(feet, byWall!!.waterCell)
        assertTrue(byWall.aim.x > feet.x + 1.0)

        assertNull(Hazards.waterDouseAim(feet, solid = { false }))
    }

    @Test
    fun retreatMovesAway() {
        val origin = BlockPos(0, 10, 0)
        val lava: (BlockPos) -> Boolean = { it.y == 10 && it.x >= 1 }
        val holds: (BlockPos) -> Boolean = { it.y == 9 && it.x <= 0 }
        val passable: (BlockPos) -> Boolean = { it.y >= 10 && !lava(it) }

        val plan = Hazards.findSafeRetreat(origin, passable = passable, holds = holds, isHazard = lava)
        assertNotNull(plan)
        assertTrue(plan!!.target.x < 0, "expected retreat away from east lava, got ${plan.target}")
        assertFalse(lava(plan.target))
        assertTrue(holds(plan.target.below()))
    }

    @Test
    fun retreatRejectsPathsAcrossLava() {
        val origin = BlockPos(0, 10, 0)
        val lava: (BlockPos) -> Boolean = { it.x == 1 && it.y == 10 }
        val holds: (BlockPos) -> Boolean = { it == origin.below() }
        val passable: (BlockPos) -> Boolean = { it.y >= 10 && !lava(it) }

        assertNull(Hazards.findSafeRetreat(origin, passable = passable, holds = holds, isHazard = lava))
    }

    @Test
    fun retreatClimbs() {
        val origin = BlockPos(0, 10, 0)
        val lava: (BlockPos) -> Boolean = { it.y == 10 && it.x >= 0 }
        val solid: (BlockPos) -> Boolean = { it.y < 10 || (it.y == 10 && it.x <= -1) }
        val passable: (BlockPos) -> Boolean = { !solid(it) && !lava(it) }

        val plan = Hazards.findSafeRetreat(origin, passable = passable, holds = solid, isHazard = lava)
        assertNotNull(plan)
        assertEquals(BlockPos(-1, 11, 0), plan!!.immediateStep)
        assertTrue(plan.target.x <= -2 && plan.target.y == 11, "expected clear rim cell back from lava edge, got ${plan.target}")
    }

    @Test
    fun testRetreatUsesNarrowDryLedge() {
        val origin = BlockPos(0, 10, 0)
        val ledge = BlockPos(-1, 10, 0)
        val lava: (BlockPos) -> Boolean = { it.y == 10 && it != ledge }
        val solid: (BlockPos) -> Boolean = { it.y < 10 || it == ledge }
        val passable: (BlockPos) -> Boolean = { !solid(it) && !lava(it) }

        val plan = Hazards.findSafeRetreat(origin, passable = passable, holds = solid, isHazard = lava)
        assertNotNull(plan)
        assertEquals(BlockPos(-1, 11, 0), plan!!.target)
        assertEquals(BlockPos(-1, 11, 0), plan.immediateStep)
    }

    @Test
    fun burningRetreatPrefersReachableWater() {
        val origin = BlockPos(0, 10, 0)
        val waterCell = BlockPos(-2, 10, 0)
        val lava: (BlockPos) -> Boolean = { it == BlockPos(1, 10, 0) }
        val water: (BlockPos) -> Boolean = { it == waterCell }
        val holds: (BlockPos) -> Boolean = { it.y == 9 }
        val passable: (BlockPos) -> Boolean = { it.y >= 10 && !lava(it) }

        val plan = Hazards.findSafeRetreat(
            origin,
            preferWater = true,
            passable = passable,
            holds = holds,
            isHazard = lava,
            isWater = water,
        )
        assertNotNull(plan)
        assertTrue(plan!!.extinguishInWater)
        assertEquals(waterCell, plan.target)
    }
}
