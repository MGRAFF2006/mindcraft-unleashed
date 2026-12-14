package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.util.Locale

object KnowledgeTool : Tool {
    override val name = "knowledge"
    override val description = "Look up a mod's item, block, machine or system: what it is, what it is for, how it is made, what " +
        "uses it, how to use it. Takes display names in any language, ids or plain words ('battery box', 'energy storage', " +
        "'how do cables connect'). Use it before webSearch for anything from a mod"
    override val parameters = listOf(
        ToolParameter("query", "string", "What to look up"),
        ToolParameter("mod", "string", "Only this mod's knowledge (its id)", required = false),
    )
    override val isAction = false

    private const val MAX_ENRICHED_ENTRIES = 6
    private val NAMESPACED_ID = Regex("""\b([a-z][a-z0-9_.-]*):[a-z0-9_/.-]+\b""")
    private val CARD_HEADER_MOD = Regex("""\[([a-z][a-z0-9_.-]*)(?:\s+notes|,\s*(?:facts|verified|researched|observed|written))""")
    private val TOKEN_SPLIT = Regex("""[^a-z0-9_]+""")
    private val CAMEL_SPLIT = Regex("""([a-z0-9])([A-Z])""")
    private val IGNORED_NS = setOf("minecraft", "c", "http", "https")
    private val STOP_WORDS = setOf(
        "the", "and", "for", "how", "what", "does", "with", "from", "this", "that", "into",
        "are", "use", "can", "you", "get", "make", "craft", "work", "works", "mod", "item", "block",
        "minecraft", "about", "where", "when", "why", "who", "will", "should", "could", "would", "have", "has"
    )

