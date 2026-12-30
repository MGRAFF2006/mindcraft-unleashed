package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.CombatTactics.Move

class CombatTacticsTest {
    @Test fun lostSightCancelsDrawWithoutReleasingAnArrow() {
        val actions = mutableListOf<String>()
        fun finish(seen: Boolean) = CombatTactics.finishDraw(seen, { actions += "cancel" }, { actions += "shoot" })
        finish(false)
        assertEquals(listOf("cancel"), actions)
        finish(true)
        assertEquals(listOf("cancel", "shoot"), actions)
    }

    @Test
    fun queuedAimAndUseRequireSightWhenTheClientExecutesThem() {
        val visible = mutableSetOf("zombie")
        var actions = 0
        fun queue(target: String?) = CombatTactics.trackedAction(target, visible::contains) { actions++ }
        val pending = queue("zombie")
        visible.clear()
        assertFalse(pending())
        assertEquals(0, actions)
        assertTrue(queue(null)(), "An untargeted throw still works")
        visible += "zombie"
        assertTrue(queue("zombie")())
        assertEquals(2, actions)
    }

    @Test
    fun stationaryMeleeStopsOnLostSightOrReachEvenDuringCooldown() {
        assertEquals(CombatTactics.Stationary.STOP, CombatTactics.stationaryStep(6.0, 2.95, true, 1f))
        assertEquals(CombatTactics.Stationary.STOP, CombatTactics.stationaryStep(8.0, 2.95, true, 0.1f))
        assertEquals(CombatTactics.Stationary.STOP, CombatTactics.stationaryStep(1.0, 2.95, false, 1f))
        assertEquals(CombatTactics.Stationary.WAIT, CombatTactics.stationaryStep(2.0, 2.95, true, 0.9f))
        assertEquals(CombatTactics.Stationary.STRIKE, CombatTactics.stationaryStep(2.95, 2.95, true, 1f))
    }

    @Test
    fun approachesWhenOutOfReachAndZigzagsVsRanged() {
        val zombie = CombatTactics.meleeStep(
            reachDist = 4.0, feetDist = 4.5, maxReach = 2.95, hasLos = true,
            attackScale = 1.0f, ranged = false, hasShield = true, msSinceHit = 1_000L, backClear = true,
        )
        assertEquals(Move.APPROACH, zombie.move)
        assertFalse(zombie.attack)
        assertFalse(zombie.raiseShield)

        val skeleton = CombatTactics.meleeStep(
            reachDist = 5.0, feetDist = 5.5, maxReach = 2.95, hasLos = true,
            attackScale = 1.0f, ranged = true, hasShield = true, msSinceHit = 1_000L, backClear = true,
        )
        assertEquals(Move.ZIGZAG, skeleton.move)
        assertFalse(skeleton.attack)
    }

    @Test
    fun sprintHitsWhenReadyAndDropsShield() {
        val hit = CombatTactics.meleeStep(
            reachDist = 2.5, feetDist = 2.6, maxReach = 2.95, hasLos = true,
            attackScale = 1.0f, ranged = false, hasShield = true, msSinceHit = 700L, backClear = true,
        )
        assertTrue(hit.attack)
        assertTrue(hit.sprintHit)
        assertEquals(Move.APPROACH, hit.move)
        assertFalse(hit.raiseShield)
    }

    @Test
    fun backpedalsAndRaisesShieldOnCooldown() {
        val cool = CombatTactics.meleeStep(
            reachDist = 1.9, feetDist = 2.0, maxReach = 2.95, hasLos = true,
            attackScale = 0.4f, ranged = false, hasShield = true, msSinceHit = 250L, backClear = true,
        )
        assertFalse(cool.attack)
        assertEquals(Move.BACKPEDAL, cool.move)
        assertTrue(cool.raiseShield)

        val almostReady = CombatTactics.meleeStep(
            reachDist = 1.9, feetDist = 2.0, maxReach = 2.95, hasLos = true,
            attackScale = 0.9f, ranged = false, hasShield = true, msSinceHit = 550L, backClear = true,
        )
        assertFalse(almostReady.raiseShield)

        val cliffBehind = CombatTactics.meleeStep(
            reachDist = 1.9, feetDist = 2.0, maxReach = 2.95, hasLos = true,
            attackScale = 0.4f, ranged = false, hasShield = false, msSinceHit = 250L, backClear = false,
        )
        assertEquals(Move.STRAFE, cliffBehind.move)
    }

    @Test
    fun pillarAllowedOnlyVsMeleeGroundMobsWithHeadroom() {
        val feet = BlockPos(0, 64, 0)
        val zombies = listOf(Threats.Seen("zombie", 2.5), Threats.Seen("zombie", 4.0))
        assertTrue(CombatTactics.canPillar(feet, carriedBlocks = 4, threats = zombies, passable = { true }, holds = { true }))
        assertFalse(CombatTactics.canPillar(feet, carriedBlocks = 1, threats = zombies, passable = { true }, holds = { true }))
        assertFalse(CombatTactics.canPillar(feet, carriedBlocks = 4, threats = zombies, passable = { it != feet.above(2) }, holds = { true }))
        assertFalse(CombatTactics.canPillar(feet, carriedBlocks = 4, threats = zombies + Threats.Seen("skeleton", 8.0), passable = { true }, holds = { true }))
        assertFalse(CombatTactics.canPillar(feet, carriedBlocks = 4, threats = listOf(Threats.Seen("spider", 3.0)), passable = { true }, holds = { true }))
        assertFalse(CombatTactics.canPillar(feet, carriedBlocks = 4, threats = listOf(Threats.Seen("creeper", 3.0)), passable = { true }, holds = { true }))
    }

    @Test
    fun pickClearAngleSteersAroundBlockedForwardPath() {
        val steered = CombatTactics.pickClearAngle(1.0, 0.0) { dx, dz -> dx < 0.85 || dz > 0.3 }
        assertNotNull(steered)
        assertTrue(steered!!.second > 0.5)
    }
}
