package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.util.Locale

object FindToolsTool : Tool, ToolSpec by TaskToolContracts.FIND_TOOLS {
    private const val MAX_DETAILED_MATCHES = 25
    private val TOKEN_SPLIT = Regex("""[\s,]+""")

    private data class CatalogEntry(
        val tool: Tool,
        val packOwner: String?,
        val isSavedSkill: Boolean,
        val savedData: SavedActionData?
    )

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val directive = agent.taskLoop.turnDirective ?: agent.currentDirective
        val coreNames = agent.coreSchemaTools(directive) - "build" // File import is outside the compact shape schema.
        val hiddenNames = buildSet {
            if (directive != null) addAll(ToolGrants.BRAIN_OWNED - directive.allowedTools.orEmpty())
            if (!agent.taskCanCaptureView(directive)) add("captureView")
        }
        return search(
            tools = ToolRegistry.all(),
            coreToolNames = coreNames,
            hiddenToolNames = hiddenNames,
            packOwnerOf = { agent.packs.packOwnerOf(it) },
            isSavedSkill = { agent.savedActions.has(it) },
            query = args.stringArg("query"),
            mod = args.stringArg("mod"),
            savedActionOf = { agent.savedActions.get(it) }
        )
    }

    internal fun search(
        tools: Collection<Tool>,
        coreToolNames: Set<String>,
        hiddenToolNames: Set<String> = emptySet(),
        packOwnerOf: (String) -> String? = { null },
        isSavedSkill: (String) -> Boolean = { false },
        query: String? = null,
        mod: String? = null,
        savedActionOf: (String) -> SavedActionData? = { null }
    ): String {
        val candidates = tools
            .filter { it.name !in coreToolNames && it.name !in hiddenToolNames }
            .sortedBy { it.name }
            .map { tool ->
                val owner = (tool as? PackTool)?.packId ?: packOwnerOf(tool.name)
                val savedData = savedActionOf(tool.name) ?: (tool as? SavedActionTool)?.data
                val saved = owner == null && (tool is SavedActionTool || savedData != null || isSavedSkill(tool.name))
                CatalogEntry(tool, owner, saved, savedData)
            }

        val modFilter = mod?.trim()?.takeIf { it.isNotEmpty() }
        val queryText = query?.trim()?.takeIf { it.isNotEmpty() }

        if (modFilter == null && queryText == null) {
            return formatCatalog(candidates)
        }

        val modFiltered = if (modFilter != null) {
            candidates.filter { matchesMod(it.packOwner, modFilter) || matchesMod(it.savedData?.mod, modFilter) }
        } else {
            candidates
        }

        val matches = if (queryText != null) {
            matchQuery(modFiltered, queryText)
        } else {
            modFiltered.sortedWith(
                compareBy<CatalogEntry> { it.savedData?.isDegraded == true }
                    .thenBy { it.tool.name.lowercase(Locale.ROOT) }
            )
        }

        if (matches.isEmpty()) {
            val coreHits = if (queryText != null && modFilter == null) {
                val tokens = tokenize(queryText)
                tools.filter { it.name in coreToolNames }
                    .filter { t ->
                        val hay = "${t.name} ${t.description}".lowercase(Locale.ROOT)
                        tokens.all { it in hay }
                    }
                    .map { it.name }
                    .sorted()
            } else emptyList()
            return buildString {
                append("No specialist tools matched")
                queryText?.let { append(" query '$it'") }
                modFilter?.let { append(" for mod '$it'") }
                append('.')
                if (coreHits.isNotEmpty()) {
                    append(" Core tools already in your schema: ${coreHits.joinToString(", ")}.")
                }
                append(" Call findTools() with no arguments to browse all specialist, mod, and skill tools.")
            }
        }

        return formatDetailed(matches)
    }

    private fun formatCatalog(entries: List<CatalogEntry>): String {
        if (entries.isEmpty()) return "No specialist, mod-pack, or saved-skill tools are registered."
        val vanilla = entries.filter { it.packOwner == null && !it.isSavedSkill }
        val modGroups = entries.filter { it.packOwner != null }.groupBy { it.packOwner!! }.toSortedMap()
        val skills = entries.filter { it.isSavedSkill }.sortedWith(
            compareBy<CatalogEntry> { it.savedData?.isDegraded == true }
                .thenBy { it.tool.name.lowercase(Locale.ROOT) }
        )

        return buildString {
            if (vanilla.isNotEmpty()) {
                appendLine("Specialist vanilla tools:")
                for (e in vanilla) appendLine("  - ${compactLine(e)}")
            }
            if (modGroups.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("Mod pack tools:")
                for ((owner, list) in modGroups) {
                    appendLine("  [$owner]:")
                    for (e in list) appendLine("    - ${compactLine(e)}")
                }
            }
            if (skills.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                appendLine("Saved skills:")
                for (e in skills) appendLine("  - ${compactLine(e)}")
            }
            appendLine()
            append("Call findTools(query=\"...\") for full parameter descriptions, or invoke via useTool(name=\"...\", args='{...}').")
        }.trim()
    }

    private fun formatDetailed(entries: List<CatalogEntry>): String {
        val shown = entries.take(MAX_DETAILED_MATCHES)
        return buildString {
            for (e in shown) {
                appendLine("- ${detailedHeader(e)}")
                if (e.tool.parameters.isNotEmpty()) {
                    val paramDocs = e.tool.parameters.joinToString("; ") { p ->
                        val opt = if (p.required) "" else ", optional"
                        val vals = p.enum?.let { ", values: ${it.joinToString("|")}" }.orEmpty()
                        "${p.name} (${p.type}$opt$vals): ${p.description}"
                    }
                    appendLine("  args: $paramDocs")
                }
            }
            if (entries.size > MAX_DETAILED_MATCHES) {
                appendLine("... (+${entries.size - MAX_DETAILED_MATCHES} more; narrow with query= or mod=)")
            }
            append("Invoke via useTool(name=\"<name>\", args='{\"param\": value}').")
        }.trim()
    }

    private fun compactLine(e: CatalogEntry): String {
        val params = formatParams(e.tool)
        val meta = buildString {
            if (e.packOwner == null) e.savedData?.mod?.let { append(" [mod: $it]") }
            e.savedData?.tags?.takeIf { it.isNotEmpty() }?.let { append(" [tags: ${it.joinToString(", ")}]") }
            e.savedData?.let(SavedActionTool::healthTag)?.let { append(" $it") }
            if (e.tool.name in ToolGrants.BRAIN_ONLY) append(" [requires Brain grant]")
        }
        val desc = e.tool.description.lineSequence().first().take(110)
        return "${e.tool.name}($params)$meta - $desc"
    }

    private fun detailedHeader(e: CatalogEntry): String {
        val params = formatParams(e.tool)
        val tags = buildString {
            val modId = e.packOwner ?: e.savedData?.mod
            modId?.let { append(" [mod: $it]") }
            if (e.isSavedSkill) append(" [skill]")
            e.savedData?.tags?.takeIf { it.isNotEmpty() }?.let { append(" [tags: ${it.joinToString(", ")}]") }
            e.savedData?.let(SavedActionTool::healthTag)?.let { append(" $it") }
            if (e.tool.name in ToolGrants.BRAIN_ONLY) append(" [requires Brain grant]")
        }
        return "${e.tool.name}($params)$tags - ${e.tool.description}"
    }

    private fun formatParams(tool: Tool): String = tool.parameters.joinToString(", ") { p ->
        if (p.required) "${p.name}: ${p.type}" else "[${p.name}: ${p.type}]"
    }

    private fun matchesMod(ownerOrMod: String?, modFilter: String): Boolean {
        if (ownerOrMod == null) return false
        val owner = ownerOrMod.lowercase(Locale.ROOT)
        val wanted = modFilter.lowercase(Locale.ROOT).removeSuffix(ModPack.AUTO_SUFFIX)
        return owner == wanted || owner == wanted + ModPack.AUTO_SUFFIX
    }

    private fun tokenize(query: String): List<String> =
        query.lowercase(Locale.ROOT).split(TOKEN_SPLIT).filter { it.isNotBlank() }.distinct()

    private fun haystack(e: CatalogEntry): String = buildString {
        append(e.tool.name).append(' ')
        append(e.tool.description).append(' ')
        e.packOwner?.let { append(it).append(" mod pack ") }
        e.savedData?.mod?.let { append(it).append(" mod ") }
        e.savedData?.tags?.forEach { append(it).append(' ') }
        if (e.isSavedSkill) append("skill saved ")
        for (p in e.tool.parameters) {
            append(p.name).append(' ').append(p.description).append(' ')
        }
    }.lowercase(Locale.ROOT)

    private fun scoreEntry(e: CatalogEntry, queryLower: String, tokens: List<String>): Pair<Int, Int> {
        val nameLower = e.tool.name.lowercase(Locale.ROOT)
        val descLower = e.tool.description.lowercase(Locale.ROOT)
        val ownerLower = (e.packOwner ?: e.savedData?.mod)?.lowercase(Locale.ROOT)
        val tagsLower = e.savedData?.tags.orEmpty().map { it.lowercase(Locale.ROOT) }
        val paramNames = e.tool.parameters.map { it.name.lowercase(Locale.ROOT) }
        val hay = haystack(e)

        var hits = 0
        var score = 0
        val directName = nameLower == queryLower || tokens.any { it == nameLower }
        if (nameLower == queryLower) score += 100

        for (t in tokens) {
            if (t !in hay) continue
            hits++
            var tokenScore = 0
            if (nameLower == t) tokenScore += 45
            else if (t in nameLower) tokenScore += 24
            if (tagsLower.any { it == t }) tokenScore += 26
            else if (tagsLower.any { t in it }) tokenScore += 14
            if (ownerLower != null && (ownerLower == t || t in ownerLower)) tokenScore += 16
            if (paramNames.any { it == t || t in it }) tokenScore += 10
            if (t in descLower) tokenScore += 8
            if (tokenScore == 0) tokenScore += 4
            score += tokenScore
        }
        if (hits == 0) return 0 to 0
        if (hits == tokens.size && tokens.size > 1) score += 20
        if (e.savedData?.isDegraded == true && !directName) {
            score = (score - 12).coerceAtLeast(1)
        }
        return hits to score
    }

    private fun matchQuery(entries: List<CatalogEntry>, query: String): List<CatalogEntry> {
        val queryLower = query.trim().lowercase(Locale.ROOT)
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return entries
        val scored = entries.map { e ->
            val (hits, score) = scoreEntry(e, queryLower, tokens)
            Triple(e, hits, score)
        }
        val allHits = scored.filter { it.second == tokens.size }
        val chosen = if (allHits.isNotEmpty() || tokens.size == 1) allHits else scored.filter { it.second > 0 }
        return chosen
            .sortedWith(
                compareByDescending<Triple<CatalogEntry, Int, Int>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.savedData?.isDegraded == true }
                    .thenBy { it.first.tool.name.lowercase(Locale.ROOT) }
            )
            .map { it.first }
    }
}
