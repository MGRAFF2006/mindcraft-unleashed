package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.name

// keep = true for catalysts/molds that aren't used up
data class ProcessInput(val accepted: Set<Identifier>, val count: Int, val role: String? = null, val keep: Boolean = false)

data class ProcessRecipe(
    val output: Identifier,
    val count: Int,
    val inputs: List<ProcessInput>,
    val machine: String,
    val source: String,
    // hand written in a machine file (ranks as explicit provider) not imported from a recipe type
    val explicit: Boolean = false
)

data class CookRecipe(val output: Identifier, val count: Int, val input: Set<Identifier>, val type: String)

fun interface RecipeTypeParser {
    fun parse(recipe: JsonObject, tags: (String) -> List<String>): List<ProcessRecipe>
}

object RecipeTypeParsers {
    private class Entry(val type: String, val owner: String, val parser: RecipeTypeParser)
    private val entries = CopyOnWriteArrayList<Entry>()

    fun register(type: String, owner: String, parser: RecipeTypeParser) {
        entries.add(Entry(normalizeType(type), owner, parser))
    }

    fun unregisterOwner(owner: String) {
        entries.removeIf { it.owner == owner }
    }

    fun forType(type: String): List<RecipeTypeParser> = normalizeType(type).let { t -> entries.filter { it.type == t }.map { it.parser } }

    fun snapshot(): Map<String, List<RecipeTypeParser>> = entries.groupBy({ it.type }, { it.parser })

    fun normalizeType(type: String) = if (type.contains(':')) type else "minecraft:$type"
}

class RecipeData(
    val crafting: Map<Identifier, CraftPlanner.Recipe>,
    val cooking: Map<Identifier, List<CookRecipe>>,
    val processes: Map<Identifier, List<ProcessRecipe>>,
    private val rawTags: Map<String, List<String>>,
    // non crafting recipe types with no machine or parser, by output
    val unhandled: Map<Identifier, List<String>> = emptyMap(),
) {
    val tags = VanillaRecipes.TagResolver(rawTags)

    private val tagsByItem: Map<Identifier, Set<Identifier>> by lazy {
        val out = HashMap<Identifier, MutableSet<Identifier>>()
        for (tag in rawTags.keys) {
            val tagId = Identifier.tryParse(tag) ?: continue
            for (item in tags.resolve(tag)) Identifier.tryParse(item)?.let { out.getOrPut(it) { HashSet() }.add(tagId) }
        }
        out
    }

    fun tagsOf(item: Identifier): Set<Identifier> = tagsByItem[item].orEmpty()

    companion object {
        val EMPTY = RecipeData(emptyMap(), emptyMap(), emptyMap(), emptyMap())
    }
}

// scans data/<namespace>/{recipe,recipes,tags/item} in dataRoots (earlier roots win)
object RecipeScanner {
    private val COOKING_TYPES = listOf("minecraft:smelting", "minecraft:blasting", "minecraft:smoking")

