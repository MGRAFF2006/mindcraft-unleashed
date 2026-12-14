package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Card
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModData
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.RecipeDataCheck
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.skills.Machines
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParsers
import java.nio.file.Files

@Serializable
data class CoverageEntry(
    val id: String,
    val kind: String,
    val why: String,
    val systems: List<String> = emptyList(),
    val state: String = PENDING,
    val by: String? = null,
    val evidence: List<String> = emptyList(),
    val updated: Long = 0,
) {
    companion object {
        const val PENDING = "pending"
        const val COVERED = "covered"
        const val NOT_NEEDED = "not needed"
        const val PARKED = "parked"
        val STATES = listOf(PENDING, COVERED, NOT_NEEDED, PARKED)
    }
}

@Serializable
data class CoverageList(val mod: String = "", val version: String = "", val entries: List<CoverageEntry> = emptyList()) {
    fun count(state: String) = entries.count { it.state == state }
    val done: Boolean get() = entries.isNotEmpty() && entries.none { it.state == CoverageEntry.PENDING }

    fun summary(maxChars: Int = 3_000): String = buildString {
        append("Coverage of $mod $version: ${entries.size} entries: ")
        append(CoverageEntry.STATES.joinToString { "${count(it)} $it" }).append('\n')
        val pending = entries.filter { it.state == CoverageEntry.PENDING }
        val byKind = pending.groupBy { it.kind }
        for (kind in KINDS) {
            val list = byKind[kind] ?: continue
            append("Pending ${kind}s (${list.size}): ")
            val grouped = list.groupBy { it.systems.firstOrNull() }
            append(grouped.entries.sortedWith(compareByDescending<Map.Entry<String?, List<CoverageEntry>>> { it.value.size }.thenBy { it.key == null }.thenBy { it.key ?: "" })
                .joinToString("; ") { (sys, es) ->
                    (sys?.let { "${it.substringAfterLast('.')}: " } ?: "") + es.take(6).joinToString { it.id.substringAfter(':') } + if (es.size > 6) ", ... (${es.size})" else ""
                }).append('\n')
        }
    }.let { if (it.length > maxChars) it.take(maxChars) + "\n..." else it }

    companion object {
        val KINDS = listOf("system", "block", "item", "recipeType", "cross")
    }
}

object Coverage {
    private fun store(mod: String, version: String) =
        LockedJson("deep/${Library.safe(mod)}/${Library.safe(version)}/coverage.json", CoverageList.serializer()) { CoverageList(mod, version) }

    fun read(mod: String, version: String): CoverageList = store(mod, version).read()

    fun entries(cards: List<Card>, map: ModMap?, recipeTypes: Map<String, Int>): List<CoverageEntry> {
        val systemsOf = HashMap<String, MutableList<String>>()
        val beToBlock = map?.blocks?.mapNotNull { b -> b.blockEntity?.let { it to b.id } }?.toMap().orEmpty()
        map?.systems?.forEach { s -> s.members.forEach { m ->
            val id = if (m.startsWith("be:")) beToBlock[m.removePrefix("be:")] ?: m.removePrefix("be:") else m
            systemsOf.getOrPut(id) { mutableListOf() } += s.cls
        } }
        val size = map?.systems?.associate { it.cls to it.members.size }.orEmpty()
        val out = mutableListOf<CoverageEntry>()
        map?.systems?.forEach { s ->
            out += CoverageEntry("system:${s.cls}", "system", "${s.kind} shared by ${s.members.size}" + (s.also.takeIf { it.isNotEmpty() }?.let { "; is ${it.joinToString()}" } ?: ""))
        }
        for (c in cards.sortedBy { it.id }) {
            val f = c.facts
            val why = mutableListOf<String>()
            if (c.kind == "block") {
                f["observed.screen"]?.takeIf { it.startsWith("Menu ") }?.let { why += "opens menu " + it.removePrefix("Menu ").substringBefore(',').substringBefore(" \"") }
                f["observed.blockEntity"]?.let { why += "block entity $it" }
                f["blockActions"]?.let { why += "code: $it" }
            } else {
                listOf("observed.use" to "use", "observed.useOn" to "use on a block").forEach { (k, label) ->
                    f[k]?.removePrefix("on stone: ")?.takeIf { NOTHING !in it && "could not be given" !in it }?.let { why += "$label: ${it.take(120)}" }
                }
                if (why.isEmpty()) f["actions"]?.let { why += "code: $it (showed nothing alone)" }
            }
            if (why.isEmpty()) continue
            // most specific system (fewest members) first so grouping uses it as the main key
            out += CoverageEntry("${c.kind}:${c.id}", c.kind, why.joinToString("; "),
                systemsOf[c.id].orEmpty().distinct().sortedWith(compareBy({ size[it] ?: 0 }, { it })))
        }
        recipeTypes.entries.sortedBy { it.key }.forEach { (t, n) -> out += CoverageEntry("recipeType:$t", "recipeType", "$n recipe(s) of a type nothing in core reads") }
        return out
    }

