package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.nio.file.Path
import kotlin.io.path.isRegularFile

class CoverageTool(private val mod: String, private val version: String, private val stage: Path) : Tool {
    data class Mark(val selector: String, val state: String, val by: String, val evidence: String?)

    private val marks = mutableListOf<Mark>()

    override val name = "coverage"
    override val description = "$mod's coverage list: what its tools must cover. list (the entries, or one group with " +
        "selector), or mark entries: selector is an id (block:$mod:press), a system (system:<class>: it and every member) " +
        "or a prefix (item:$mod:portable_*); state covered (by = the draft file that covers it, like tools/machine.js), " +
        "not needed (by = why: a generic tool does it, it is decoration, ...) or parked (by = what is missing). Covered " +
        "marks count only if the draft is promoted."
    override val parameters = listOf(
        ToolParameter("action", "string", "list or mark", enum = listOf("list", "mark")),
        ToolParameter("selector", "string", "Entry id, system:<class> or a prefix ending in *", required = false),
        ToolParameter("state", "string", "mark: covered, not needed or parked", required = false,
            enum = listOf(CoverageEntry.COVERED, CoverageEntry.NOT_NEEDED, CoverageEntry.PARKED)),
        ToolParameter("by", "string", "mark: the covering file, or the reason", required = false),
        ToolParameter("evidence", "string", "mark: what shows it (a test that passed, the code that says so)", required = false),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val list = Coverage.read(mod, version)
        if (list.entries.isEmpty()) return "$mod has no coverage list yet (research builds it)."
        return when (args.stringArg("action")?.lowercase()) {
            "list" -> {
                val sel = args.stringArg("selector")
                val entries = if (sel.isNullOrBlank()) list.entries else Coverage.select(list.entries, sel).let { ids -> list.entries.filter { it.id in ids } }
                if (entries.isEmpty()) return "Nothing matches '$sel'."
                list.summary(1_500) + "\n" + entries.take(60).joinToString("\n") { e ->
                    "${e.id} [${e.state}${e.by?.let { ": $it" } ?: ""}] ${e.why.take(160)}" + (e.systems.firstOrNull()?.let { " (system ${it.substringAfterLast('.')})" } ?: "")
                } + if (entries.size > 60) "\n... ${entries.size - 60} more (narrow the selector)" else ""
            }
            "mark" -> {
                val sel = args.stringArg("selector")?.trim()?.takeIf { it.isNotEmpty() } ?: return "selector required"
                val state = args.stringArg("state")?.trim()?.lowercase() ?: return "state required"
                if (state !in listOf(CoverageEntry.COVERED, CoverageEntry.NOT_NEEDED, CoverageEntry.PARKED)) return "state is covered, not needed or parked"
                val by = args.stringArg("by")?.trim()?.takeIf { it.isNotEmpty() } ?: return "by required: the covering file or the reason"
                if (state == CoverageEntry.COVERED) {
                    val rel = by.removePrefix("./")
                    val file = stage.resolve(rel).normalize()
                    if (!file.startsWith(stage) || !file.isRegularFile()) return "by must name a file of the draft that covers it (tools/<name>.js, machines/<name>.json, ...); '$by' is not one"
                }
                val ids = Coverage.select(list.entries, sel)
                if (ids.isEmpty()) return "Nothing matches '$sel'. coverage(action=list) shows the ids."
                if (state == CoverageEntry.COVERED) ids.filter { it.startsWith("cross:") }.forEach { id ->
                    val page = DeepLayout.crossPage(id.removePrefix("cross:").substringBefore(':'))
                    if (!stage.resolve(page).isRegularFile()) return "$id can be covered only with its knowledge page: write $page first (how the two mods work together, from an experiment with both)."
                }
                if (state == CoverageEntry.COVERED) ids.filter { it.startsWith("system:") }.forEach { id ->
                    val page = DeepLayout.systemPage(id.removePrefix("system:"))
                    if (!stage.resolve(page).isRegularFile()) return "$id can be covered only with its knowledge page: write $page first (how the system works, from its code and your experiments)."
                }
                marks += Mark(sel, state, by, args.stringArg("evidence"))
                "${ids.size} entr${if (ids.size == 1) "y" else "ies"} will be $state when the round ends" +
                    (if (state == CoverageEntry.COVERED) " (if the draft is promoted)" else "") + ": " + ids.take(12).joinToString() + if (ids.size > 12) ", ..." else ""
            }
            else -> "action is list or mark"
        }
    }

    fun apply(promoted: Boolean): Int = marks.filter { promoted || it.state != CoverageEntry.COVERED }
        .sumOf { m -> Coverage.mark(mod, version, m.selector, m.state, m.by, m.evidence).size }
}
