package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecipeResolverTest {

    private fun id(path: String) = Identifier.fromNamespaceAndPath("minecraft", path)

    private fun ing(vararg items: String, per: Int = 1) =
        CraftPlanner.Ingredient(items.map { id(it) }.toCollection(LinkedHashSet()), per)

    private val index: Map<Identifier, CraftPlanner.Recipe> = mapOf(
        id("diamond_pickaxe") to CraftPlanner.Recipe(1, listOf(ing("diamond", per = 3), ing("stick", per = 2))),
        id("iron_pickaxe") to CraftPlanner.Recipe(1, listOf(ing("iron_ingot", per = 3), ing("stick", per = 2))),
        id("stick") to CraftPlanner.Recipe(4, listOf(ing("oak_planks", "birch_planks", per = 2))),
        id("oak_planks") to CraftPlanner.Recipe(4, listOf(ing("oak_log"))),
        id("birch_planks") to CraftPlanner.Recipe(4, listOf(ing("birch_log"))),
        id("chest") to CraftPlanner.Recipe(1, listOf(ing("oak_planks", "birch_planks", per = 8))),
        id("bucket") to CraftPlanner.Recipe(1, listOf(ing("iron_ingot", per = 3))),
        id("iron_ingot") to CraftPlanner.Recipe(9, listOf(ing("iron_block"))),
        id("iron_block") to CraftPlanner.Recipe(1, listOf(ing("iron_ingot", per = 9))),
        id("diamond") to CraftPlanner.Recipe(9, listOf(ing("diamond_block"))),
        id("diamond_block") to CraftPlanner.Recipe(1, listOf(ing("diamond", per = 9)))
    )

    private fun plan(target: String, count: Int, inventory: Map<String, Int>): CraftPlanner.Plan =
        RecipeResolver.plan(
            index,
            inventory.mapKeys { id(it.key) },
            AcquisitionRegistry::isPlannerLeaf,
            id(target),
            count
        )

    @Test
    fun craftingATableSpendsPlanksNeededForTheAxe() {
        val planks = ing("oak_planks", "mangrove_planks", per = 3)
        val recipes = index + mapOf(
            id("wooden_axe") to CraftPlanner.Recipe(1, listOf(planks, ing("stick", per = 2))),
            id("mangrove_planks") to CraftPlanner.Recipe(4, listOf(ing("mangrove_log")))
        )
        fun refill(held: Int, logs: Int): List<CraftStep> {
            val inventory = mapOf(id("stick") to 4, id("mangrove_planks") to held, id("mangrove_log") to logs)
            val plan = RecipeResolver.plan(recipes, inventory, AcquisitionRegistry::isPlannerLeaf, id("wooden_axe"), 1)
            return CraftGrid.refillAfterPlacement(plan, recipes::get)
        }
        assertTrue(refill(6, 5).isEmpty())
        assertEquals(listOf(CraftStep(id("mangrove_planks"), 1)), refill(2, 5))
        assertTrue(refill(2, 0).isEmpty())
        assertEquals("compatible planks", CraftGrid.ingredientLabel(planks))
        assertEquals("oak_planks", CraftGrid.ingredientLabel(ing("oak_planks")))
        val nested = CraftPlanner.Plan.Ready(listOf(CraftStep(id("stick"), 1), CraftStep(id("chest"), 1)))
        assertTrue(CraftGrid.refillAfterPlacement(nested, recipes::get).isEmpty())
    }

    @Test
    fun ironPickaxeIsReadyWhenIngots() {
        val plan = plan("iron_pickaxe", 1, mapOf("iron_ingot" to 3, "stick" to 2))
        assertTrue(plan is CraftPlanner.Plan.Ready)
        assertTrue((plan as CraftPlanner.Plan.Ready).steps.isEmpty())
    }

    @Test
    fun ironPickaxePlansPlanks() {
        val plan = plan("iron_pickaxe", 1, mapOf("iron_ingot" to 3, "oak_log" to 1))
        assertTrue(plan is CraftPlanner.Plan.Ready)
        val steps = (plan as CraftPlanner.Plan.Ready).steps.map { it.item.path }
        assertEquals(listOf("oak_planks", "stick"), steps)
    }

    @Test
    fun diamondPickaxeShortfallReportsMissingDiamondsInstead() {
        val plan = plan("diamond_pickaxe", 1, mapOf("stick" to 2))
        assertTrue(plan is CraftPlanner.Plan.Insufficient)
        val missing = (plan as CraftPlanner.Plan.Insufficient).missing.mapKeys { it.key.path }
        assertEquals(3, missing["diamond"])
        assertFalse(missing.containsKey("diamond_block"))
    }

    @Test
    fun ironIngotRemainsLeafDespiteIronBlock() {
        val plan = plan("iron_ingot", 3, emptyMap())
        assertTrue(plan is CraftPlanner.Plan.Insufficient)
        val missing = (plan as CraftPlanner.Plan.Insufficient).missing.mapKeys { it.key.path }
        assertEquals(mapOf("iron_ingot" to 3), missing)
    }

    @Test
    fun chestPlansPlanksFromTwoLogs() {
        val plan = plan("chest", 1, mapOf("oak_log" to 2))
        assertTrue(plan is CraftPlanner.Plan.Ready)
        val steps = (plan as CraftPlanner.Plan.Ready).steps
        assertEquals(listOf("oak_planks"), steps.map { it.item.path })
        assertEquals(8, steps.single().count)
    }

    @Test
    fun bucketShortfallReportsMissingIronIngots() {
        val plan = plan("bucket", 1, emptyMap())
        assertTrue(plan is CraftPlanner.Plan.Insufficient)
        val missing = (plan as CraftPlanner.Plan.Insufficient).missing.mapKeys { it.key.path }
        assertEquals(mapOf("iron_ingot" to 3), missing)
    }

    @Test
    fun unknownTargetReportsItselfAsMissing() {
        val plan = plan("water_bucket", 1, emptyMap())
        assertTrue(plan is CraftPlanner.Plan.Insufficient)
        val missing = (plan as CraftPlanner.Plan.Insufficient).missing.mapKeys { it.key.path }
        assertEquals(mapOf("water_bucket" to 1), missing)
    }

    @Test
    fun testTagIngredientChoosesVariantCraftableFromInventory() {
        val plan = plan("stick", 4, mapOf("birch_log" to 1))
        assertTrue(plan is CraftPlanner.Plan.Ready)
        val steps = (plan as CraftPlanner.Plan.Ready).steps.map { it.item.path }
        assertEquals(listOf("birch_planks"), steps)
    }

    @Test
    fun testTagIngredientPicksCheapestMissingVariant() {
        val panes = mapOf(
            id("computer") to CraftPlanner.Recipe(1, listOf(ing("stone", per = 7), ing("white_stained_glass_pane", "glass_pane"))),
            id("white_stained_glass_pane") to CraftPlanner.Recipe(16, listOf(ing("white_stained_glass", per = 6))),
            id("white_stained_glass") to CraftPlanner.Recipe(8, listOf(ing("glass", per = 8), ing("white_dye"))),
            id("white_dye") to CraftPlanner.Recipe(1, listOf(ing("bone_meal"))),
            id("bone_meal") to CraftPlanner.Recipe(3, listOf(ing("bone"))),
            id("glass_pane") to CraftPlanner.Recipe(16, listOf(ing("glass", per = 6))),
        )
        val plan = RecipeResolver.plan(panes, mapOf(id("stone") to 7), AcquisitionRegistry::isPlannerLeaf, id("computer"), 1)
        assertEquals(mapOf(id("glass") to 6), (plan as CraftPlanner.Plan.Insufficient).missing)
    }
}
