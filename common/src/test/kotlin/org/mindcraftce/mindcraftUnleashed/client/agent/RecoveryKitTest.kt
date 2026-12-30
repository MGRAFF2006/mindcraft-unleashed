package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryKit.State
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Blocked
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

class RecoveryKitTest {
    private val empty = State(emptyMap(), "air", "air", emptySet(), 0, emptyMap())
    private val armed = empty.copy(bag = mapOf("iron_axe" to 1), hand = "iron_axe")

    private fun equip(item: String, slot: String) = Call("equip", mapOf("item" to item, "slot" to slot))
    private fun withdraw(item: String, count: Int) =
        Call("container", mapOf("action" to "withdraw", "item" to item, "count" to count))

    @Test fun onlyPrepareForTheActualRisks() {
        assertNull(RecoveryKit.next(empty, combat = false, digging = false))
        val tools = empty.copy(bag = mapOf("stone_pickaxe" to 1, "iron_axe" to 1, "shield" to 1))
        assertEquals(equip("stone_pickaxe", "hand"), RecoveryKit.next(tools, combat = false, digging = true))
        val digging = tools.copy(hand = "stone_pickaxe")
        assertNull(RecoveryKit.next(digging, combat = false, digging = true))
        assertEquals(equip("iron_axe", "hand"), RecoveryKit.next(digging, combat = true, digging = true))
        val fighting = tools.copy(hand = "iron_axe")
        assertEquals(equip("shield", "offhand"), RecoveryKit.next(fighting, combat = true, digging = true))
        assertNull(RecoveryKit.next(armed.copy(offhand = "shield", bag = armed.bag + ("stone_pickaxe" to 1)),
            combat = true, digging = true))
    }

    @Test fun filteredOutHandItemsDoNotCountAsUsableGear() {
        val brokenWeapon = empty.copy(hand = "iron_sword", offhand = "shield")
        assertTrue(RecoveryKit.next(brokenWeapon, combat = true, digging = false) is Blocked)
        val brokenPick = empty.copy(hand = "iron_pickaxe", bag = mapOf("stone_pickaxe" to 1))
        assertEquals(equip("stone_pickaxe", "hand"), RecoveryKit.next(brokenPick, combat = false, digging = true))
    }

    @Test fun wornArmorMustActuallyProtectAndCannotBeDowngraded() {
        val chest = armed.copy(worn = setOf("iron_chestplate"), armor = 6,
            bag = armed.bag + mapOf("leather_chestplate" to 1, "iron_boots" to 1))
        assertEquals(equip("iron_boots", "feet"), RecoveryKit.next(chest, combat = true, digging = false))
        val worn = armed.copy(worn = chest.worn + "iron_boots", armor = 8)
        assertNull(RecoveryKit.next(worn, combat = true, digging = false))
        assertTrue(RecoveryKit.next(worn.copy(armor = 7), combat = true, digging = false) is Blocked)
    }

    @Test fun takeOneCheapSpareThenRecheckBeforeTravel() {
        val supplies = mapOf("diamond_pickaxe" to 1, "iron_pickaxe" to 2, "stone_pickaxe" to 3)
        val state = empty.copy(supplies = supplies)
        for (stock in listOf(supplies, supplies.entries.reversed().associate { it.toPair() })) {
            assertEquals(withdraw("stone_pickaxe", 1), RecoveryKit.next(state.copy(supplies = stock), false, true))
        }
        val carried = state.copy(bag = mapOf("stone_pickaxe" to 1))
        assertEquals(equip("stone_pickaxe", "hand"), RecoveryKit.next(carried, false, true))
        assertNull(RecoveryKit.next(carried.copy(hand = "stone_pickaxe"), false, true))
    }

    @Test fun requestLocalPreparationInsteadOfStartingAnInterruptibleCraft() {
        val stock = mapOf("oak_planks" to 8, "stick" to 4, "iron_ingot" to 6, "crafting_table" to 1)
        for (state in listOf(empty.copy(bag = stock), empty.copy(supplies = stock))) {
            val result = RecoveryKit.next(state, combat = true, digging = true) as Blocked
            for (missing in listOf("sword", "shield", "pickaxe")) assertTrue(missing in result.reason)
        }
    }

    @Test fun blockUnsafeSubstitutesAndKeepValuablesInStorage() {
        val state = empty.copy(bag = mapOf("wooden_sword" to 1, "golden_pickaxe" to 1, "stick" to 5,
            "diamond" to 9, "stone_pickaxe" to 0), hand = "wooden_sword", offhand = "iron_pickaxe",
            supplies = mapOf("netherite_pickaxe" to 1, "diamond_sword" to 1, "diamond_chestplate" to 1))
        val blocked = RecoveryKit.next(state, combat = true, digging = true) as Blocked
        for (word in listOf("sword", "shield", "pickaxe", "safe")) assertTrue(word in blocked.reason)
        assertTrue(RecoveryKit.next(armed.copy(offhand = "totem_of_undying", worn = setOf("elytra"),
            supplies = mapOf("shield" to 1, "iron_chestplate" to 1)), true, false) is Blocked)
    }
}
