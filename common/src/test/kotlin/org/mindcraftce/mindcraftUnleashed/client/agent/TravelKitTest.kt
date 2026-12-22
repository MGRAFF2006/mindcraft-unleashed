package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.TravelKit.Stack
import org.mindcraftce.mindcraftUnleashed.client.agent.TravelKit.Swap

class TravelKitTest {
    @Test fun packsOneOfEachAndSettlesAfterOnePass() {
        val inventory = (0..8).map { Stack(it, "gravel") } + listOf(
            Stack(9, "stone_axe"), Stack(10, "diamond_sword"), Stack(11, "iron_pickaxe"),
            Stack(12, "dirt", 3), Stack(13, "cobbled_deepslate", 55), Stack(14, "torch"),
            Stack(15, "water_bucket"), Stack(16, "bread", 3, 5), Stack(17, "salmon", 1, 2)
        )
        val swaps = TravelKit.plan(inventory, selected = 7)
        assertEquals(setOf(10, 11, 13, 14, 15, 16), swaps.map { it.source }.toSet())
        assertEquals(6, swaps.map { it.hotbar }.distinct().size)
        assertTrue(swaps.all { it.hotbar in 0..8 && it.hotbar != 7 })
        val moved = inventory.map { stack ->
            val swap = swaps.firstOrNull { it.source == stack.slot || it.hotbar == stack.slot }
            if (swap == null) stack else stack.copy(slot = if (swap.hotbar == stack.slot) swap.source else swap.hotbar)
        }
        assertTrue(TravelKit.plan(moved, selected = 7).isEmpty())
    }

    @Test fun keepsSelectedAndDefensiveGearAndPrefersEmptySlots() {
        val inventory = listOf(Stack(0, "gravel"), Stack(7, "shield"), Stack(8, "torch"),
            Stack(10, "bread", 3, 5), Stack(14, "torch"), Stack(40, "diamond_sword"))
        assertEquals(listOf(Swap(10, 5)), TravelKit.plan(inventory, selected = 6))
        val reserved = (0..7).map { Stack(it, "totem_of_undying") }
        assertTrue(TravelKit.plan(reserved + Stack(9, "torch"), selected = 8).isEmpty())
    }

    @Test fun skipsDangerousAndEmergencySupplies() {
        val food = listOf("rotten_flesh", "chicken", "golden_apple", "pufferfish", "poisonous_potato")
            .mapIndexed { i, name -> Stack(i + 9, name, nutrition = 3) }
        assertTrue(TravelKit.plan(food + Stack(21, "sand") + Stack(23, "lava_bucket"), 0).isEmpty())
    }
}
