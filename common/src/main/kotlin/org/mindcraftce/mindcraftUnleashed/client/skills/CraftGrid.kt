package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier

data class GridCell(val gridSlot: Int, val accepted: Set<Identifier>)

// vanilla grid: slot 0 output, 1..(gridSize*gridSize) row-major (2x2 = 1..4, 3x3 = 1..9)
object CraftGrid {

    fun needsTable(recipe: CraftPlanner.Recipe): Boolean {
        recipe.shaped?.let { return it.width > 2 || it.height > 2 }
        return recipe.ingredients.sumOf { it.perCraft } > 4
    }

    // Never start another table acquisition or a partial chain to restock a placed table.
    internal fun refillAfterPlacement(
        plan: CraftPlanner.Plan, recipeFor: (Identifier) -> CraftPlanner.Recipe?
    ): List<CraftStep> {
        if (plan !is CraftPlanner.Plan.Ready) return emptyList()
        return plan.steps.takeIf { steps ->
            steps.all { recipeFor(it.item)?.let(::needsTable) == false }
        }.orEmpty()
    }

    internal fun ingredientLabel(ingredient: CraftPlanner.Ingredient): String {
        val choices = ingredient.accepted
        if (choices.size == 1) return choices.first().path
        if (choices.all { it.path.endsWith("_planks") }) return "compatible planks"
        return choices.joinToString(" or ", limit = 3) { it.path }
    }

    fun cells(recipe: CraftPlanner.Recipe, gridSize: Int): List<GridCell> {
        val shaped = recipe.shaped
        if (shaped != null) {
            val out = ArrayList<GridCell>()
            for (row in 0 until shaped.height) {
                for (col in 0 until shaped.width) {
                    val accepted = shaped.cells.getOrNull(row * shaped.width + col) ?: continue
                    out.add(GridCell(1 + row * gridSize + col, accepted))
                }
            }
            return out
        }
        val out = ArrayList<GridCell>()
        var slot = 1
        for (ing in recipe.ingredients) {
            repeat(ing.perCraft) { out.add(GridCell(slot++, ing.accepted)) }
        }
        return out
    }
}
