package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackRecipes
import org.mindcraftce.mindcraftUnleashed.client.skills.GenericRecipeShape
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef

class RecipeDataCheckTest {
    private val press = RecipeDataCheck.Recipe("data/ae2/recipe/inscriber/calculation_processor.json", Json.parseToJsonElement(
        """{"type":"ae2:inscriber","ingredients":{"bottom":"ae2:printed_silicon","middle":"minecraft:redstone","top":"ae2:printed_calculation_processor"},"mode":"press","result":{"id":"ae2:calculation_processor"}}""").jsonObject)
    private val inscribe = RecipeDataCheck.Recipe("data/ae2/recipe/inscriber/silicon_print.json", Json.parseToJsonElement(
        """{"type":"ae2:inscriber","ingredients":{"middle":"#c:silicon","top":"ae2:silicon_press"},"mode":"inscribe","result":{"id":"ae2:printed_silicon"}}""").jsonObject)
    private val shaped = RecipeDataCheck.Recipe("data/ae2/recipe/network/cable.json", Json.parseToJsonElement(
        """{"type":"minecraft:crafting_shaped","pattern":["a"],"key":{"a":"ae2:fluix_crystal"},"result":{"id":"ae2:cable"}}""").jsonObject)
    private val recipes = listOf(press, inscribe, shaped)
    private val tags = { t: String -> if (t == "c:silicon") listOf("ae2:silicon") else emptyList() }
    private val noAccepts = { _: MachineDef -> emptyMap<Int, Pair<String, String>>() }

    private fun machine(roles: Map<String, Int>? = null) =
        MachineDef(id = "ae2:inscriber", blocks = listOf("ae2:inscriber"), inputSlots = listOf(40, 41, 42), inputRoles = roles,
            outputSlots = listOf(43), recipeTypes = listOf("ae2:inscriber"))

    @Test
    fun samplesSummarizeModRecipeShapes() {
        val s = RecipeDataCheck.samples(recipes)
        assertTrue(s.contains("- ae2:inscriber x2."), s)
        assertTrue(s.contains("ingredients.bottom: id (in 1/2)"), s)
        assertTrue(s.contains("ingredients.middle: #tag|id"), s)
        assertTrue(s.contains("mode: \"inscribe\"|\"press\""), s)
        assertTrue(s.contains("result.id: id"), s)
        assertTrue(s.contains("data/ae2/recipe/inscriber/silicon_print.json: {\"type\":\"ae2:inscriber\""), s)
        assertTrue(!s.contains("crafting_shaped"), s)
    }

    @Test
    fun testParserMatchingZeroRecipesFails() {
        val r = RecipeDataCheck.check("recipes/inscriber.js", "ae2:inscriber", recipes, { emptyList() }, mapOf("ae2:inscriber" to machine()), noAccepts) { true }
        assertEquals(1, r.errors.size, r.errors.toString())
        assertTrue(r.errors.single().startsWith("recipes/inscriber.js read none of the mod's 2 ae2:inscriber recipes. One it read nothing from (data/ae2/recipe/inscriber/calculation_processor.json)"), r.errors.single())
    }

    @Test
    fun keyedInputsRequireMatchingMachineInputRoles() {
        val generic = GenericRecipeShape.parserFor("ae2:inscriber")
        val parse = { o: JsonObject -> generic.parse(o, tags) }
        val byPosition = RecipeDataCheck.check("machines/inscriber.json", "ae2:inscriber", recipes, parse, mapOf("ae2:inscriber" to machine()), noAccepts) { true }
        assertTrue(byPosition.errors.single().contains("which ae2:inscriber has no inputRoles for"), byPosition.errors.toString())

        val roles = mapOf("top" to 40, "bottom" to 41, "middle" to 42)
        assertTrue(RecipeDataCheck.check("m", "ae2:inscriber", recipes, parse, mapOf("ae2:inscriber" to machine(roles)), noAccepts) { true }.errors.isEmpty())

        val pressSlots = { _: MachineDef -> mapOf(42 to ("AppEngSlot" to "accepts 2: ae2:silicon_press, ae2:printed_calculation_processor")) }
        val swapped = mapOf("top" to 42, "bottom" to 41, "middle" to 40)
        val misfit = RecipeDataCheck.check("m", "ae2:inscriber", listOf(press), parse, mapOf("ae2:inscriber" to machine(swapped)), pressSlots) { true }
        assertTrue(misfit.errors.isEmpty(), "top is a press, slot 42 takes it: ${misfit.errors}")
        val wrong = mapOf("top" to 40, "bottom" to 41, "middle" to 42)
        val bad = RecipeDataCheck.check("m", "ae2:inscriber", listOf(press), parse, mapOf("ae2:inscriber" to machine(wrong)), pressSlots) { true }
        assertTrue(bad.errors.single().contains("puts minecraft:redstone (role middle) into slot 42"), bad.errors.toString())
    }

    @Test
    fun rejectsUnknownProducts() {
        val script = """[{"output":"ae2:no_such_thing","machine":"ae2:pressor","inputs":[{"item":"ae2:silicon","role":"middle"}]}]"""
        val r = RecipeDataCheck.check("p", "ae2:inscriber", recipes, { PackRecipes.fromScriptJson(script, null, "s", tags) },
            mapOf("ae2:inscriber" to machine()), noAccepts) { it != Identifier.parse("ae2:no_such_thing") }
        assertTrue(r.errors.any { it.contains("makes ae2:no_such_thing") }, r.errors.toString())
        assertTrue(r.errors.any { it.contains("names the machine ae2:pressor") }, r.errors.toString())
    }

    @Test
    fun scriptInputsPreserveRole() {
        val p = PackRecipes.fromScriptJson("""[{"output":"ae2:printed_silicon","machine":"ae2:inscriber","inputs":[
            {"item":"ae2:silicon_press","role":"top","keep":true},{"tag":"#c:silicon","role":"middle"}]}]""", null, "s", tags).single()
        assertEquals(listOf("top" to true, "middle" to false), p.inputs.map { it.role to it.keep })
        assertEquals(listOf("bottom", "middle", "top"), GenericRecipeShape.inputRoles(press.json))
        assertEquals(null, GenericRecipeShape.inputRoles(shaped.json))
    }
}
