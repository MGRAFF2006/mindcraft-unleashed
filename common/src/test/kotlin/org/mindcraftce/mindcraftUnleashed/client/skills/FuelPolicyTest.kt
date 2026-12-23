package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FuelPolicyTest {

    @Test
    fun finishChickenWithSpareRootsInsteadOfLeavingForSticks() {
        val bag = mapOf("mangrove_roots" to 4, "stick" to 2, "wooden_axe" to 1)
        assertEquals(FuelPolicy.Choice("mangrove_roots", 2),
            FuelPolicy.openFurnaceFuel(bag, 3, emptyMap(), 300))
        assertEquals(FuelPolicy.Choice("stick", 2),
            FuelPolicy.openFurnaceFuel(bag, 1, emptyMap(), 300))
        assertEquals(FuelPolicy.Choice("stick", 2),
            FuelPolicy.openFurnaceFuel(bag, 3, mapOf("mangrove_roots" to 3), 300))
    }

    @Test
    fun respectFuelAvailabilityAndReservationsAtTheOpenFurnace() {
        val bag = mapOf("mangrove_roots" to 4, "muddy_mangrove_roots" to 9, "wooden_axe" to 1)
        assertNull(FuelPolicy.openFurnaceFuel(bag, 2, emptyMap(), 0))
        assertNull(FuelPolicy.openFurnaceFuel(bag, 2, bag, 300))
        assertEquals(FuelPolicy.Choice("mangrove_roots", 2),
            FuelPolicy.openFurnaceFuel(bag, 2, emptyMap(), 300))
        assertEquals(FuelPolicy.Choice("mangrove_roots", 1),
            FuelPolicy.openFurnaceFuel(bag, 2, emptyMap(), 400))
    }

    @Test
    fun smeltBatchUsesOnlyRemainingAccessibleInput() {
        val mutton = Identifier.parse("mutton")
        val stale = listOf(Triple(40, mutton, 3), Triple(2, Identifier.parse("example:mutton"), 2))
        assertEquals(0, FuelPolicy.inputBatch(stale, mutton, 2))
        val current = stale + listOf(Triple(0, mutton, 1), Triple(35, mutton, 2))
        assertEquals(3, FuelPolicy.inputBatch(current, mutton, 5))
        assertEquals(2, FuelPolicy.inputBatch(current, mutton, 2))
        assertEquals(0, FuelPolicy.inputBatch(current, mutton, -1))
    }

    @Test
    fun offhandAndModdedCoalDoNotHideUsablePlanks() {
        val available = FuelPolicy.available(listOf(
            Triple(40, Identifier.parse("coal"), 1), Triple(2, Identifier.parse("example:coal"), 4),
            Triple(0, Identifier.parse("oak_planks"), 1), Triple(35, Identifier.parse("oak_planks"), 1)
        ))
        assertEquals(mapOf("oak_planks" to 2), available)
        assertEquals("oak_planks", FuelPolicy.choose(available, 3)!!.item)
        assertEquals("oak_planks", FuelPolicy.choose(available, 3, convertLogs = false)!!.item)
    }

    @Test
    fun testPrefersCoalOverPlanks() {
        val c = FuelPolicy.choose(mapOf("coal" to 5, "oak_planks" to 20, "oak_log" to 10), 8)!!
        assertEquals("coal", c.item)
        assertEquals(1, c.count)
        assertEquals(0, c.craftPlanksFromLogs)
    }

    @Test
    fun fallsThroughTiersUntilOneCoversJob() {
        val c = FuelPolicy.choose(mapOf("coal" to 1, "coal_block" to 1), 20)!!
        assertEquals("coal_block", c.item)
        assertEquals(1, c.count)
    }

    @Test
    fun convertsLogsToPlanksInstead() {
        val c = FuelPolicy.choose(mapOf("oak_log" to 3), 8)!!
        assertEquals("oak_planks", c.item)
        assertEquals(2, c.craftPlanksFromLogs)
        assertEquals(6, c.count)
    }

    @Test
    fun prefersExistingPlanksOverConvertingLogs() {
        val c = FuelPolicy.choose(mapOf("oak_planks" to 8, "oak_log" to 5), 9)!!
        assertEquals("oak_planks", c.item)
        assertEquals(0, c.craftPlanksFromLogs)
    }

    @Test
    fun testSkipsReservedFuelCounts() {
        val c = FuelPolicy.choose(
            mapOf("coal" to 2, "oak_planks" to 10), 8,
            reserved = mapOf("coal" to 2)
        )!!
        assertEquals("oak_planks", c.item)
    }

    @Test
    fun excludesLavaBucket() {
        assertNull(FuelPolicy.choose(mapOf("lava_bucket" to 1, "crimson_planks" to 64), 1))
        assertEquals(0.0, FuelPolicy.burnValue("lava_bucket"))
        assertEquals(0.0, FuelPolicy.burnValue("warped_planks"))
    }

    @Test
    fun returnsNullWhenNothingIsBurnable() {
        assertNull(FuelPolicy.choose(mapOf("cobblestone" to 64, "iron_ingot" to 5), 1))
        assertNull(FuelPolicy.choose(emptyMap(), 4))
    }

    @Test
    fun picksLongestBurningOption() {
        val c = FuelPolicy.choose(mapOf("coal" to 2, "birch_log" to 4), 100)!!
        assertEquals("birch_planks", c.item)
        assertEquals(4, c.craftPlanksFromLogs)
    }

    @Test
    fun ordersFuelPreference() {
        val order = FuelPolicy.preferenceOrder(
            mapOf("oak_log" to 1, "stick" to 4, "coal" to 1, "oak_planks" to 2, "blaze_rod" to 1)
        )
        assertEquals(listOf("coal", "blaze_rod", "oak_planks", "stick", "oak_log"), order)
    }

    @Test
    fun convertsWoodVariantsToMatchingPlanks() {
        val c = FuelPolicy.choose(mapOf("spruce_wood" to 2), 6)!!
        assertEquals("spruce_planks", c.item)
        assertTrue(c.craftPlanksFromLogs > 0)
    }

    @Test
    fun openFurnaceOnlyLoadsSpareFuelThatCanFinishAnItem() {
        val inventory = mapOf("stick" to 3, "birch_log" to 1)
        val reserved = mapOf("stick" to 2, "birch_log" to 1)
        assertNull(FuelPolicy.choose(inventory, 1, reserved, convertLogs = false))
        val spare = inventory + ("birch_log" to 2)
        assertEquals(FuelPolicy.Choice("birch_log", 1), FuelPolicy.choose(spare, 1, reserved, convertLogs = false))
    }

    @Test
    fun selectsEnoughFuelForTheWholeBatchBeforeLoadingTheFurnace() {
        val inventory = mapOf("coal" to 1, "oak_planks" to 20)
        assertEquals(FuelPolicy.Choice("oak_planks", 6), FuelPolicy.choose(inventory, 9, convertLogs = false))
    }
}
