package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.skills.GenericRecipeShape
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef
import org.mindcraftce.mindcraftUnleashed.client.skills.ProcessRecipe
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParsers
import org.mindcraftce.mindcraftUnleashed.client.skills.VanillaRecipes

// summarizes mod recipe files and checks draft parsers and machine files against them
object RecipeDataCheck {
    data class Recipe(val path: String, val json: JsonObject) {
        val type: String? get() = (json["type"] as? JsonPrimitive)?.contentOrNull?.let(RecipeTypeParsers::normalizeType)
    }

    fun handledByCore(type: String) = type.startsWith("minecraft:") || VanillaRecipes.craftingShape(type) != null

    fun samples(recipes: List<Recipe>, perType: Int = 2, maxChars: Int = 5_000): String {
        val byType = recipes
            .mapNotNull { r -> r.type?.takeIf { !handledByCore(it) }?.let { it to r } }
            .groupBy({ it.first }, { it.second })
        if (byType.isEmpty()) return "The mod has no recipe types beyond crafting and cooking."
        val out = StringBuilder("Recipe types in the mod's data that need a machine file or parser (real files; parse these fields, do not guess):\n")
        val sortedTypes = byType.entries.sortedWith(
            compareByDescending<Map.Entry<String, List<Recipe>>> { it.value.size }.thenBy { it.key }
        )
        for ((type, list) in sortedTypes) {
            val block = buildString {
                append("- $type x${list.size}. Fields: ").append(shape(list.map { it.json })).append('\n')
                list.sortedBy { it.path }.take(perType).forEach { append("  ${it.path}: ${it.json.toString().take(700)}\n") }
            }
            if (out.length + block.length > maxChars) {
                out.append("- ... more types (modSource(action=recipes) lists them)\n")
                break
            }
            out.append(block)
        }
        return out.toString()
    }

    fun shape(recipes: List<JsonObject>): String {
        val kinds = LinkedHashMap<String, MutableSet<String>>()
        val texts = LinkedHashMap<String, MutableSet<String>>()
        val seen = LinkedHashMap<String, Int>()
        fun walk(path: String, el: JsonElement, mark: MutableSet<String>) {
            when (el) {
                is JsonObject -> {
                    for ((k, v) in el.entries.sortedBy { it.key }) {
                        walk(if (path.isEmpty()) k else "$path.$k", v, mark)
                    }
                }
                is JsonArray -> el.forEach { walk("$path[]", it, mark) }
                is JsonPrimitive -> {
                    if (mark.add(path)) seen.merge(path, 1, Int::plus)
                    val k = when {
                        el.isString && el.content.startsWith("#") -> "#tag"
                        el.isString && ID.matches(el.content) -> "id"
                        el.isString -> {
                            texts.getOrPut(path) { sortedSetOf() } += el.content
                            "text"
                        }
                        el.booleanOrNull != null -> "boolean"
                        el.doubleOrNull != null -> "number"
                        else -> "null"
                    }
                    kinds.getOrPut(path) { sortedSetOf() } += k
                }
            }
        }
        recipes.forEach { walk("", it, HashSet()) }
        return kinds.entries.filter { it.key != "type" }.joinToString("; ") { (path, ks) ->
            val words = ks.map { k ->
                if (k == "text") texts[path]?.takeIf { it.size <= 4 }?.joinToString("|") { "\"$it\"" } ?: "text"
                else k
            }
            val countNote = seen[path]?.takeIf { it < recipes.size }?.let { " (in $it/${recipes.size})" } ?: ""
            "$path: ${words.joinToString("|")}$countNote"
        }
    }

    data class Result(val errors: List<String>, val summary: List<String>)

    fun check(
        label: String,
        type: String,
        recipes: List<Recipe>,
        parse: (JsonObject) -> List<ProcessRecipe>,
        machines: Map<String, MachineDef>,
        accepts: (MachineDef) -> Map<Int, Pair<String, String>>,
        itemExists: (Identifier) -> Boolean,
    ): Result {
        val ofType = recipes.filter { it.type == type }.sortedBy { it.path }
        if (ofType.isEmpty()) return Result(emptyList(), listOf("$label: the mod has no recipes of $type to check it on"))
        val errors = mutableListOf<String>()
        val parsed = ofType.map { it to runCatching { parse(it.json) }.getOrDefault(emptyList()) }
        val ok = parsed.count { it.second.isNotEmpty() }
        val failed = parsed.firstOrNull { it.second.isEmpty() }?.first
        if (ok * 2 < ofType.size && failed != null) {
            errors += "$label read ${if (ok == 0) "none" else "only $ok"} of the mod's ${ofType.size} $type recipes. One it read nothing from " +
                "(${failed.path}): ${failed.json.toString().take(600)}. Its fields: ${shape(ofType.map { it.json }).take(600)}"
        }
        val all = parsed.flatMap { (r, ps) -> ps.map { r to it } }
        all.filter { !itemExists(it.second.output) }.take(3).forEach { (r, p) ->
            errors += "$label makes ${p.output} from ${r.path}, which is not an item in the game"
        }
        // when recipes give inputs roles, parser and machine file both have to declare them
        val roles = GenericRecipeShape.inputRoles(ofType.first().json)
        val unknown = all.map { it.second.machine }.distinct().filter { it !in machines }
        if (unknown.isNotEmpty()) errors += "$label names the machine ${unknown.joinToString()}, which no machine file defines (machine ids are <mod>:<machine file name>)"
        for ((r, p) in all) {
            val m = machines[p.machine] ?: continue
            val named = p.inputs.mapNotNull { it.role }
            if (roles != null && named.isEmpty() && m.inputRoles == null) {
                errors += "$type recipes name where each input goes (${roles.joinToString()}), but $label's inputs carry no role and " +
                    "${m.id} has no inputRoles, so inputs go in by position and a recipe that leaves one out moves the rest into the " +
                    "wrong slot (${r.path}). Give each input its role and the machine file \"inputRoles\": {${roles.joinToString { "\"$it\": <menu slot>" }}}."
                break
            }
            val missing = named.filter { m.inputRoles?.containsKey(it) != true }.distinct()
            if (missing.isNotEmpty()) {
                errors += "$label gives inputs the roles ${missing.joinToString()}, which ${m.id} has no inputRoles for (it has ${m.inputRoles?.keys?.joinToString() ?: "none"})"
                break
            }
            val slotAccepts = accepts(m)
            val misfit = p.inputs.firstNotNullOfOrNull { input ->
                val slot = input.role?.let { m.inputRoles?.get(it) } ?: return@firstNotNullOfOrNull null
                val takes = complete(slotAccepts[slot]?.second) ?: return@firstNotNullOfOrNull null
                if (input.accepted.none { it.toString() in takes }) Triple(input, slot, takes) else null
            }
            if (misfit != null) {
                val (input, slot, takes) = misfit
                errors += "$label puts ${input.accepted.first()} (role ${input.role}) into slot $slot of ${m.id}, which research saw take only " +
                    "${takes.joinToString()} (${r.path})"
                break
            }
        }
        return Result(errors, listOf("$label: read $ok of ${ofType.size} $type recipes, ${all.map { it.second.output }.distinct().size} products"))
    }

    // exact item set when research recorded a full accepts list
    private fun complete(accepts: String?): Set<String>? {
        if (accepts == null || !accepts.startsWith("accepts ") || "..." in accepts || ':' !in accepts) return null
        return accepts.substringAfter(": ").split(", ").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    private val ID = Regex("""[a-z0-9_.-]+:[a-z0-9_/.-]+""")
}
