package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import net.minecraft.resources.Identifier

object VanillaRecipes {
    fun parseTagEntries(tag: JsonObject): List<String> =
        tag.arr("values")?.mapNotNull { el -> if (el is JsonObject) el.str("id") else el.jsonPrimitive.contentOrNull }.orEmpty()

    class TagResolver(private val raw: Map<String, List<String>>) {
        private val resolved = HashMap<String, List<String>>()

        fun resolve(tag: String, seen: MutableSet<String> = mutableSetOf()): List<String> {
            val name = if (tag.contains(':')) tag else "minecraft:$tag"
            resolved[name]?.let { return it }
            if (!seen.add(name)) return emptyList()
            val items = (raw[name] ?: emptyList()).flatMap { entry ->
                if (entry.startsWith("#")) resolve(entry.removePrefix("#"), seen)
                else listOf(entry)
            }.distinct()
            resolved[name] = items
            return items
        }
    }

    fun craftingShape(type: String): String? {
        val path = type.substringAfter(':')
        return when {
            type == "minecraft:crafting_shaped" || path == "crafting_shaped" && ':' !in type -> "crafting_shaped"
            type == "minecraft:crafting_shapeless" || path == "crafting_shapeless" && ':' !in type -> "crafting_shapeless"
            ':' in type && !type.startsWith("minecraft:") && path.endsWith("_shaped") -> "crafting_shaped"
            ':' in type && !type.startsWith("minecraft:") && path.endsWith("_shapeless") -> "crafting_shapeless"
            else -> null
        }
    }

    // 1.21.2+ string ingredients and the old object form
    fun parseRecipe(
        recipe: JsonObject,
        resolveTag: (String) -> List<String>
    ): Pair<Identifier, CraftPlanner.Recipe>? {
        val type = recipe.str("type")?.let(::craftingShape) ?: return null
        var shaped: CraftPlanner.Shaped? = null
        val slots: List<LinkedHashSet<Identifier>> = when (type) {
            "crafting_shaped" -> {
                val key = recipe.obj("key") ?: return null
                val pattern = recipe.arr("pattern")?.map { it.jsonPrimitive.content } ?: return null
                val height = pattern.size
                val width = pattern.maxOfOrNull { it.length }?.coerceAtLeast(1) ?: return null
                val cells = ArrayList<Set<Identifier>?>(width * height)
                val flat = ArrayList<LinkedHashSet<Identifier>>()
                for (row in pattern) {
                    for (col in 0 until width) {
                        val c = if (col < row.length) row[col] else ' '
                        val accepted = if (c == ' ') null
                            else key[c.toString()]?.let { parseIngredient(it, resolveTag) }
                        cells.add(accepted)
                        if (accepted != null) flat.add(accepted)
                    }
                }
                shaped = CraftPlanner.Shaped(width, height, cells)
                flat
            }
            "crafting_shapeless" ->
                recipe.arr("ingredients")?.mapNotNull { parseIngredient(it, resolveTag) } ?: return null
            else -> return null
        }
        if (slots.isEmpty()) return null

        val result = recipe.obj("result") ?: return null
        val outId = result.str("id") ?: result.str("item") ?: return null
        return Identifier.parse(outId) to CraftPlanner.Recipe(result.int("count") ?: 1, groupIngredients(slots), shaped)
    }

    private fun parseIngredient(
        el: JsonElement,
        resolveTag: (String) -> List<String>
    ): LinkedHashSet<Identifier>? {
        val items: List<String> = when (el) {
            is JsonArray -> el.flatMap { inner -> ingredientStrings(inner, resolveTag) }
            else -> ingredientStrings(el, resolveTag)
        }
        return items.map { Identifier.parse(it) }.toCollection(LinkedHashSet()).takeIf { it.isNotEmpty() }
    }

    private fun ingredientStrings(el: JsonElement, resolveTag: (String) -> List<String>): List<String> =
        when {
            el is JsonObject -> el.str("item")?.let { listOf(it) } ?: el.str("tag")?.let { resolveTag(it) } ?: emptyList()
            else -> el.jsonPrimitive.contentOrNull?.let { s ->
                if (s.startsWith("#")) resolveTag(s.removePrefix("#")) else listOf(s)
            } ?: emptyList()
        }
}
