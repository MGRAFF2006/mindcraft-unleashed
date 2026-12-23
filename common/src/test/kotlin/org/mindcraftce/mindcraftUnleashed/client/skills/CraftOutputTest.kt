package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.runBlocking
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CraftOutputTest {
    @Test
    fun suggestWoodenToolsOnlyForUnknownVanillaNamesWithMatchingPlanks() {
        val known = setOf("mangrove_planks", "dark_oak_planks", "wooden_axe", "wooden_pickaxe", "dark_oak_axe")
        fun hint(item: String) = woodenToolHint(Identifier.parse(item)) { it.path in known }
        assertTrue("craft(item=\"wooden_axe\")" in requireNotNull(hint("mangrove_axe")))
        assertTrue("wooden_pickaxe" in requireNotNull(hint("minecraft:dark_oak_pickaxe")))
        assertNull(hint("dark_oak_axe"))
        assertNull(hint("othermod:mangrove_axe"))
        assertNull(hint("mangrove_hoe"))
        assertNull(hint("copper_axe"))
        assertNull(hint("mangrove_door"))
    }

    @Test
    fun leaveTheTableForReuseIfThePackFillsDuringCraftOrOnTheWayBack() = runBlocking {
        var room = false
        recoverTable({ room }, { error("Full pack should skip the trip") }, { error("Cannot pick it up") })
        room = true
        recoverTable({ room }, { room = false }, { error("Last slot filled en route") })
        var dug = false
        recoverTable({ true }, {}, { dug = true })
        assertTrue(dug)
    }

    @Test
    fun fullBagBlocksTableAndFurnaceWithoutGatheringMoreStone() = runBlocking {
        val table = collectCraftOutput("crafting_table", 1, 0, CraftSpace(held = 0, room = 0)) {
            error("A full bag cannot take the table")
        }
        assertFalse(table.success)
        assertEquals(0, table.amountCrafted)
        val blocker = table.stationBlocker("crafting_table", full = true)!!
            .stationBlocker("furnace", full = true)!!
        assertTrue(blocker.message.contains("crafting_table"))
        assertTrue(blocker.message.contains("Inventory full"))
        assertTrue(blocker.message.contains("drop(junk=true"))
        assertFalse(blocker.message.contains("cobblestone"))
    }

    @Test
    fun previewWithoutAnInventoryGainDoesNotTriggerStationPlacementOrMining() = runBlocking {
        val furnace = collectCraftOutput("furnace", 1, 0, CraftSpace(held = 0, room = 64)) { 0 }
        assertFalse(furnace.success)
        assertEquals(0, furnace.amountCrafted)
        val blocker = furnace.stationBlocker("furnace", full = false)!!
        assertTrue(blocker.message.contains("collect furnace"))
        assertFalse(blocker.message.contains("Inventory full"))
    }

    @Test
    fun countOnlyNewItemsEvenWhenQuickMoveCollectsMultipleBatches() = runBlocking {
        val planks = collectCraftOutput("mangrove_planks", 4, 0, CraftSpace(held = 56, room = 8)) { 64 }
        assertTrue(planks.success)
        assertEquals(8, planks.amountCrafted)
    }

    @Test
    fun partialStackMustFitTheWholeBatchAndPriorProgressIsRetained() = runBlocking {
        val planks = collectCraftOutput("mangrove_planks", 4, 4, CraftSpace(held = 62, room = 2)) {
            error("Do not risk dropping the rest of the output")
        }
        assertFalse(planks.success)
        assertEquals(4, planks.amountCrafted)
        assertTrue(planks.message.contains("4 mangrove_planks"))
    }

    @Test
    fun stationCanGatherMissingMaterialsOnlyWhenThereIsSpace() {
        val missing = CraftResult(false, 0, "Need 8 cobblestone")
        assertNull(missing.stationBlocker("furnace", full = false))
        assertTrue(missing.stationBlocker("furnace", full = true)!!.message.contains("Inventory full"))
    }

    @Test
    fun outsidePrivateSurvivalKeepCountingThePreview() = runBlocking {
        var moved = false
        val result = collectCraftOutput("stick", 4, 0, space = null) {
            moved = true
            0
        }
        assertTrue(moved)
        assertTrue(result.success)
        assertEquals(4, result.amountCrafted)
    }
}
