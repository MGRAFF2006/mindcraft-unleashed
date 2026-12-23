package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class SmeltToolTest {
    private val flesh = Identifier.parse("minecraft:rotten_flesh")

    @Test
    fun tropicalFishPickupChecksSyncedRecipesBeforeSuggestingAFurnaceTrip() {
        val fish = Identifier.parse("tropical_fish")
        val gains = mapOf(fish to 1)
        fun hint(furnace: Boolean?, autoMeal: Identifier?) = SmeltTool.mealAdvice(gains, autoMeal, { true }) {
            SmeltTool.inputFailure(it, furnace, false, false)
        }
        val warning = hint(false, fish)
        assertTrue("Skip the furnace" in warning && "Auto-eat" in warning)
        assertFalse("Auto-eat" in hint(false, null))
        assertEquals("", hint(true, null))
        assertEquals("", hint(null, null))
        assertFalse("Skip the furnace" in hint(true, fish))
    }

    @Test
    fun earlierHuntDropsMayAlreadyBeGoneAtTheEndOfTheHunt() {
        for (item in listOf("tropical_fish", "beef", "chicken")) {
            val advice = SmeltTool.mealAdvice(mapOf(Identifier.parse(item) to 1), null, { false }) {
                error("no held input to check")
            }
            assertTrue("No $item left" in advice && "Skip the furnace" in advice)
        }
    }

    @Test
    fun consumedMeatDoesNotHideTheRecipeWarningForAHeldFish() {
        val fish = Identifier.parse("tropical_fish")
        val gains = mapOf(Identifier.parse("beef") to 1, fish to 1)
        val advice = SmeltTool.mealAdvice(gains, fish, { it == fish }) {
            SmeltTool.inputFailure(it, false, false, false)
        }
        assertTrue("No beef left" in advice && "Skip the furnace for tropical_fish" in advice)
        assertTrue("Auto-eat" in advice)
    }

    @Test
    fun onlyWarnAboutFoodThatAutoEatCanTakeFromTheseGains() {
        val beef = Identifier.parse("beef")
        val other = Identifier.parse("mod:tropical_fish")
        fun hint(item: Identifier, count: Int, meal: Identifier?) =
            SmeltTool.mealAdvice(mapOf(item to count), meal, { true }) { error("unexpected recipe lookup") }
        val warning = hint(beef, 2, beef)
        assertTrue("Auto-eat" in warning && "beef" in warning && "smelt" in warning)
        assertEquals("", hint(beef, 2, null))
        assertEquals("", hint(beef, 2, Identifier.parse("cod")))
        assertEquals("", hint(beef, -1, beef))
        assertEquals("", hint(other, 1, other))
        assertEquals("", hint(Identifier.parse("bread"), 1, Identifier.parse("bread")))
    }

    @Test
    fun missingTropicalFishDoesNotSendTheHelperBackForMoreSmeltingInput() {
        val fish = Identifier.parse("tropical_fish")
        val missing = requireNotNull(SmeltTool.missingInput(fish, directRequest = true, autoEat = true))
        assertEquals(ToolStatus.FAILED, missing.status)
        assertEquals(ToolCodes.SMELT_FAILED, missing.code)
        assertTrue("Auto-eat" in missing.text && "cod or salmon" in missing.text)
        assertFalse("Auto-eat" in requireNotNull(SmeltTool.missingInput(fish, true, false)).text)
        assertNull(SmeltTool.missingInput(fish, directRequest = false, autoEat = true))
        for (item in listOf("mod:tropical_fish", "cod", "salmon", "raw_iron"))
            assertNull(SmeltTool.missingInput(Identifier.parse(item), true, true))
    }

    @Test
    fun unresolvedTropicalFishAdvicePreservesTheAcquisitionBlocker() {
        assertEquals("Custom pack note", ObtainTool.unavailableAdvice(Identifier.parse("mod:tropical_fish"), "Custom pack note"))
        val advice = ObtainTool.unavailableAdvice(Identifier.parse("tropical_fish"), "Custom pack note")
        assertTrue("eaten raw" in advice && "safe bank" in advice && "cod or salmon" in advice)
        assertTrue(advice.endsWith("Custom pack note"))
    }

    @Test
    fun acceptsOnlyTheExactInventoryLabelOfAHeldItem() {
        val chicken = Identifier.parse("chicken")
        fun resolve(name: String) = SmeltTool.inventoryLabel(name) {
            if (it == chicken) "Raw Chicken" else null
        }
        assertEquals(chicken, resolve("chicken \"Raw Chicken\""))
        assertNull(resolve("chicken \"Cooked Chicken\""))
        assertNull(resolve("chicken \"Raw Chicken\" x2"))
        assertNull(resolve("example:chicken \"Raw Chicken\""))
        assertNull(resolve("beef \"Raw Beef\""))
        assertNull(resolve("Raw Chicken"))
    }

    @Test
    fun unsupportedFleshGivesFoodAdviceInsteadOfRequestingFuel() {
        val failure = SmeltTool.inputFailure(flesh, false, false, false)!!
        assertEquals(ToolStatus.FAILED, failure.status)
        assertEquals(ToolCodes.SMELT_FAILED, failure.code)
        assertTrue(failure.text.contains("no recipe", ignoreCase = true))
        assertTrue(failure.text.contains("rotten_flesh"))
        assertTrue(failure.text.contains("fresh food"))
        assertTrue(failure.text.contains("last resort"))
        val other = SmeltTool.inputFailure(Identifier.parse("example:rotten_flesh"), false, false, false)!!
        assertTrue(other.text.contains("example:rotten_flesh"))
        assertFalse(other.text.contains("eat"))
    }

    @Test
    fun packRecipesCanMakeFleshValidAtAnyStation() {
        assertNull(SmeltTool.inputFailure(flesh, true, false, false))
        assertNull(SmeltTool.inputFailure(flesh, false, true, false))
        assertNull(SmeltTool.inputFailure(flesh, false, false, true))
    }

    @Test
    fun missingRecipeSyncCannotRuleOutCooking() {
        assertNull(SmeltTool.inputFailure(Identifier.parse("cod"), null, false, false))
        assertNull(SmeltTool.inputFailure(flesh, false, null, false))
        assertNull(SmeltTool.inputFailure(flesh, false, false, null))
    }

    @Test
    fun onlyPrivateSurvivalHelpersCheckInputs() {
        assertTrue(SmeltTool.shouldCheckRecipes(AgentMode.HELPER, published = false, survival = true))
        assertFalse(SmeltTool.shouldCheckRecipes(AgentMode.HELPER, published = null, survival = true))
        assertFalse(SmeltTool.shouldCheckRecipes(AgentMode.HELPER, published = true, survival = true))
        assertFalse(SmeltTool.shouldCheckRecipes(AgentMode.HELPER, published = false, survival = false))
        assertFalse(SmeltTool.shouldCheckRecipes(AgentMode.RP, published = false, survival = true))
    }
}