    fun scan(
        dataRoots: List<Path>,
        parsers: Map<String, List<RecipeTypeParser>> = emptyMap(),
        machines: List<MachineDef> = emptyList(),
        isModLoaded: (String) -> Boolean = { true },
    ): RecipeData {
        val rawTags = LinkedHashMap<String, MutableList<String>>()
        for (root in dataRoots) {
            forEachNamespace(root) { ns, nsDir ->
                forEachJson(nsDir.resolve("tags/item")) { rel, obj ->
                    val name = "$ns:$rel"
                    if (obj["replace"] == JsonPrimitive(true)) rawTags[name] = mutableListOf()
                    rawTags.getOrPut(name) { mutableListOf() } += VanillaRecipes.parseTagEntries(obj)
                }
            }
        }
        val tags = VanillaRecipes.TagResolver(rawTags)
        val resolveTag: (String) -> List<String> = { tags.resolve(it) }

        val machineParsers = HashMap<String, MutableList<RecipeTypeParser>>()
        parsers.forEach { (type, list) -> machineParsers.getOrPut(type) { mutableListOf() } += list }
        // script parsers override GenericRecipeShape for the same type
        for (m in machines) {
            for (type in m.recipeTypes.map(RecipeTypeParsers::normalizeType)) {
                if (parsers[type].isNullOrEmpty()) {
                    machineParsers.getOrPut(type) { mutableListOf() } += GenericRecipeShape.parserFor(m.id)
                }
            }
        }

        val crafting = HashMap<Identifier, CraftPlanner.Recipe>()
        val modCrafting = LinkedHashMap<Identifier, CraftPlanner.Recipe>()
        val canonical = HashSet<Identifier>()
        val cooking = HashMap<Identifier, MutableList<CookRecipe>>()
        val processes = LinkedHashMap<Identifier, MutableList<ProcessRecipe>>()
        val unhandled = LinkedHashMap<Identifier, MutableList<String>>()

        for (root in dataRoots) {
            forEachNamespace(root) { ns, nsDir ->
                for (dirName in listOf("recipe", "recipes")) {
                    forEachJson(nsDir.resolve(dirName)) { rel, obj ->
                        if (!RecipeConditions.allow(obj, isModLoaded)) return@forEachJson
                        val type = obj.str("type")?.let(RecipeTypeParsers::normalizeType) ?: return@forEachJson
                        when {
                            type == "minecraft:crafting_shaped" || type == "minecraft:crafting_shapeless" -> {
                                val (out, recipe) = runCatching { VanillaRecipes.parseRecipe(obj, resolveTag) }.getOrNull() ?: return@forEachJson
                                // recipe file named after its output wins (stick over stick_from_bamboo_item)
                                val isCanonical = ns == out.namespace && rel.substringAfterLast('/') == out.path
                                if (!crafting.containsKey(out) || (isCanonical && out !in canonical)) {
                                    crafting[out] = recipe
                                    if (isCanonical) canonical += out
                                }
                            }
                            // modded crafting serializers only as fallback when there's no vanilla recipe
                            VanillaRecipes.craftingShape(type) != null -> {
                                val (out, recipe) = runCatching { VanillaRecipes.parseRecipe(obj, resolveTag) }.getOrNull() ?: return@forEachJson
                                if (recipe.shaped.let { it == null || it.width <= 3 && it.height <= 3 }) modCrafting.putIfAbsent(out, recipe)
                            }
                            type in COOKING_TYPES -> parseCooking(obj, type, resolveTag)?.let { cooking.getOrPut(it.output) { mutableListOf() } += it }
                        }
                        var parsedAny = false
                        machineParsers[type]?.forEach { parser ->
                            val parsed = runCatching { parser.parse(obj, resolveTag) }.getOrNull().orEmpty()
                            for (p in parsed) processes.getOrPut(p.output) { mutableListOf() } += p.copy(source = p.source.ifBlank { "$type ($ns:$rel)" })
                            if (parsed.isNotEmpty()) parsedAny = true
                        }
                        if (!parsedAny && !type.startsWith("minecraft:crafting_") && VanillaRecipes.craftingShape(type) == null && type !in COOKING_TYPES) {
                            GenericRecipeShape.output(obj)?.let { (out, _) -> unhandled.getOrPut(out) { mutableListOf() }.let { if (type !in it) it += type } }
                        }
                    }
                }
            }
        }

        modCrafting.forEach { (out, recipe) -> crafting.putIfAbsent(out, recipe) }

        for (m in machines) {
            for (r in m.recipes) {
                val out = Identifier.tryParse(r.output) ?: continue
                val inputs = r.inputs.mapNotNull { input ->
                    val accepted = (input.item?.let { listOf(it) } ?: input.tag?.let { resolveTag(it.removePrefix("#")) }.orEmpty())
                        .mapNotNull(Identifier::tryParse).toCollection(LinkedHashSet())
                    if (accepted.isEmpty()) null else ProcessInput(accepted, input.count)
                }
                if (inputs.size != r.inputs.size) continue
                // hand written machine recipes go before parsed ones
                processes.getOrPut(out) { mutableListOf() }.add(0, ProcessRecipe(out, r.count, inputs, m.id, "machine ${m.id}", explicit = true))
            }
        }
        return RecipeData(crafting, cooking, processes, rawTags, unhandled)
    }

