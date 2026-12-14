package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VanillaRecipesParseTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parse(text: String, tags: Map<String, List<String>> = emptyMap()) =
        VanillaRecipes.parseRecipe(json.parseToJsonElement(text).jsonObject) { tag ->
            VanillaRecipes.TagResolver(tags).resolve(tag)
        }

    @Test
    fun shapedRecipeWithTag() {
        val parsed = parse(
            """
            {
              "type": "minecraft:crafting_shaped",
              "key": { "X": "minecraft:diamond", "#": "#minecraft:sticks" },
              "pattern": ["XXX", " # ", " # "],
              "result": { "count": 1, "id": "minecraft:diamond_pickaxe" }
            }
            """,
            tags = mapOf("minecraft:sticks" to listOf("minecraft:stick"))
        )
        assertNotNull(parsed)
        val (out, recipe) = parsed!!
        assertEquals("diamond_pickaxe", out.path)
        assertEquals(1, recipe.outputCount)
        assertEquals(2, recipe.ingredients.size)
        val diamond = recipe.ingredients.first { Identifier.fromNamespaceAndPath("minecraft", "diamond") in it.accepted }
        val stick = recipe.ingredients.first { Identifier.fromNamespaceAndPath("minecraft", "stick") in it.accepted }
        assertEquals(3, diamond.perCraft)
        assertEquals(2, stick.perCraft)
    }

    @Test
    fun shapedRecipeCapturesGridLayout() {
        val parsed = parse(
            """
            {
              "type": "minecraft:crafting_shaped",
              "key": { "X": "minecraft:diamond", "#": "#minecraft:sticks" },
              "pattern": ["XXX", " # ", " # "],
              "result": { "count": 1, "id": "minecraft:diamond_pickaxe" }
            }
            """,
            tags = mapOf("minecraft:sticks" to listOf("minecraft:stick"))
        )
        val shaped = parsed!!.second.shaped
        assertNotNull(shaped)
        assertEquals(3, shaped!!.width)
        assertEquals(3, shaped.height)
        assertEquals(Identifier.fromNamespaceAndPath("minecraft", "diamond"), shaped.cells[0]!!.first())
        assertNull(shaped.cells[3])
        assertEquals(Identifier.fromNamespaceAndPath("minecraft", "stick"), shaped.cells[4]!!.first())
        assertEquals(Identifier.fromNamespaceAndPath("minecraft", "stick"), shaped.cells[7]!!.first())
    }

    @Test
    fun shapelessRecipeHasNoShapedLayout() {
        val parsed = parse(
            """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": ["minecraft:oak_planks", "minecraft:oak_planks"],
              "result": { "count": 4, "id": "minecraft:stick" }
            }
            """
        )
        assertNull(parsed!!.second.shaped)
    }

    @Test
    fun shapelessRecipeWithArrayIngredientKeeps() {
        val parsed = parse(
            """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": [["minecraft:oak_log", "minecraft:birch_log"]],
              "result": { "count": 4, "id": "minecraft:oak_planks" }
            }
            """
        )
        assertNotNull(parsed)
        val (out, recipe) = parsed!!
        assertEquals("oak_planks", out.path)
        assertEquals(4, recipe.outputCount)
        val accepted = recipe.ingredients.single().accepted.map { it.path }
        assertEquals(listOf("oak_log", "birch_log"), accepted)
    }

    @Test
    fun legacyObjectFormIngredients() {
        val parsed = parse(
            """
            {
              "type": "minecraft:crafting_shapeless",
              "ingredients": [{ "item": "minecraft:wheat" }, { "tag": "minecraft:eggs" }],
              "result": { "item": "minecraft:cake", "count": 1 }
            }
            """,
            tags = mapOf("minecraft:eggs" to listOf("minecraft:egg"))
        )
        assertNotNull(parsed)
        val (out, recipe) = parsed!!
        assertEquals("cake", out.path)
        assertEquals(2, recipe.ingredients.size)
    }

    @Test
    fun nonCraftingRecipeTypesAreSkipped() {
        val parsed = parse(
            """
            {
              "type": "minecraft:smelting",
              "ingredient": "minecraft:raw_iron",
              "result": { "id": "minecraft:iron_ingot" }
            }
            """
        )
        assertNull(parsed)
    }

    @Test
    fun nestedTagsResolveThroughToItems() {
        val resolver = VanillaRecipes.TagResolver(
            mapOf(
                "minecraft:logs" to listOf("#minecraft:oak_logs", "minecraft:birch_log"),
                "minecraft:oak_logs" to listOf("minecraft:oak_log", "#minecraft:logs")
            )
        )
        assertEquals(listOf("minecraft:oak_log", "minecraft:birch_log"), resolver.resolve("minecraft:logs"))
    }
}
