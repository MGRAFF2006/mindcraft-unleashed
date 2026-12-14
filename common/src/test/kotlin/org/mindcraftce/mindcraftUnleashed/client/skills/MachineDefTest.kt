package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MachineDefTest {
    @Test
    fun parsesSmokerDefinitionWithSlotsFuel() {
        val m = MachineDef.parse("""
            {
              "blocks": ["minecraft:smoker"],
              "inputSlots": [0], "fuelSlot": 1, "outputSlots": [2],
              "secondsPerBatch": 5,
              "recipeTypes": ["minecraft:smoking"],
              "recipes": [{"output": "minecraft:cooked_beef", "inputs": [{"item": "minecraft:beef"}]}],
              "comment": "unknown keys are ignored"
            }
        """, "minecraft:smoker").getOrThrow()
        assertEquals("minecraft:smoker", m.id)
        assertEquals("minecraft:smoker", m.placeItem)
        assertEquals(listOf(0), m.inputSlots)
        assertEquals(1, m.fuelSlot)
        assertEquals(1, m.recipes.single().inputs.single().count)
        assertEquals(300, m.timeoutSeconds)
    }

    @Test
    fun parsesStonecutterSelectByButtonFlag() {
        val m = MachineDef.parse("""{"blocks":["stonecutter"],"inputSlots":[0],"outputSlots":[1],"selectByButton":true,"secondsPerBatch":0.5,
            "recipeTypes":["stonecutting"]}""", "minecraft:stonecutter").getOrThrow()
        assertTrue(m.selectByButton)
    }

    @Test
    fun rejectsMalformed() {
        val noBlocks = MachineDef.parse("""{"blocks":[],"recipeTypes":["minecraft:smoking"]}""", "x:y")
        assertTrue(noBlocks.exceptionOrNull()!!.message!!.contains("blocks"))
        val noRecipes = MachineDef.parse("""{"blocks":["minecraft:smoker"]}""", "x:y")
        assertTrue(noRecipes.exceptionOrNull()!!.message!!.contains("recipes"))
        val badInput = MachineDef.parse("""{"blocks":["a:b"],"recipes":[{"output":"a:c","inputs":[{"item":"a:d","tag":"a:e"}]}]}""", "x:y")
        assertTrue(badInput.exceptionOrNull()!!.message!!.contains("exactly one"))
        val notJson = MachineDef.parse("""{"blocks": """, "x:y")
        assertTrue(notJson.isFailure)
        val missingField = MachineDef.parse("""{"recipeTypes":["minecraft:smoking"]}""", "x:y")
        assertTrue(missingField.isFailure)
    }
}
