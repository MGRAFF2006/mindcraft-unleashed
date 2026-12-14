package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IngredientReservationsTest {

    private fun id(path: String) = Identifier.fromNamespaceAndPath("minecraft", path)

    private val stickRecipe = CraftPlanner.Recipe(
        outputCount = 4,
        ingredients = listOf(CraftPlanner.Ingredient(setOf(id("oak_planks"), id("birch_planks")), 2))
    )
    private val pickaxeRecipe = CraftPlanner.Recipe(
        outputCount = 1,
        ingredients = listOf(
            CraftPlanner.Ingredient(setOf(id("iron_ingot")), 3),
            CraftPlanner.Ingredient(setOf(id("stick")), 2)
        )
    )
    private val index = mapOf(id("stick") to stickRecipe, id("iron_pickaxe") to pickaxeRecipe)

    private fun reservations(vararg steps: CraftStep) =
        CraftPlanner.ingredientReservations(steps.toList()) { index[it] }

    @Test
    fun tagSlotsReserveEveryAcceptedVariant() {
        val r = reservations(CraftStep(id("stick"), 4))
        assertEquals(2, r["oak_planks"])
        assertEquals(2, r["birch_planks"])
    }

    @Test
    fun testCraftCountRoundsUpByRecipeOutput() {
        val r = reservations(CraftStep(id("stick"), 5))
        assertEquals(4, r["oak_planks"])
    }

    @Test
    fun multipleStepsAccumulate() {
        val r = reservations(CraftStep(id("stick"), 4), CraftStep(id("iron_pickaxe"), 1))
        assertEquals(3, r["iron_ingot"])
        assertEquals(2, r["stick"])
        assertEquals(2, r["oak_planks"])
    }

    @Test
    fun testStepsWithoutKnownRecipeAreSkipped() {
        val r = reservations(CraftStep(id("mystery_item"), 9))
        assertTrue(r.isEmpty())
    }
}
