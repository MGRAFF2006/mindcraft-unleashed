package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.nio.file.Path
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText

class ModKnowledge(private val layout: Layout) {
    private val root = layout.library

    fun of(modId: String, version: String? = null): JsonObject {
        val modDir = root.resolve("skills").resolve(safe(modId))
        val versions = if (modDir.isDirectory()) modDir.listDirectoryEntries().filter { it.isDirectory() } else emptyList()
        val dir = version?.let { v -> versions.firstOrNull { it.name == safe(v) } } ?: versions.maxByOrNull { newest(it) }
        val wanted = modId in wanted()
        val pack = root.resolve("packs").resolve(safe(modId)).takeIf { it.isDirectory() }
        return buildJsonObject {
            put("mod", modId)
            put("wanted", wanted)
            put("packTools", pack?.resolve("tools")?.takeIf { it.isDirectory() }?.listDirectoryEntries("*.js")?.size ?: 0)
            put("packVersion", pack?.resolve("VERSION")?.takeIf { it.isRegularFile() }?.readText()?.trim()?.toIntOrNull() ?: 0)
            design(modId)?.let { put("design", it) }
            if (dir == null) {
                put("status", "none")
                return@buildJsonObject
            }
            var cards = 0
            var blocks = 0
            var observed = 0
            dir.resolve("cards.jsonl").takeIf { it.isRegularFile() }?.readLines()?.forEach { line ->
                val o = runCatching { PkgJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: return@forEach
                cards++
                if (o.s("kind") == "block") blocks++
                if (o.s("confidence") != null && o.s("confidence") != "facts") observed++
            }
            val progress = dir.resolve("research.json").takeIf { it.isRegularFile() }?.let { runCatching { PkgJson.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
            val done = (progress?.get("done") as? JsonArray)?.size ?: 0
            val itemsDone = (progress?.get("itemsDone") as? JsonArray)?.size ?: 0
            val dangerous = (progress?.get("dangerous") as? JsonArray)?.size ?: 0
            val announced = (progress?.get("announced") as? JsonPrimitive)?.booleanOrNull == true
            // a card counts as researched once placed/used or marked dangerous
            val status = when {
                cards == 0 -> "none"
                announced || done + itemsDone + dangerous >= cards -> "researched"
                done + itemsDone > 0 -> "researching"
                else -> "facts"
            }
            put("status", status)
            put("version", dir.name)
            put("versionMatches", version == null || dir.name == safe(version))
            put("cards", cards)
            put("blocks", blocks)
            put("researched", done)
            put("items", cards - blocks)
            put("itemsTried", itemsDone)
            put("tried", done + itemsDone + dangerous)
            put("skipped", dangerous)
            put("observed", observed)
            coverage(modId, dir.name)?.let { put("coverage", it) }
            deepState(modId, dir.name)?.let { put("deep", it) }
            updateResult(modId, dir.name)?.let { put("update", it) }
        }
    }

    fun coverage(modId: String, version: String): JsonObject? {
        val f = root.resolve("deep").resolve(safe(modId)).resolve(safe(version)).resolve("coverage.json").takeIf { it.isRegularFile() } ?: return null
        val entries = runCatching { PkgJson.parseToJsonElement(f.readText()).jsonObject["entries"] as? JsonArray }.getOrNull() ?: return null
        // pending entries omit the state field
        val states = entries.mapNotNull { (it as? JsonObject)?.let { e -> e.s("state") ?: "pending" } }.groupingBy { it }.eachCount()
        return buildJsonObject {
            put("entries", entries.size)
            listOf("pending", "covered", "not needed", "parked").forEach { put(it, states[it] ?: 0) }
        }
    }

    fun design(modId: String): String? {
        val gaps = root.resolve("gaps.json").takeIf { it.isRegularFile() }?.let { runCatching { PkgJson.parseToJsonElement(it.readText()) as? JsonArray }.getOrNull() } ?: return null
        val g = gaps.mapNotNull { it as? JsonObject }.filter { it.s("mod") == modId && it.s("kind") == "design" }
            .maxByOrNull { (it["lastSeen"] as? JsonPrimitive)?.longOrNull ?: 0L } ?: return null
        return when (g.s("status")) {
            "open" -> "queued"
            "working" -> "working"
            "fixed" -> "done"
            "wontfix" -> "nothing needed"
            else -> g.s("status")
        }
    }

    fun researcher(): JsonObject {
        val name = layout.botNames().firstOrNull { runCatching { layout.bot(it).meta().research }.getOrDefault(false) }
        val state = root.resolve("research.json").takeIf { it.isRegularFile() }?.let { runCatching { PkgJson.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
        val seen = (state?.get("lastSeen") as? JsonPrimitive)?.longOrNull ?: 0L
        val inWorld = (state?.get("inWorld") as? JsonPrimitive)?.booleanOrNull == true
        return buildJsonObject {
            put("exists", name != null)
            if (name == null) return@buildJsonObject
            val meta = layout.bot(name).meta()
            put("name", name)
            put("loader", meta.loader)
            put("account", meta.account)
            put("running", SupervisorLock.held(layout.bot(name).lock))
            put("active", inWorld && System.currentTimeMillis() - seen < 3 * 60_000L)
            put("finished", (state?.get("finished") as? JsonPrimitive)?.booleanOrNull == true)
            state?.s("mod")?.let { put("mod", it) }
            state?.s("current")?.let { put("current", it) }
            state?.s("note")?.let { put("note", it) }
        }
    }

    fun deepState(modId: String, version: String): JsonObject? {
        val f = root.resolve("deep").resolve(safe(modId)).resolve(safe(version)).resolve("state.json").takeIf { it.isRegularFile() }
        val st = f?.let { runCatching { PkgJson.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
        val asked = deepRequests().any { it.first == modId && !it.second }
        if (st == null && !asked) return null
        return buildJsonObject {
            put("phase", if (asked && (st == null || st.s("phase") !in setOf("queued", "working"))) "requested" else st?.s("phase") ?: "requested")
            listOf("rounds", "spentUsd", "budgetUsd", "startedAt", "finishedAt").forEach { k -> st?.get(k)?.let { put(k, it) } }
            st?.s("current")?.let { put("current", it) }
            st?.s("reason")?.let { put("reason", it) }
            if ((st?.get("stop") as? JsonPrimitive)?.booleanOrNull == true) put("stopping", true)
            (st?.get("log") as? JsonArray)?.let { log -> put("log", JsonArray(log.takeLast(30))) }
        }
    }

    fun deepDetail(modId: String, version: String? = null): JsonObject {
        val modDir = root.resolve("deep").resolve(safe(modId))
        val dirs = if (modDir.isDirectory()) modDir.listDirectoryEntries().filter { it.isDirectory() } else emptyList()
        val cardsDir = root.resolve("skills").resolve(safe(modId)).takeIf { it.isDirectory() }?.listDirectoryEntries()?.filter { it.isDirectory() }?.maxByOrNull { newest(it) }
        val dir = version?.let { v -> dirs.firstOrNull { it.name == safe(v) } }
            ?: cardsDir?.let { c -> dirs.firstOrNull { it.name == c.name } }
            ?: dirs.maxByOrNull { d -> runCatching { d.resolve("coverage.json").getLastModifiedTime().toMillis() }.getOrDefault(0L) }
        fun json(name: String) = dir?.resolve(name)?.takeIf { it.isRegularFile() }?.let { runCatching { PkgJson.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
        val st = json("state.json")
        val cov = json("coverage.json")
        val pack = root.resolve("packs").resolve(safe(modId)).takeIf { it.isDirectory() }
        return buildJsonObject {
            put("mod", modId)
            dir?.let { put("version", it.name) }
            put("budgetUsd", deepBudget())
            put("researcher", researcher())
            dir?.let { updateResult(modId, it.name) }?.let { put("update", it) }
            put("run", (dir?.let { deepState(modId, it.name) } ?: deepState(modId, version ?: "")) ?: buildJsonObject { put("phase", "none") })
            (st?.get("log") as? JsonArray)?.let { put("log", it) }
            put("coverage", buildJsonArray {
                (cov?.get("entries") as? JsonArray)?.forEach { e ->
                    val o = e as? JsonObject ?: return@forEach
                    add(buildJsonObject {
                        put("id", o.s("id") ?: "")
                        put("kind", o.s("kind") ?: "")
                        put("why", o.s("why") ?: "")
                        put("state", o.s("state") ?: "pending")
                        o.s("by")?.let { put("by", it) }
                        ((o["systems"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.let { put("system", it) }
                    })
                }
            })
            put("packVersion", pack?.resolve("VERSION")?.takeIf { it.isRegularFile() }?.readText()?.trim()?.toIntOrNull() ?: 0)
            put("files", buildJsonArray {
                if (pack != null) for (folder in PACK_FOLDERS) {
                    val d = pack.resolve(folder).takeIf { it.isDirectory() } ?: continue
                    d.listDirectoryEntries().filter { it.isRegularFile() }.sortedBy { it.name }.forEach { f ->
                        add(buildJsonObject {
                            put("folder", folder)
                            put("name", f.name)
                            put("text", runCatching { f.readText() }.getOrDefault("").take(MAX_FILE_CHARS))
                        })
                    }
                }
            })
        }
    }

    fun updateResult(modId: String, version: String): JsonObject? =
        root.resolve("deep").resolve(safe(modId)).resolve(safe(version)).resolve("update.json").takeIf { it.isRegularFile() }
            ?.let { runCatching { PkgJson.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
            ?.takeIf { it.s("to") != null }

    private fun deepBudget(): Double {
        val name = layout.botNames().firstOrNull { runCatching { layout.bot(it).meta().research }.getOrDefault(false) } ?: return 1.0
        val cfg = runCatching { PkgJson.parseToJsonElement(layout.bot(name).config.readText()).jsonObject }.getOrNull()
        return (((cfg?.get("research") as? JsonObject)?.get("deep") as? JsonObject)?.get("budgetUsd") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 1.0
    }

    fun deep(modId: String, stop: Boolean = false) {
        val list = deepRequests().filter { it.first != modId } + (modId to stop)
        writeAtomically(root.resolve(DEEP_REQUESTS), PkgJson.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("requests", buildJsonArray {
                list.forEach { (m, s) ->
                    add(buildJsonObject {
                        put("mod", m)
                        put("at", System.currentTimeMillis())
                        put("stop", s)
                    })
                }
            })
        }))
        if (!stop) want(modId)
    }

    private fun deepRequests(): List<Pair<String, Boolean>> = root.resolve(DEEP_REQUESTS).takeIf { it.isRegularFile() }?.let { f ->
        runCatching {
            (PkgJson.parseToJsonElement(f.readText()).jsonObject["requests"] as? JsonArray)?.mapNotNull { r ->
                val o = r as? JsonObject ?: return@mapNotNull null
                (o.s("mod") ?: return@mapNotNull null) to ((o["stop"] as? JsonPrimitive)?.booleanOrNull == true)
            }
        }.getOrNull()
    }.orEmpty()

    fun wanted(): List<String> = root.resolve(WANTED).takeIf { it.isRegularFile() }?.let { f ->
        runCatching { (PkgJson.parseToJsonElement(f.readText()).jsonObject["mods"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull()
    }.orEmpty()

    fun want(modId: String, on: Boolean = true) {
        val list = wanted().filter { it != modId }.let { if (on) listOf(modId) + it else it }
        writeAtomically(root.resolve(WANTED), PkgJson.encodeToString(JsonObject.serializer(),
            buildJsonObject { put("mods", buildJsonArray { list.forEach { add(JsonPrimitive(it)) } }) }))
    }

    private fun newest(p: Path) = runCatching { p.resolve("cards.jsonl").getLastModifiedTime().toMillis() }.getOrDefault(0L)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    companion object {
        const val WANTED = "research-wanted.json"
        const val DEEP_REQUESTS = "deep-requests.json"
        private val PACK_FOLDERS = listOf("tools", "tests", "machines", "recipes", "providers", "knowledge")
        private const val MAX_FILE_CHARS = 20_000
        // must match Library.safe in the mod
        fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_.+-]"), "_").ifEmpty { "_" }
    }
}
