package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackScriptResult
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTestSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import kotlin.io.path.readText

@Serializable
data class UpdateResult(
    val from: String,
    val to: String,
    val tests: Int,
    val passed: Int,
    val off: List<String> = emptyList(),
    val reopened: Int = 0,
    val failures: List<String> = emptyList(),
    val time: Long = 0,
)

object AfterUpdate {
    private fun store(mod: String, version: String) =
        LockedJson("deep/${Library.safe(mod)}/${Library.safe(version)}/update.json", UpdateResult.serializer()) { UpdateResult("", "", 0, 0) }

    fun read(mod: String, version: String): UpdateResult? = store(mod, version).read().takeIf { it.to.isNotEmpty() }

    fun due(mod: String, version: String): String? {
        val made = PackLayers.modVersion(mod) ?: return null
        if (made == version || PackLayers.version(mod) == 0) return null
        return made.takeIf { read(mod, version) == null }
    }

    fun offFiles(loaded: PackScriptResult, results: List<Pair<PackTestSpec, ToolResult>>, files: Set<String>): List<String> {
        val toolFile = loaded.tools.associate { it.name to it.file }
        val failed = results.filter { (_, r) -> r.status != ToolStatus.OK && r.status != ToolStatus.PARTIAL }.map { it.first }
        val fromTests = failed.flatMap { t -> listOfNotNull(t.file, toolFile[t.name]) }
        val fromLoad = loaded.errors.mapNotNull { e -> files.firstOrNull { f -> e.startsWith("$f:") || e.startsWith("$f ") } }
        return (fromTests + fromLoad).distinct().sorted()
    }

    suspend fun run(mod: String, version: String,
                    runTests: suspend (ModPack, Map<String, String>) -> Pair<PackScriptResult, List<Pair<PackTestSpec, ToolResult>>>?): UpdateResult? {
        val from = due(mod, version) ?: return null
        val pack = ModPack(mod, PackLayers.live(mod), auto = true, staging = true)
        val sources = pack.scripts().associate { pack.scriptName(it) to runCatching { it.readText() }.getOrDefault("") }
        val ran = if (sources.isEmpty()) null else runTests(pack, sources)
        val (loaded, results) = ran ?: (PackScriptResult() to emptyList())
        val off = offFiles(loaded, results, sources.keys)
        if (off.isNotEmpty()) PackLayers.removeFiles(mod, off, "switched off after the update $from -> $version: its test failed or it no longer loads", by = "update")
        val passed = results.count { (_, r) -> r.status == ToolStatus.OK || r.status == ToolStatus.PARTIAL }
        val failures = results.filter { (_, r) -> r.status != ToolStatus.OK && r.status != ToolStatus.PARTIAL }.map { (t, r) -> "${t.name}: ${r.text.take(200)}" } +
            loaded.errors.map { it.take(200) }
        val result = UpdateResult(from, version, results.size, passed, off, 0, failures.take(20), System.currentTimeMillis())
        store(mod, version).modify { _ -> result to Unit }
        return result
    }

    fun reopen(mod: String, version: String, result: UpdateResult): Int {
        if (result.off.isEmpty()) return 0
        val hit = Coverage.read(mod, version).entries.filter { it.state == CoverageEntry.COVERED && it.by in result.off }
        hit.forEach { e -> Coverage.mark(mod, version, e.id, CoverageEntry.PENDING, null, "${e.by} was switched off after the update ${result.from} -> ${result.to}") }
        val ids = hit.map { it.id }
        store(mod, version).modify { r -> r.copy(reopened = ids.size) to Unit }
        return ids.size
    }
}
