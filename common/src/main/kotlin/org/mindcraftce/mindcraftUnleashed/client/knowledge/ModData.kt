package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.RecipeDataCheck
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParsers
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.streams.asSequence

object ModData {
    private const val MAX = 80

    private fun roots(mod: String): List<Path>? = ModCode.source(mod)?.second

    fun langEntries(mod: String): Map<String, String> {
        val roots = roots(mod) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (root in roots) {
            val f = root.resolve("assets/$mod/lang/en_us.json")
            if (!Files.isRegularFile(f)) continue
            val obj = runCatching { LenientJson.parseToJsonElement(f.readText()) as? JsonObject }.getOrNull() ?: continue
            obj.forEach { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { out.putIfAbsent(k, it) } }
        }
        return out
    }

    fun lang(mod: String, query: String?): String {
        val all = langEntries(mod)
        if (all.isEmpty()) return "No English lang file in $mod."
        val q = query?.lowercase()?.trim().orEmpty()
        val hits = if (q.isEmpty()) all.entries.toList() else all.entries.filter { (k, v) -> q in k.lowercase() || q in v.lowercase() }
        val ranked = hits.sortedBy { (k, _) -> if (DESCRIPTIVE.any { it in k }) 0 else 1 }
        return "$mod: ${hits.size} of ${all.size} strings" + (if (q.isNotEmpty()) " matching '$q'" else "") + ":\n" +
            ranked.take(MAX).joinToString("\n") { (k, v) -> "  $k = ${v.take(200)}" } +
            (if (hits.size > MAX) "\n  ... ${hits.size - MAX} more (narrow with query)" else "")
    }

    private val DESCRIPTIVE = listOf("tooltip", "desc", "info", "message", "guide", "hint")

    fun registry(mod: String): String {
        val items = BuiltInRegistries.ITEM.keySet().filter { it.namespace == mod }.sortedBy { it.path }
        val blocks = BuiltInRegistries.BLOCK.keySet().filter { it.namespace == mod }.map { it.path }.toSet()
        val menus = BuiltInRegistries.MENU.keySet().filter { it.namespace == mod }.map { it.toString() }.sorted()
        val bes = BuiltInRegistries.BLOCK_ENTITY_TYPE.keySet().filter { it.namespace == mod }.map { it.path }.sorted()
        if (items.isEmpty() && blocks.isEmpty()) return "$mod registers no items or blocks."
        val lines = mutableListOf("$mod: ${items.size} item(s), ${blocks.size} block(s), ${menus.size} menu type(s), ${bes.size} block entity type(s)")
        if (menus.isNotEmpty()) lines += "menus: ${menus.joinToString()}"
        if (bes.isNotEmpty()) lines += "block entities: ${bes.joinToString()}"
        lines += "items (\"*\" also a block):"
        items.take(150).forEach { id ->
            val name = ItemNames.displayName(id).orEmpty()
            lines += "  $id${if (id.path in blocks) "*" else ""}  $name"
        }
        if (items.size > 150) lines += "  ... ${items.size - 150} more"
        return lines.joinToString("\n")
    }

    fun recipeFiles(mod: String): List<RecipeDataCheck.Recipe> {
        val roots = roots(mod) ?: return emptyList()
        val out = mutableListOf<RecipeDataCheck.Recipe>()
        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            Files.walk(data).use { s ->
                s.asSequence().filter { it.toString().endsWith(".json") && "/recipe/" in it.invariantSeparatorsPathString }.forEach { f ->
                    val obj = runCatching { LenientJson.parseToJsonElement(f.readText()) as? JsonObject }.getOrNull() ?: return@forEach
                    out += RecipeDataCheck.Recipe(root.relativize(f).invariantSeparatorsPathString, obj)
                }
            }
        }
        return out.sortedBy { it.path }
    }

    fun recipeTypes(mod: String): Map<String, Int> {
        val roots = roots(mod) ?: return emptyMap()
        val counts = LinkedHashMap<String, Int>()
        for (root in roots) {
            val data = root.resolve("data")
            if (!data.isDirectory()) continue
            Files.walk(data).use { s ->
                s.asSequence().filter { it.toString().endsWith(".json") && "/recipe/" in it.invariantSeparatorsPathString }.forEach { f ->
                    val type = runCatching { ((LenientJson.parseToJsonElement(f.readText()) as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull }.getOrNull()
                    if (type != null) counts.merge(RecipeTypeParsers.normalizeType(type), 1, Int::plus)
                }
            }
        }
        return counts
    }

    fun recipes(mod: String): String {
        val counts = recipeTypes(mod)
        if (counts.isEmpty()) return "$mod ships no recipes."
        return "$mod recipe types:\n" + counts.entries.sortedByDescending { it.value }.joinToString("\n") { (type, n) ->
            val runs = when {
                type.startsWith("minecraft:") -> "vanilla"
                RecipeTypeParsers.forType(type).isNotEmpty() -> "a machine file or parser runs it"
                else -> "NOTHING runs it (needs a machine file with recipeTypes or a parser)"
            }
            "  $type x$n: $runs"
        }
    }
}
