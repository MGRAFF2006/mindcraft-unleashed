package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.SlotDisplay
import net.minecraft.world.item.crafting.display.SlotDisplayContext

// items to make, not craft operations
data class CraftStep(val item: Identifier, val count: Int)

class CraftPlanner(private val client: Minecraft) {
    data class Ingredient(val accepted: Set<Identifier>, val perCraft: Int)

    // row-major (null = empty), absent for shapeless
    data class Shaped(val width: Int, val height: Int, val cells: List<Set<Identifier>?>)

    data class Recipe(
        val outputCount: Int,
        val ingredients: List<Ingredient>,
        val shaped: Shaped? = null
    )

    sealed class Plan {
        data class Ready(val steps: List<CraftStep>) : Plan()
        data class Insufficient(val missing: Map<Identifier, Int>, val steps: List<CraftStep>) : Plan()
    }

    // snapshot per planner, the book overlay grows as recipes unlock
    private val index: Map<Identifier, Recipe> by lazy { RecipeIndex.index() + bookIndex().orEmpty() }

    val acquisition: AcquisitionContext by lazy {
        AcquisitionContext(
            RecipeView.of(index, RecipeIndex.data()),
            { BuiltInRegistries.BLOCK.containsKey(it) },
            inventory = ::currentCounts
        )
    }

    fun plan(target: Identifier, count: Int): Plan =
        RecipeResolver.plan(index, currentCounts(), { AcquisitionRegistry.isPlannerLeaf(it, acquisition) }, target, count)

    fun resolve(id: Identifier): Resolution = AcquisitionRegistry.resolve(id, acquisition)

    fun hasRecipe(id: Identifier): Boolean = index.containsKey(id)

    fun recipeFor(id: Identifier): Recipe? = index[id]

    fun ingredientReservations(steps: List<CraftStep>): Map<String, Int> =
        ingredientReservations(steps) { recipeFor(it) }

    companion object {
        // reserve all tag variants needed by pending steps so FuelPolicy won't burn them
        fun ingredientReservations(
            steps: List<CraftStep>,
            recipeFor: (Identifier) -> Recipe?
        ): Map<String, Int> {
            val out = HashMap<String, Int>()
            for (step in steps) {
                val recipe = recipeFor(step.item) ?: continue
                val crafts = (step.count + recipe.outputCount - 1) / recipe.outputCount
                for (ingredient in recipe.ingredients) {
                    val need = ingredient.perCraft * crafts
                    for (id in ingredient.accepted) out.merge(id.path, need, Int::plus)
                }
            }
            return out
        }
    }

    private fun currentCounts(): Map<Identifier, Int> = client.player?.let { InventorySnapshot.take(it) }.orEmpty()

    private fun bookIndex(): Map<Identifier, Recipe>? {
        val player = client.player ?: return null
        val world = client.level ?: return null
        val params = SlotDisplayContext.fromLevel(world)
        val index = HashMap<Identifier, Recipe>()

        for (collection in player.recipeBook.collections) {
            for (entry in collection.recipes) {
                val display = entry.display()
                val output = display.result().resolveForStacks(params).firstOrNull { !it.isEmpty } ?: continue
                val outId = output.itemId
                if (index.containsKey(outId)) continue

                val slots = when (display) {
                    is ShapedCraftingRecipeDisplay -> display.ingredients()
                    is ShapelessCraftingRecipeDisplay -> display.ingredients()
                    else -> continue
                }

                // LinkedHashSet keeps the main item first but still groups equal sets
                fun accepted(slot: SlotDisplay): LinkedHashSet<Identifier> =
                    slot.resolveForStacks(params).filter { !it.isEmpty }.map { it.itemId }.toCollection(LinkedHashSet())

                val ingredients = groupIngredients(slots.map { accepted(it) }.filter { it.isNotEmpty() })
                if (ingredients.isEmpty()) continue

                val shaped = (display as? ShapedCraftingRecipeDisplay)?.let { d ->
                    val cells = d.ingredients().map { accepted(it).ifEmpty { null } }
                    if (cells.size == d.width() * d.height()) Shaped(d.width(), d.height(), cells) else null
                }

                index[outId] = Recipe(output.count, ingredients, shaped)
            }
        }
        return index
    }
}

fun groupIngredients(slots: List<Set<Identifier>>): List<CraftPlanner.Ingredient> =
    slots.groupingBy { it }.eachCount().map { (accepted, n) -> CraftPlanner.Ingredient(accepted, n) }

object RecipeResolver {
    private const val MAX_DEPTH = 6

