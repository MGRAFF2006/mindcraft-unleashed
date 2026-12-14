package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CraftGridTest {

    private fun id(path: String) = Identifier.fromNamespaceAndPath("minecraft", path)
    private fun acc(vararg items: String): Set<Identifier> = items.map { id(it) }.toCollection(LinkedHashSet())
    private fun ing(vararg items: String, per: Int = 1) = CraftPlanner.Ingredient(acc(*items), per)

    @Test
    fun smallShapelessRecipeFitsIn2x2Grid() {
        val recipe = CraftPlanner.Recipe(1, listOf(ing("oak_planks", per = 4)))
        assertFalse(CraftGrid.needsTable(recipe))
        val cells = CraftGrid.cells(recipe, gridSize = 2)
        assertEquals(listOf(1, 2, 3, 4), cells.map { it.gridSlot })
        assertTrue(cells.all { id("oak_planks") in it.accepted })
    }

    @Test
    fun shapelessRecipe() {
        val recipe = CraftPlanner.Recipe(1, listOf(ing("oak_planks", per = 8)))
        assertTrue(CraftGrid.needsTable(recipe))
        val cells = CraftGrid.cells(recipe, gridSize = 3)
        assertEquals((1..8).toList(), cells.map { it.gridSlot })
    }

    @Test
    fun shaped3x3RecipeMapsCellsTopLeft() {
        val d = acc("diamond")
        val s = acc("stick")
        val shaped = CraftPlanner.Shaped(
            width = 3, height = 3,
            cells = listOf(d, d, d, null, s, null, null, s, null)
        )
        val recipe = CraftPlanner.Recipe(1, listOf(ing("diamond", per = 3), ing("stick", per = 2)), shaped)
        assertTrue(CraftGrid.needsTable(recipe))
        val cells = CraftGrid.cells(recipe, gridSize = 3)
        assertEquals(listOf(1, 2, 3, 5, 8), cells.map { it.gridSlot })
        assertEquals(d, cells[0].accepted)
        assertEquals(s, cells[3].accepted)
    }

    @Test
    fun shaped2x2RecipeMapsWithinInventoryGrid() {
        val p = acc("oak_planks")
        val shaped = CraftPlanner.Shaped(2, 2, listOf(p, p, p, p))
        val recipe = CraftPlanner.Recipe(1, listOf(ing("oak_planks", per = 4)), shaped)
        assertFalse(CraftGrid.needsTable(recipe))
        val cells = CraftGrid.cells(recipe, gridSize = 2)
        assertEquals(listOf(1, 2, 3, 4), cells.map { it.gridSlot })
    }

    @Test
    fun tallShapedRecipeAdvancesRows() {
        val s = acc("stick")
        val shaped = CraftPlanner.Shaped(1, 2, listOf(s, s))
        val cells = CraftGrid.cells(CraftPlanner.Recipe(2, listOf(ing("stick", per = 2)), shaped), gridSize = 3)
        assertEquals(listOf(1, 4), cells.map { it.gridSlot })
    }
}