    fun parseCooking(obj: JsonObject, type: String, resolveTag: (String) -> List<String>): CookRecipe? {
        val input = GenericRecipeShape.ingredient(obj["ingredient"] ?: return null, resolveTag)?.first ?: return null
        val (out, count) = GenericRecipeShape.result(obj["result"] ?: return null) ?: return null
        return CookRecipe(out, count, input, type)
    }

    private fun forEachNamespace(dataRoot: Path, block: (String, Path) -> Unit) {
        if (!dataRoot.isDirectory()) return
        Files.list(dataRoot).use { s -> s.filter { it.isDirectory() }.sorted().forEach { block(it.name.trimEnd('/'), it) } }
    }

    private fun forEachJson(dir: Path, block: (String, JsonObject) -> Unit) {
        if (!dir.isDirectory()) return
        val files = Files.walk(dir).use { s -> s.filter { it.extension == "json" && !it.isDirectory() }.sorted().toList() }
        for (file in files) {
            val obj = runCatching { LenientJson.parseToJsonElement(Files.readString(file)).jsonObject }.getOrNull() ?: continue
            val rel = dir.relativize(file).invariantSeparatorsPathString.removeSuffix(".json")
            block(rel, obj)
        }
    }
}

object GenericRecipeShape {
    private val INPUT_KEYS = listOf("ingredients", "ingredient", "inputs", "input")
    private val OUTPUT_KEYS = listOf("results", "result", "outputs", "output")
    private val INGREDIENT_KEYS = setOf("item", "id", "tag", "items", "ingredient", "fluid", "fluidTag", "count", "amount")

    fun parserFor(machine: String) = RecipeTypeParser { obj, tags -> parse(obj, machine, tags)?.let(::listOf).orEmpty() }

    fun parse(obj: JsonObject, machine: String, tags: (String) -> List<String>): ProcessRecipe? {
        val inputEl = INPUT_KEYS.firstNotNullOfOrNull { obj[it] } ?: return null
        // object keyed inputs ({"top": ..., "middle": ..., "bottom": ...}) keep the keys as slot roles
        val entries: List<Pair<String?, JsonElement>> = when {
            inputEl is JsonArray -> inputEl.map { null to it }
            inputEl is JsonObject && inputEl.keys.none { it in INGREDIENT_KEYS } ->
                inputEl.entries.sortedBy { it.key }.map { it.key to it.value }
            else -> listOf(null to inputEl)
        }
        val inputs = mutableListOf<ProcessInput>()
        for ((role, entry) in entries) {
            // skip recipes with fluid inputs, can't insert fluids through item slots
            if (entry is JsonObject && (entry.containsKey("fluid") || entry.containsKey("fluidTag"))) return null
            val (accepted, count) = ingredient(entry, tags) ?: return null
            val same = inputs.indexOfFirst { role == null && it.role == null && it.accepted == accepted }
            if (same >= 0) inputs[same] = inputs[same].copy(count = inputs[same].count + count) else inputs += ProcessInput(accepted, count, role)
        }
        if (inputs.isEmpty()) return null
        val (out, count) = output(obj) ?: return null
        // skip self-duplicating recipes (copying a press) that can't make the first one
        if (inputs.any { out in it.accepted }) return null
        val type = obj.str("type").orEmpty()
        return ProcessRecipe(out, count, inputs, machine, type)
    }

    fun inputRoles(obj: JsonObject): List<String>? {
        val inputEl = INPUT_KEYS.firstNotNullOfOrNull { obj[it] } as? JsonObject ?: return null
        return inputEl.keys.takeIf { keys -> keys.none { it in INGREDIENT_KEYS } }?.sorted()
    }

    fun output(obj: JsonObject): Pair<Identifier, Int>? {
        val outEl = OUTPUT_KEYS.firstNotNullOfOrNull { obj[it] } ?: return null
        return result(if (outEl is JsonArray) outEl.firstOrNull() ?: return null else outEl)
    }