    fun merge(old: List<CoverageEntry>, fresh: List<CoverageEntry>): List<CoverageEntry> {
        val before = old.associateBy { it.id }
        return fresh.map { n ->
            val o = before[n.id] ?: return@map n
            if (o.why != n.why && o.state == CoverageEntry.COVERED) n.copy(evidence = o.evidence + "changed: ${o.why} -> ${n.why}")
            else n.copy(state = o.state, by = o.by, evidence = o.evidence, updated = o.updated)
        }
    }

    fun select(entries: List<CoverageEntry>, selector: String): Set<String> {
        val s = selector.trim()
        if (s.startsWith("system:")) {
            val cls = s.removePrefix("system:")
            return entries.filter { it.id == s || cls in it.systems }.map { it.id }.toSet()
        }
        if (s.endsWith("*")) return entries.filter { it.id.startsWith(s.dropLast(1)) }.map { it.id }.toSet()
        return entries.filter { it.id == s }.map { it.id }.toSet()
    }

    fun mark(mod: String, version: String, selector: String, state: String, by: String?, evidence: String? = null,
             now: Long = System.currentTimeMillis()): Set<String> {
        require(state in CoverageEntry.STATES) { "state must be one of ${CoverageEntry.STATES}" }
        require(state == CoverageEntry.PENDING || !by.isNullOrBlank()) { "say which tool covers it, or why no tool is needed or it is parked" }
        return store(mod, version).modify { list ->
            // group selectors (system/prefix) only touch pending entries, exact ids always overwrite
            val exact = selector.trim()
            val ids = select(list.entries, selector).filter { id -> id == exact || list.entries.first { it.id == id }.state == CoverageEntry.PENDING }.toSet()
            list.copy(entries = list.entries.map { e ->
                if (e.id !in ids) e else e.copy(state = state, by = by, updated = now,
                    evidence = (e.evidence + listOfNotNull(evidence?.take(300))).takeLast(MAX_EVIDENCE))
            }) to ids
        }
    }

    fun update(mod: String, version: String, fresh: List<CoverageEntry>): CoverageList =
        store(mod, version).modify { list -> list.copy(mod = mod, version = version, entries = merge(list.entries, fresh)).let { it to it } }

    fun markFromPacks(entries: List<CoverageEntry>, machines: List<Triple<String, List<String>, List<String>>>, parsed: Set<String>): List<CoverageEntry> =
        entries.map { e ->
            if (e.state != CoverageEntry.PENDING) return@map e
            val by = when (e.kind) {
                "block" -> machines.firstOrNull { e.id.removePrefix("block:") in it.second }?.first
                "recipeType" -> e.id.removePrefix("recipeType:").let { t -> machines.firstOrNull { t in it.third }?.first ?: if (t in parsed) "a pack parser" else null }
                else -> null
            } ?: return@map e
            e.copy(state = CoverageEntry.COVERED, by = by, evidence = e.evidence + "a pack file names it")
        }

    class Other(val mod: String, val apis: Set<String>, val recipes: List<String>)

