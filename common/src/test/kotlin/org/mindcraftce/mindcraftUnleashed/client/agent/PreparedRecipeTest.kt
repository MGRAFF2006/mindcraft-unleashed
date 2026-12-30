package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep

class PreparedRecipeTest {
    @Test fun ironHandoffRequiresNewOreAndChecksBothSidesOfSmelting() {
        val recipe = PreparedRecipe.parse("smelt 24 raw_iron")!!
        val before = mapOf("raw_iron" to 3, "iron_ingot" to 12)
        val ready = before + ("raw_iron" to 27)
        val after = before + ("iron_ingot" to 36)
        assertFalse(recipe.ready(before, before))
        assertFalse(recipe.ready(before, before + ("raw_iron" to 24)))
        assertTrue(recipe.ready(before, ready))
        assertEquals(RoutineStep.Call("smelt", mapOf("item" to "raw_iron", "count" to 24)), recipe.call)
        assertFalse(recipe.verified(ready, after + ("raw_iron" to 27)))
        assertFalse(recipe.verified(ready, after + ("iron_ingot" to 35)))
        assertTrue(recipe.verified(ready, after))
    }

    @Test fun movingOreBetweenHandsCannotProduceANewGain() {
        val ore = mapOf("raw_iron" to 24)
        val recipe = PreparedRecipe.parse("smelt 24 raw_iron")!!
        assertFalse(recipe.ready(ore, ore, usable = ore))
        assertFalse(recipe.ready(emptyMap(), ore, usable = emptyMap()))
        val pick = PreparedRecipe.parse("craft iron_pickaxe")!!
        val held = mapOf("iron_ingot" to 3, "stick" to 2)
        assertFalse(pick.ready(emptyMap(), held + ("iron_pickaxe" to 1), usable = held))
    }

    @Test fun stoneRecipeCanConsumeAnotherAcceptedMaterial() {
        val stone = mapOf("cobblestone" to 10, "cobbled_deepslate" to 40)
        val recipe = PreparedRecipe.parse("craft stone_pickaxe")!!
        assertTrue(recipe.verified(stone, stone + ("cobbled_deepslate" to 37) + ("stone_pickaxe" to 1)))
        assertFalse(recipe.verified(stone, stone + ("stone_pickaxe" to 1)))
    }

    @Test fun pickRequiresSticksNewMaterialAndMissingOutput() {
        val recipe = PreparedRecipe.parse("craft stone_pickaxe")!!
        val stock = mapOf("cobblestone" to 32, "stick" to 2)
        assertTrue(recipe.ready(emptyMap(), stock))
        assertFalse(recipe.ready(stock, stock))
        assertFalse(recipe.ready(emptyMap(), stock - "stick"))
        assertFalse(recipe.ready(emptyMap(), stock + ("stone_pickaxe" to 1)))
        assertTrue(recipe.verified(stock, mapOf("stone_pickaxe" to 1, "cobblestone" to 29)))
        assertTrue(PreparedRecipe.parse("craft furnace")!!.ready(emptyMap(), stock - "stick"))
    }

    @Test fun collectionGoalsKeepTheirMaterials() {
        val pick = PreparedRecipe.parse("craft diamond_pickaxe")!!
        assertFalse(pick.supports(SurvivalRoute.parse("Get 3 diamonds")!!))
        assertTrue(pick.supports(SurvivalRoute.parse("Get fully enchanted diamond gear")!!))
        val smelt = PreparedRecipe.parse("smelt 24 raw_iron")!!
        assertFalse(smelt.supports(SurvivalRoute.parse("Get 24 raw_iron")!!))
        assertFalse(smelt.supports(SurvivalRoute.parse("Get 3 iron_ingot")!!))
        assertTrue(smelt.supports(SurvivalRoute.parse("Get 24 iron_ingot")!!))
    }

    @Test fun textCallsUseTheAdvertisedSlotWithAndWithoutModelSelection() {
        for (multiple in listOf(false, true)) {
            val model = if (multiple) "'worker'," else ""
            val text = "!directTask('mine 24 raw_iron', '', '', '', ${model}'smelt 24 raw_iron')"
            val call = org.mindcraftce.mindcraftUnleashed.core.tools.ToolParser.parse(text) {
                BrainToolRegistry.get(it, includeModelParameter = multiple, includeFollowUp = true)
            }.single()
            assertEquals("smelt 24 raw_iron", call.args["then"])
            assertEquals(if (multiple) "worker" else null, call.args["model"])
        }
    }

    @Test fun onlyExplicitRecipesAreAvailable() {
        for (text in listOf("smelt 0 raw_iron", "smelt 33 raw_iron", "craft stone_pickaxe and drop",
            "craft diamond_block", "mine diamond_ore", "smelt 1.5 raw_iron", "", "throwItem")) {
            assertNull(PreparedRecipe.parse(text))
        }
        fun schema(enabled: Boolean) = BrainToolRegistry.schemas(includeModelParameter = false,
            includeFollowUp = enabled).first { it.function.name == "directTask" }.function.parameters.toString()
        assertFalse("then" in schema(false))
        assertTrue("then" in schema(true))
        assertFalse("model" in schema(true))
    }
}
