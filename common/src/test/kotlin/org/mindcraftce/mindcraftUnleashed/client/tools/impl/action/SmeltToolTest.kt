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