    fun ingredient(el: JsonElement, tags: (String) -> List<String>): Pair<Set<Identifier>, Int>? {
        val count: Int
        val names: List<String> = when (el) {
            is JsonArray -> {
                count = 1
                el.flatMap { ingredient(it, tags)?.first?.map(Identifier::toString).orEmpty() }
            }
            is JsonObject -> {
                count = el.int("count") ?: el.int("amount") ?: 1
                el.obj("ingredient")?.let { return ingredient(it, tags)?.let { r -> r.first to count } }
                (el.str("item") ?: el.str("id"))?.let { listOf(it) }
                    ?: el.str("tag")?.let { tags(it.removePrefix("#")) }
                    ?: el.arr("items")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?: emptyList()
            }
            is JsonPrimitive -> {
                count = 1
                val s = el.contentOrNull ?: return null
                if (s.startsWith("#")) tags(s.removePrefix("#")) else listOf(s)
            }
        }
        val ids = names.mapNotNull(Identifier::tryParse).toCollection(LinkedHashSet())
        return if (ids.isEmpty()) null else ids to count
    }

    fun result(el: JsonElement): Pair<Identifier, Int>? = when (el) {
        is JsonPrimitive -> el.contentOrNull?.let(Identifier::tryParse)?.let { it to 1 }
        is JsonObject -> (el.str("id") ?: el.str("item"))?.let(Identifier::tryParse)?.let { it to (el.int("count") ?: el.int("amount") ?: 1) }
        else -> null
    }
}

// mod recipe load conditions, unknown types pass
object RecipeConditions {
    fun allow(obj: JsonObject, isModLoaded: (String) -> Boolean): Boolean {
        val conditions = listOfNotNull(obj.arr("neoforge:conditions"), obj.arr("fabric:load_conditions"), obj.arr("conditions"))
        return conditions.all { list -> list.all { (it as? JsonObject)?.let { c -> holds(c, isModLoaded) } ?: true } }
    }

    private fun holds(c: JsonObject, isModLoaded: (String) -> Boolean): Boolean {
        val type = c.str("type") ?: c.str("condition") ?: return true
        fun mods() = listOfNotNull(c.str("modid")) + c.arr("values")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return when (type.substringAfter(':')) {
            "mod_loaded", "all_mods_loaded" -> mods().all(isModLoaded)
            "any_mods_loaded" -> mods().any(isModLoaded)
            "not" -> c.obj("value")?.let { !holds(it, isModLoaded) } ?: true
            "and" -> c.arr("values")?.all { (it as? JsonObject)?.let { v -> holds(v, isModLoaded) } ?: true } ?: true
            "or" -> c.arr("values")?.any { (it as? JsonObject)?.let { v -> holds(v, isModLoaded) } ?: true } ?: true
            else -> true
        }
    }
}

object RecipeIndex {
    private val logger = LoggerFactory.getLogger("MindcraftRecipes")
    @Volatile private var cached: RecipeData? = null
    private val generation = AtomicInteger()

    fun data(): RecipeData {
        cached?.let { return it }
        synchronized(this) {
            while (true) {
                cached?.let { return it }
                val gen = generation.get()
                val built = runCatching { load() }.getOrElse { e ->
                    logger.warn("Could not index recipe JSONs; the planner falls back to the recipe book", e)
                    RecipeData.EMPTY
                }
                // retry if packs reloaded mid scan so new machines/parsers aren't missed
                if (gen != generation.get()) continue
                logger.info("Recipe index: ${built.crafting.size} craftable, ${built.cooking.size} cookable, ${built.processes.size} machine-made items")
                cached = built
                return built
            }
        }
    }

    fun index(): Map<Identifier, CraftPlanner.Recipe> = data().crafting

    fun warm() {
        data()
    }

    fun invalidate() {
        generation.incrementAndGet()
        cached = null
    }

    private fun load(): RecipeData {
        val platform = Platform.INSTANCE
        val vanilla = platform.findVanillaDataRoot()?.parent
        if (vanilla == null) logger.warn("Vanilla data files not found (no 'minecraft' container path)")
        val roots = listOfNotNull(vanilla) + platform.modDataRoots()
        return RecipeScanner.scan(roots, RecipeTypeParsers.snapshot(), Machines.all(), platform::isModLoaded)
    }
}
