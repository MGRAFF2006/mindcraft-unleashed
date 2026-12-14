package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class RecipeScannerTest {
    @TempDir lateinit var tmp: Path

    private fun file(root: Path, rel: String, text: String) {
        val f = root.resolve(rel)
        f.parent.createDirectories()
        f.writeText(text.trimIndent())
    }

    private fun id(s: String) = Identifier.parse(s)

    private fun fixture(): List<Path> {
        val vanilla = tmp.resolve("game/data")
        val mod = tmp.resolve("othermod/data")
        file(vanilla, "minecraft/tags/item/planks.json", """{"values":["minecraft:oak_planks"]}""")
        file(vanilla, "minecraft/recipe/stick.json", """
            {"type":"minecraft:crafting_shaped","key":{"#":"#minecraft:planks"},"pattern":["#","#"],"result":{"id":"minecraft:stick","count":4}}""")
        file(mod, "minecraft/tags/item/planks.json", """{"values":["othermod:rubber_planks"]}""")
        file(mod, "c/tags/item/ingots/tin.json", """{"values":["othermod:tin_ingot"]}""")
        file(mod, "c/tags/item/ingots.json", """{"values":["#c:ingots/tin"]}""")
        file(mod, "othermod/recipe/tools/tin_gear.json", """
            {"type":"minecraft:crafting_shaped","key":{"I":"#c:ingots","S":"minecraft:stick"},"pattern":[" I ","ISI"," I "],"result":{"id":"othermod:tin_gear"}}""")
        file(mod, "othermod/recipe/smelting/tin_ingot.json", """
            {"type":"minecraft:smelting","ingredient":"othermod:raw_tin","result":{"id":"othermod:tin_ingot"},"cookingtime":200}""")
        file(mod, "othermod/recipe/pressing/tin_plate.json", """
            {"type":"othermod:pressing","ingredients":[{"tag":"c:ingots/tin"}],"results":[{"id":"othermod:tin_plate","count":2}]}""")
        file(mod, "othermod/recipe/compat/needs_absent.json", """
            {"type":"minecraft:crafting_shapeless","neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"absentmod"}],
             "ingredients":["minecraft:stick"],"result":{"id":"othermod:ghost"}}""")
        file(mod, "othermod/recipe/compat/fabric_ok.json", """
            {"type":"minecraft:crafting_shapeless","fabric:load_conditions":[{"condition":"fabric:all_mods_loaded","values":["othermod"]}],
             "ingredients":["minecraft:stick"],"result":{"id":"othermod:real"}}""")
        file(mod, "othermod/recipe/broken.json", "{ not json")
        return listOf(vanilla, mod)
    }

    @Test
    fun craftingAndTagsMergeAcrossGame() {
        val data = RecipeScanner.scan(fixture(), isModLoaded = { it != "absentmod" })
        val stick = data.crafting.getValue(id("minecraft:stick"))
        assertEquals(setOf(id("minecraft:oak_planks"), id("othermod:rubber_planks")), stick.ingredients.single().accepted)
        val gear = data.crafting.getValue(id("othermod:tin_gear"))
        assertTrue(gear.ingredients.any { id("othermod:tin_ingot") in it.accepted })
        assertTrue(id("c:ingots/tin") in data.tagsOf(id("othermod:tin_ingot")))
        assertTrue(id("c:ingots") in data.tagsOf(id("othermod:tin_ingot")))
        assertFalse(data.crafting.containsKey(id("othermod:ghost")))
        assertTrue(data.crafting.containsKey(id("othermod:real")))
    }

    @Test
    fun cookingRecipesAreIndexedByOutput() {
        val data = RecipeScanner.scan(fixture())
        val cook = data.cooking.getValue(id("othermod:tin_ingot")).single()
        assertEquals(setOf(id("othermod:raw_tin")), cook.input)
        assertEquals("minecraft:smelting", cook.type)
    }

    @Test
    fun importsMachineRecipeTypesThroughGenericShape() {
        val press = MachineDef(id = "othermod:press", blocks = listOf("othermod:press"), recipeTypes = listOf("othermod:pressing"))
        val data = RecipeScanner.scan(fixture(), machines = listOf(press))
        val p = data.processes.getValue(id("othermod:tin_plate")).single()
        assertEquals(2, p.count)
        assertEquals("othermod:press", p.machine)
        assertEquals(listOf(ProcessInput(setOf(id("othermod:tin_ingot")), 1)), p.inputs)
        assertFalse(p.explicit)
        assertNull(RecipeScanner.scan(fixture()).processes[id("othermod:tin_plate")])
    }

    @Test
    fun testRegisteredParsersTurnCustomTypes() {
        try {
            RecipeTypeParsers.register("othermod:pressing", "test") { obj, _ ->
                listOf(ProcessRecipe(id("othermod:tin_plate"), 1, listOf(ProcessInput(setOf(id("othermod:tin_ingot")), 3)), "othermod:big_press", "script"))
            }
            assertEquals(1, RecipeTypeParsers.forType("othermod:pressing").size)
            val data = RecipeScanner.scan(fixture(), RecipeTypeParsers.snapshot())
            assertEquals(3, data.processes.getValue(id("othermod:tin_plate")).single().inputs.single().count)
        } finally {
            RecipeTypeParsers.unregisterOwner("test")
        }
        assertTrue(RecipeTypeParsers.forType("othermod:pressing").isEmpty())
    }

    @Test
    fun handWrittenMachineRecipesResolveTags() {
        val m = MachineDef(id = "minecraft:smoker", blocks = listOf("minecraft:smoker"), recipes = listOf(
            MachineRecipeDef("othermod:tin_plate", 1, listOf(MachineInputDef(tag = "#c:ingots", count = 2)))),
            recipeTypes = listOf("othermod:pressing"))
        val data = RecipeScanner.scan(fixture(), machines = listOf(m))
        val list = data.processes.getValue(id("othermod:tin_plate"))
        assertTrue(list.first().explicit)
        assertEquals(setOf(id("othermod:tin_ingot")), list.first().inputs.single().accepted)
        assertEquals(2, list.size)
    }

    @Test
    fun supportsModCraftingSerializersAfterVanillaTypes() {
        val mod = tmp.resolve("cc/data")
        file(mod, "computercraft/recipe/turtle_normal.json", """
            {"type":"computercraft:impostor_shaped","key":{"#":"minecraft:iron_ingot","C":"computercraft:computer_normal","I":"minecraft:chest"},
             "pattern":["###","#C#","#I#"],"result":{"id":"computercraft:turtle_normal"}}""")
        file(mod, "computercraft/recipe/disk_shapeless.json", """
            {"type":"othermod:tinted_shapeless","ingredients":["minecraft:paper","minecraft:redstone"],"result":{"id":"othermod:disk"}}""")
        file(mod, "othermod/recipe/a_gear_vanilla.json", """
            {"type":"minecraft:crafting_shapeless","ingredients":["minecraft:stick"],"result":{"id":"othermod:gear"}}""")
        file(mod, "othermod/recipe/b_gear_mod.json", """
            {"type":"othermod:fancy_shaped","key":{"#":"minecraft:iron_ingot"},"pattern":["##"],"result":{"id":"othermod:gear"}}""")
        file(mod, "othermod/recipe/big.json", """
            {"type":"othermod:mechanical_shaped","key":{"#":"minecraft:iron_ingot"},"pattern":["####","####","####","####"],"result":{"id":"othermod:big"}}""")
        val data = RecipeScanner.scan(listOf(mod))
        val turtle = data.crafting.getValue(id("computercraft:turtle_normal"))
        assertEquals(3, turtle.shaped!!.width)
        assertTrue(turtle.ingredients.any { id("computercraft:computer_normal") in it.accepted })
        assertEquals(2, data.crafting.getValue(id("othermod:disk")).ingredients.size)
        assertEquals(setOf(id("minecraft:stick")), data.crafting.getValue(id("othermod:gear")).ingredients.single().accepted)
        assertNull(data.crafting[id("othermod:big")])
    }

    @Test
    fun tracksUnhandledTypesParsesKeyedInputsSkips() {
        val mod = tmp.resolve("ae2/data")
        file(mod, "ae2/recipe/inscriber/silicon_print.json", """
            {"type":"ae2:inscriber","ingredients":{"middle":"#c:silicon","top":"ae2:silicon_press"},"mode":"inscribe","result":{"id":"ae2:printed_silicon"}}""")
        file(mod, "ae2/recipe/inscriber/silicon_press.json", """
            {"type":"ae2:inscriber","ingredients":{"middle":"minecraft:iron_block","top":"ae2:silicon_press"},"mode":"inscribe","result":{"id":"ae2:silicon_press"}}""")
        file(mod, "ae2/recipe/charger/charged.json", """
            {"type":"ae2:charger","ingredient":"ae2:certus_quartz_crystal","result":{"id":"ae2:charged_certus_quartz_crystal"}}""")
        file(mod, "c/tags/item/silicon.json", """{"values":["ae2:silicon"]}""")
        val bare = RecipeScanner.scan(listOf(mod))
        assertEquals(listOf("ae2:inscriber"), bare.unhandled[id("ae2:printed_silicon")])
        assertEquals(listOf("ae2:charger"), bare.unhandled[id("ae2:charged_certus_quartz_crystal")])
        assertTrue(bare.processes.isEmpty())

        val inscriber = MachineDef(id = "ae2:inscriber", blocks = listOf("ae2:inscriber"), recipeTypes = listOf("ae2:inscriber"))
        val data = RecipeScanner.scan(listOf(mod), machines = listOf(inscriber))
        val p = data.processes.getValue(id("ae2:printed_silicon")).single()
        assertEquals(setOf(setOf(id("ae2:silicon")), setOf(id("ae2:silicon_press"))), p.inputs.map { it.accepted }.toSet())
        assertNull(data.unhandled[id("ae2:printed_silicon")])
        assertNull(data.processes[id("ae2:silicon_press")])
        assertEquals(listOf("ae2:inscriber"), data.unhandled[id("ae2:silicon_press")])
        assertNull(bare.unhandled[id("minecraft:stick")])
        assertEquals(listOf("middle", "top"), p.inputs.map { it.role })

        val script = RecipeTypeParser { obj, _ ->
            if (obj.toString().contains("printed_silicon")) listOf(ProcessRecipe(id("ae2:printed_silicon"), 1, listOf(
                ProcessInput(setOf(id("ae2:silicon_press")), 1, "top", keep = true), ProcessInput(setOf(id("ae2:silicon")), 1, "middle")), "ae2:inscriber", "script"))
            else emptyList()
        }
        val withParser = RecipeScanner.scan(listOf(mod), parsers = mapOf("ae2:inscriber" to listOf(script)), machines = listOf(inscriber))
        val only = withParser.processes.getValue(id("ae2:printed_silicon")).single()
        assertEquals(listOf(true, false), only.inputs.map { it.keep })
    }
}
