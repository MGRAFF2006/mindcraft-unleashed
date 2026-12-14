package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.world.entity.EquipmentSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EquipGearModeTest {

    @Test
    fun tierRankOrdering() {
        val order = listOf(
            "leather_helmet", "golden_helmet", "copper_helmet", "chainmail_helmet",
            "iron_helmet", "diamond_helmet", "netherite_helmet"
        ).map { EquipGearMode.tierRank(it) }
        assertEquals(order.sorted(), order)
        assertTrue(order.toSet().size == order.size)
    }

    @Test
    fun turtleHelmetMatchesChainmail() {
        assertEquals(EquipGearMode.tierRank("chainmail_helmet"), EquipGearMode.tierRank("turtle_helmet"))
        assertTrue(EquipGearMode.tierRank("turtle_helmet") > EquipGearMode.tierRank("copper_helmet"))
    }

    @Test
    fun unknownMaterialsRankZero() {
        assertEquals(0, EquipGearMode.tierRank("modded_helmet"))
        assertEquals(0, EquipGearMode.tierRank("elytra"))
        assertTrue(EquipGearMode.tierRank("leather_boots") > EquipGearMode.tierRank("modded_boots"))
    }

    @Test
    fun armorSlotsHaveDistinctSuffixes() {
        val suffixes = EquipGearMode.ARMOR_SUFFIX.values
        assertEquals(4, suffixes.size)
        assertEquals(4, suffixes.toSet().size)
        assertEquals("chestplate", EquipGearMode.ARMOR_SUFFIX[EquipmentSlot.CHEST])
    }

    @Test
    fun keepsSoleGoldenPieceInNether() {
        assertTrue(EquipGearMode.shouldKeepWorn("golden_boots", inNether = true, wornGoldCount = 1))
        assertFalse(EquipGearMode.shouldKeepWorn("golden_boots", inNether = true, wornGoldCount = 2))
        assertFalse(EquipGearMode.shouldKeepWorn("golden_boots", inNether = false, wornGoldCount = 1))
        assertFalse(EquipGearMode.shouldKeepWorn("iron_boots", inNether = true, wornGoldCount = 1))
        assertTrue(EquipGearMode.shouldKeepWorn("elytra", inNether = false, wornGoldCount = 0))
    }

    @Test
    fun offhandPrefersShieldWhenHealthyAndTotemWhenLow() {
        assertEquals("shield", EquipGearMode.preferredOffhand(null, hasShield = true, hasTotem = true, health = 20f))
        assertEquals("totem_of_undying", EquipGearMode.preferredOffhand("shield", hasShield = true, hasTotem = true, health = 8f))
        assertEquals("totem_of_undying", EquipGearMode.preferredOffhand(null, hasShield = false, hasTotem = true, health = 20f))
        assertNull(EquipGearMode.preferredOffhand("shield", hasShield = true, hasTotem = false, health = 8f))
    }
}
