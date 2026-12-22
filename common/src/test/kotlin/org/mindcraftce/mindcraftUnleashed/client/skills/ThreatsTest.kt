package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Response
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Seen

class ThreatsTest {
    @Test
    fun armedBotFightsZombieAndSkeleton() {
        val seen = listOf(Seen("skeleton", 6.0), Seen("zombie", 4.0))
        assertEquals(Response.Fight(1), Threats.assess(seen, health = 20f, armed = true))
    }

    @Test
    fun crowdForcesFlee() {
        val seen = listOf(Seen("zombie", 3.0), Seen("zombie", 5.0), Seen("skeleton", 7.0), Seen("spider", 8.0))
        val response = Threats.assess(seen, health = 20f, armed = true)
        assertTrue(response is Response.Flee && "4 hostiles" in response.reason, response.toString())
        val unarmed = Threats.assess(listOf(Seen("zombie", 3.0), Seen("skeleton", 6.0)), health = 20f, armed = false)
        assertTrue(unarmed is Response.Flee, unarmed.toString())
    }

    @Test
    fun unarmedUnarmoredFleesEvenSingleZombie() {
        val one = Threats.assess(listOf(Seen("zombie", 3.5)), health = 20f, armed = false, weaponScore = 0, armor = 0)
        assertTrue(one is Response.Flee && "unarmed" in one.reason, one.toString())

        val two = Threats.assess(listOf(Seen("zombie", 3.5), Seen("zombie", 5.0)), health = 20f, armed = false, weaponScore = 0, armor = 0)
        assertTrue(two is Response.Flee, two.toString())

        val armored = Threats.assess(listOf(Seen("zombie", 3.5)), health = 20f, armed = false, weaponScore = 0, armor = 15)
        assertEquals(Response.Fight(0), armored)
    }

    @Test
    fun healthyHelperCanCounterOneAdultZombieBeforeTakingDamage() {
        val approaching = listOf(Seen("zombie", 6.0))
        assertTrue(Threats.assess(approaching, health = 20f, armed = false) is Response.Flee)
        assertTrue(Threats.canCounterUnarmed(approaching, health = 20f, food = 20, hard = false))
        assertFalse(Threats.canCounterUnarmed(approaching, health = 14f, food = 20, hard = false))
        assertFalse(Threats.canCounterUnarmed(approaching, health = 20f, food = 12, hard = false))
        assertFalse(Threats.canCounterUnarmed(approaching, health = 20f, food = 20, hard = true))
    }

    @Test
    fun unarmedCounterNeverExpandsToOtherTargetsOrIgnoresBackup() {
        fun canCounter(vararg seen: Seen) = Threats.canCounterUnarmed(seen.toList(), health = 20f, food = 20, hard = false)
        val zombie = Seen("zombie", 2.5)
        assertFalse(canCounter(zombie.copy(baby = true)))
        assertFalse(canCounter(zombie.copy(distance = 10.0)))
        for (type in listOf("creeper", "skeleton", "enderman", "spider", "player", "husk", "unknown")) {
            assertFalse(canCounter(Seen(type, 2.5)), type)
            assertFalse(canCounter(zombie, Seen(type, 14.0)), type)
        }
        assertFalse(canCounter(zombie, zombie.copy(distance = 5.0)))
    }

    @Test
    fun babyZombieWeighsMoreAndGetsPriority() {
        assertTrue(Threats.weight(Seen("zombie", 3.0, baby = true)) > Threats.weight(Seen("zombie", 3.0, baby = false)))
        val pickaxe = Threats.assess(listOf(Seen("zombie", 3.0, baby = true)), health = 20f, armed = false, weaponScore = Threats.weaponScore("stone_pickaxe"))
        assertTrue(pickaxe is Response.Flee, pickaxe.toString())

        val seen = listOf(Seen("zombie", 3.0), Seen("zombie", 3.5, baby = true))
        assertEquals(Response.Fight(1), Threats.assess(seen, health = 20f, armed = true))
    }

    @Test
    fun armorAndShieldExpandCapacity() {
        val pack = listOf(Seen("zombie", 3.0), Seen("zombie", 4.0), Seen("skeleton", 6.0), Seen("spider", 7.0))
        assertTrue(Threats.assess(pack, health = 20f, armed = true, weaponScore = 304, armor = 0, hasShield = false) is Response.Flee)
        assertTrue(Threats.assess(pack, health = 20f, armed = true, weaponScore = 304, armor = 15, hasShield = true) is Response.Fight)
    }

    @Test
    fun closeOrFusingCreeperFlees() {
        assertTrue(Threats.assess(listOf(Seen("creeper", 3.5)), 20f, true) is Response.Flee)
        assertTrue(Threats.assess(listOf(Seen("creeper", 6.0, fusing = true)), 20f, true) is Response.Flee)
        assertEquals(Response.Fight(0), Threats.assess(listOf(Seen("creeper", 6.0)), 20f, true))
    }

    @Test
    fun lowHealthFleesSingleMob() {
        assertTrue(Threats.assess(listOf(Seen("zombie", 3.0)), health = 5f, armed = true) is Response.Flee)
        assertEquals(Response.Fight(0), Threats.assess(listOf(Seen("zombie", 3.0)), health = 12f, armed = true))
    }

    @Test
    fun neutralAndOutOfRangeHandling() {
        assertEquals(Response.Ignore, Threats.assess(listOf(Seen("enderman", 3.0)), 20f, true))
        assertEquals(Response.Ignore, Threats.assess(listOf(Seen("zombie", 12.0)), 20f, true))
        assertEquals(Response.Ignore, Threats.assess(listOf(Seen("skeleton", 14.0, aggressive = false)), 20f, true))
        assertTrue(Threats.assess(listOf(Seen("skeleton", 14.0, aggressive = true)), 20f, true) is Response.Fight)
        assertTrue(Threats.assess(listOf(Seen("enderman", 3.0, aggressive = true)), 20f, true) !is Response.Ignore)
        assertTrue(Threats.assess(listOf(Seen("warden", 9.0)), 20f, true) is Response.Flee)
    }

    @Test
    fun weaponRankingIncludesToolFallbacks() {
        val ranked = listOf("diamond_axe", "stone_sword", "iron_pickaxe", "trident", "netherite_axe", "wooden_sword", "iron_shovel", "dirt")
            .sortedByDescending { Threats.weaponScore(it) }
        assertEquals(
            listOf("stone_sword", "wooden_sword", "netherite_axe", "diamond_axe", "trident", "iron_pickaxe", "iron_shovel", "dirt"),
            ranked,
        )
        assertTrue(Threats.weaponScore("iron_pickaxe") in 1..99)
        assertEquals(0, Threats.weaponScore("dirt"))
    }

    @Test
    fun fleeVectorPointsAwayFromMultiMobPack() {
        val vec = Threats.fleeVector(listOf(3.0 to 0.0, 0.0 to 3.0))
        assertNotNull(vec)
        assertTrue(vec!!.first < -0.5 && vec.second < -0.5, vec.toString())
        assertTrue(Threats.safeSpotAligned(-10.0, -10.0, vec.first, vec.second))
        assertFalse(Threats.safeSpotAligned(10.0, 10.0, vec.first, vec.second))
    }
}