    private data class Candidate(
        val name: String,
        val line: String,
        val score: Int,
        val degraded: Boolean
    )

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val query = args.stringArg("query")?.trim()?.takeIf { it.isNotEmpty() } ?: return "knowledge needs a query"
        if (!agent.config.knowledge.enabled) return "The mod knowledge is off (knowledge.enabled)."
        val modFilter = normalizeMod(args.stringArg("mod"))
        val base = agent.knowledge.answer(query, modFilter)
        val registered = ToolRegistry.all()
        val packTools = registered.filterIsInstance<PackTool>()
        val savedSkills = (registered.filterIsInstance<SavedActionTool>().map { it.data } + agent.savedActions.list())
            .distinctBy { it.name }
        return enrichAnswer(base, query, modFilter, packTools, savedSkills)
    }

    internal fun enrichAnswer(
        baseAnswer: String,
        query: String,
        modFilter: String? = null,
        packTools: Collection<PackTool> = emptyList(),
        savedSkills: Collection<SavedActionData> = emptyList()
    ): String {
        if (isErrorOrDisabled(baseAnswer)) return baseAnswer
        if (packTools.isEmpty() && savedSkills.isEmpty()) return baseAnswer

        val normFilter = normalizeMod(modFilter)
        val referencedMods = extractMods(query, baseAnswer)
        val tokens = tokenize(query)

        val candidates = mutableListOf<Candidate>()

        for (tool in packTools) {
            val packMod = normalizeMod(tool.packId)
            if (normFilter != null && packMod != normFilter) continue

            var score = 0
            if (normFilter != null && packMod == normFilter) score += 15
            if (packMod != null && packMod in referencedMods) score += 12

            val nameLower = tool.name.lowercase(Locale.ROOT)
            val nameWords = splitWords(tool.name)
            val descWords = splitWords(tool.description)
            val paramWords = splitWords(tool.parameters.joinToString(" ") { "${it.name} ${it.description}" })
            for (t in tokens) {
                if (nameLower == t || t in nameWords) score += 30
                else if (nameWords.any { it.startsWith(t) }) score += 16
                if (packMod != null && (packMod == t || t in splitWords(packMod))) score += 12
                if (t in descWords) score += 8
                if (t in paramWords) score += 5
            }
            if (score <= 0) continue

            val params = formatParams(tool.parameters)
            val shortDesc = tool.description.lineSequence().firstOrNull().orEmpty().trim().take(100)
            candidates += Candidate(
                name = tool.name,
                line = "- ${tool.name}($params) [mod: ${tool.packId}] - $shortDesc",
                score = score,
                degraded = false
            )
        }

        for (skill in savedSkills) {
            val skillMod = normalizeMod(skill.mod)
            val tagsLower = skill.tags.map { it.lowercase(Locale.ROOT) }
            if (normFilter != null && skillMod != normFilter && normFilter !in tagsLower) continue

            var score = 0
            if (normFilter != null && (skillMod == normFilter || normFilter in tagsLower)) score += 15
            if (skillMod != null && skillMod in referencedMods) score += 12
            if (tagsLower.any { it in referencedMods }) score += 10

            val nameLower = skill.name.lowercase(Locale.ROOT)
            val nameWords = splitWords(skill.name)
            val descWords = splitWords(skill.description)
            val paramWords = splitWords(skill.parameters.joinToString(" ") { "${it.name} ${it.description}" })
            val directName = tokens.any { it == nameLower }
            for (t in tokens) {
                if (nameLower == t || t in nameWords) score += 30
                else if (nameWords.any { it.startsWith(t) }) score += 16
                if (tagsLower.any { it == t }) score += 18
                else if (tagsLower.any { it.startsWith(t) }) score += 10
                if (skillMod != null && (skillMod == t || t in splitWords(skillMod))) score += 12
                if (t in descWords) score += 8
                if (t in paramWords) score += 5
            }
            if (score <= 0) continue
            if (skill.isDegraded && !directName) score = (score - 10).coerceAtLeast(1)

            val params = formatParams(skill.parameters)
            val shortDesc = skill.description.lineSequence().firstOrNull().orEmpty().trim().take(100)
            val meta = buildList {
                add("skill")
                skill.mod?.let { add("mod: $it") }
                if (skill.isDegraded) add("DEGRADED")
            }.joinToString(", ")
            candidates += Candidate(
                name = skill.name,
                line = "- ${skill.name}($params) [$meta] - $shortDesc",
                score = score,
                degraded = skill.isDegraded
            )
        }

        if (candidates.isEmpty()) return baseAnswer

        val chosen = candidates
            .distinctBy { it.name }
            .sortedWith(
                compareByDescending<Candidate> { it.score }
                    .thenBy { it.degraded }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
            .take(MAX_ENRICHED_ENTRIES)

        return buildString {
            append(baseAnswer.trimEnd())
            appendLine()
            appendLine()
            appendLine("=== MATCHING MOD TOOLS & SKILLS (invoke via useTool) ===")
            for (c in chosen) appendLine(c.line)
        }.trimEnd()
    }

    private fun isErrorOrDisabled(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.isEmpty() ||
            trimmed.startsWith("knowledge needs", ignoreCase = true) ||
            trimmed.startsWith("The mod knowledge is off", ignoreCase = true) ||
            trimmed.startsWith("Error:", ignoreCase = true)
    }

    private fun normalizeMod(raw: String?): String? =
        raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix(ModPack.AUTO_SUFFIX)?.takeIf { it.isNotEmpty() }

    private fun extractMods(query: String, baseAnswer: String): Set<String> = buildSet {
        for (source in listOf(query, baseAnswer)) {
            val lower = source.lowercase(Locale.ROOT)
            for (m in NAMESPACED_ID.findAll(lower)) {
                val ns = m.groupValues[1]
                if (ns !in IGNORED_NS) add(ns)
            }
            for (m in CARD_HEADER_MOD.findAll(lower)) {
                val ns = m.groupValues[1]
                if (ns !in IGNORED_NS) add(ns)
            }
        }
    }

    private fun splitWords(text: String): Set<String> =
        CAMEL_SPLIT.replace(text, "$1 $2")
            .lowercase(Locale.ROOT)
            .split(TOKEN_SPLIT)
            .flatMap { part -> if ('_' in part) part.split('_') + part else listOf(part) }
            .filter { it.length >= 2 }
            .toSet()

    private fun tokenize(query: String): List<String> =
        CAMEL_SPLIT.replace(query, "$1 $2")
            .lowercase(Locale.ROOT)
            .split(TOKEN_SPLIT)
            .flatMap { part -> if ('_' in part) part.split('_') else listOf(part) }
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .distinct()

    private fun formatParams(params: List<ToolParameter>): String = params.joinToString(", ") { p ->
        if (p.required) "${p.name}: ${p.type}" else "[${p.name}: ${p.type}]"
    }
}