    fun crossEntries(mod: String, apis: Set<String>, recipes: List<String>, others: List<Other>): List<CoverageEntry> {
        val out = mutableListOf<CoverageEntry>()
        for (o in others.sortedBy { it.mod }) {
            if (o.mod == mod) continue
            val shared = apis.intersect(o.apis)
            for ((topic, words) in TOPICS) {
                val both = shared.filter { api -> words.any { it in api.lowercase() } }.sorted()
                if (both.isNotEmpty()) out += CoverageEntry("cross:${o.mod}:$topic", "cross",
                    "$mod and ${o.mod} both use ${both.joinToString()}: $topic can pass between their blocks")
            }
            val mine = refs(recipes, o.mod)
            val theirs = refs(o.recipes, mod)
            if (mine.isNotEmpty() || theirs.isNotEmpty()) out += CoverageEntry("cross:${o.mod}:recipes", "cross", listOfNotNull(
                mine.takeIf { it.isNotEmpty() }?.let { "$mod's recipes use ${o.mod}'s ${it.take(5).joinToString()}${if (it.size > 5) ", ... (${it.size})" else ""}" },
                theirs.takeIf { it.isNotEmpty() }?.let { "${o.mod}'s recipes use $mod's ${it.take(5).joinToString()}${if (it.size > 5) ", ... (${it.size})" else ""}" },
            ).joinToString("; "))
        }
        return out
    }

    fun refs(recipes: List<String>, ns: String): List<String> {
        val re = Regex("\"#?(" + Regex.escape(ns) + ":[a-z0-9_/.-]+)\"")
        return recipes.flatMap { text -> re.findAll(text).map { it.groupValues[1] } }.distinct().sorted()
    }

    private val TOPICS = listOf("items" to listOf("item", "transfer"), "fluids" to listOf("fluid", "transfer"), "energy" to listOf("energy"))

    fun refresh(mod: String, crossMod: Boolean = false): CoverageList? {
        val version = QuickResearch.version(mod) ?: return null
        val cards = SkillStore.cards(mod, version)
        if (cards.isEmpty()) return null
        val types = ModData.recipeTypes(mod).filterKeys { !RecipeDataCheck.handledByCore(it) }
        val map = ModMap.stored(mod, version)
        val cross = if (!crossMod) emptyList() else runCatching {
            val others = QuickResearch.contentMods().filter { it != mod }.mapNotNull { other ->
                val v = QuickResearch.version(other) ?: return@mapNotNull null
                if (DeepRun.read(other, v).phase !in ENDED) return@mapNotNull null
                Other(other, ModMap.stored(other, v)?.apis?.map { it.name }.orEmpty().toSet(), ModData.recipeFiles(other).map { it.json.toString() })
            }
            if (others.isEmpty()) emptyList()
            else crossEntries(mod, map?.apis?.map { it.name }.orEmpty().toSet(), ModData.recipeFiles(mod).map { it.json.toString() }, others)
        }.getOrDefault(emptyList())
        val fresh = entries(cards, map, types) + cross
        val machines = Machines.all().filter { it.id.startsWith("$mod:") }.map { m ->
            Triple("machines/${m.id.substringAfter(':')}.json", m.blocks, m.recipeTypes.map(RecipeTypeParsers::normalizeType))
        }
        val parsed = types.keys.filter { RecipeTypeParsers.forType(it).isNotEmpty() }.toSet()
        // new mod version starts from the last version's decisions, AfterUpdate reopens broken ones
        val before = store(mod, version).read().entries.ifEmpty { previous(mod, version) }
        return store(mod, version).modify { list ->
            list.copy(mod = mod, version = version, entries = markFromPacks(merge(list.entries.ifEmpty { before }, fresh), machines, parsed)).let { it to it }
        }
    }

    private fun previous(mod: String, version: String): List<CoverageEntry> {
        val made = PackLayers.modVersion(mod)?.takeIf { it != version }
        if (made != null) read(mod, made).entries.takeIf { it.isNotEmpty() }?.let { return it }
        val dir = Library.root.resolve("deep").resolve(Library.safe(mod))
        if (!Files.isDirectory(dir)) return emptyList()
        val other = Files.list(dir).use { s -> s.filter { it.fileName.toString() != Library.safe(version) && Files.isRegularFile(it.resolve("coverage.json")) }
            .max(compareBy { Files.getLastModifiedTime(it.resolve("coverage.json")) }).orElse(null) } ?: return emptyList()
        return read(mod, other.fileName.toString()).entries
    }

    private val ENDED = setOf(DeepState.DONE, DeepState.BUDGET, DeepState.STOPPED)
    private const val NOTHING = "nothing visible happens"
    private const val MAX_EVIDENCE = 8
}