    fun plan(
        index: Map<Identifier, CraftPlanner.Recipe>,
        inventory: Map<Identifier, Int>,
        isLeaf: (Identifier) -> Boolean,
        target: Identifier,
        count: Int
    ): CraftPlanner.Plan {
        val recipe = (if (isLeaf(target)) null else index[target])
            ?: return CraftPlanner.Plan.Insufficient(mapOf(target to count), emptyList())

        val inv = HashMap(inventory)
        val steps = ArrayList<CraftStep>()
        val missing = LinkedHashMap<Identifier, Int>()
        val crafts = ceilDiv(count, recipe.outputCount)
        // seed target in path so reversible recipes don't loop back
        resolveIngredients(index, isLeaf, recipe, crafts, inv, steps, missing, hashSetOf(target), 0)

        return if (missing.isEmpty()) CraftPlanner.Plan.Ready(steps)
        else CraftPlanner.Plan.Insufficient(missing, steps)
    }

    private fun resolve(
        index: Map<Identifier, CraftPlanner.Recipe>,
        isLeaf: (Identifier) -> Boolean,
        item: Identifier,
        count: Int,
        inv: HashMap<Identifier, Int>,
        steps: MutableList<CraftStep>,
        missing: LinkedHashMap<Identifier, Int>,
        path: Set<Identifier>,
        depth: Int
    ): Boolean {
        val have = inv[item] ?: 0
        val use = minOf(have, count)
        if (use > 0) inv[item] = have - use
        val remaining = count - use
        if (remaining <= 0) return true

        val recipe = if (isLeaf(item)) null else index[item]
        if (recipe == null || depth >= MAX_DEPTH || item in path) {
            missing[item] = (missing[item] ?: 0) + remaining
            return false
        }

        val crafts = ceilDiv(remaining, recipe.outputCount)
        val ok = resolveIngredients(index, isLeaf, recipe, crafts, inv, steps, missing, path + item, depth)
        if (ok) {
            steps.add(CraftStep(item, remaining))
            // crafts make whole batches, bank the extra so siblings can use it
            val produced = crafts * recipe.outputCount
            if (produced > remaining) inv[item] = (inv[item] ?: 0) + (produced - remaining)
        }
        return ok
    }

    private fun resolveIngredients(
        index: Map<Identifier, CraftPlanner.Recipe>,
        isLeaf: (Identifier) -> Boolean,
        recipe: CraftPlanner.Recipe,
        crafts: Int,
        inv: HashMap<Identifier, Int>,
        steps: MutableList<CraftStep>,
        missing: LinkedHashMap<Identifier, Int>,
        path: Set<Identifier>,
        depth: Int
    ): Boolean {
        var allOk = true
        for (ing in recipe.ingredients) {
            val needed = ing.perCraft * crafts
            var remaining = needed
            for (id in ing.accepted) {
                if (remaining <= 0) break
                val have = inv[id] ?: 0
                val take = minOf(have, remaining)
                if (take > 0) {
                    inv[id] = have - take
                    remaining -= take
                }
            }
            if (remaining <= 0) continue

            val rep = chooseRep(index, isLeaf, ing.accepted, remaining, inv, path, depth)
            if (!resolve(index, isLeaf, rep, remaining, inv, steps, missing, path, depth + 1)) allOk = false
        }
        return allOk
    }

    // prefer a craftable variant, then smallest raw shortfall, breaking ties toward oak/craftable
    private fun chooseRep(
        index: Map<Identifier, CraftPlanner.Recipe>,
        isLeaf: (Identifier) -> Boolean,
        accepted: Set<Identifier>,
        needed: Int,
        inv: HashMap<Identifier, Int>,
        path: Set<Identifier>,
        depth: Int
    ): Identifier {
        val shortfalls = LinkedHashMap<Identifier, Map<Identifier, Int>>()
        for (id in accepted) {
            val missing = shortfall(index, isLeaf, id, needed, inv, path, depth) ?: continue
            if (missing.isEmpty()) return id
            shortfalls[id] = missing
        }
        val score = { m: Map<Identifier, Int> -> m.size * 1_000_000L + m.values.sum() }
        val fewest = shortfalls.values.minOfOrNull(score)
        val candidates = accepted.filter { id -> shortfalls[id]?.let(score) == fewest }.ifEmpty { accepted.toList() }
        return candidates.firstOrNull { it.path.startsWith("oak_") && !isLeaf(it) && index.containsKey(it) }
            ?: candidates.firstOrNull { !isLeaf(it) && index.containsKey(it) }
            ?: candidates.first()
    }

    private fun shortfall(
        index: Map<Identifier, CraftPlanner.Recipe>,
        isLeaf: (Identifier) -> Boolean,
        id: Identifier,
        needed: Int,
        inv: HashMap<Identifier, Int>,
        path: Set<Identifier>,
        depth: Int
    ): Map<Identifier, Int>? {
        if (id in path) return null
        val invCopy = HashMap(inv)
        val throwSteps = ArrayList<CraftStep>()
        val throwMissing = LinkedHashMap<Identifier, Int>()
        resolve(index, isLeaf, id, needed, invCopy, throwSteps, throwMissing, path, depth + 1)
        return throwMissing
    }

    private fun ceilDiv(a: Int, b: Int): Int = if (b <= 0) a else (a + b - 1) / b
}
