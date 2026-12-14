package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.util.Locale

// serves one topic of coding.txt to keep the full reference out of the system prompt
object ScriptApiTool : Tool, ToolSpec by TaskToolContracts.SCRIPT_API {
    private val VALID_TOPICS = listOf("all", "bot", "tools", "world", "menu", "mods", "examples")

    private val SECTION_HEADERS = listOf(
        "bot" to "bot.*",
        "tools" to "tools.*",
        "world" to "world.*",
        "menu" to "menu.*",
        "registry" to "registry.*",
        "mods" to "mods.*",
        "skills" to "skills.*",
        "naming" to "NAMING CONVENTIONS:",
        "results" to "RESULTS:",
        "sandbox" to "SANDBOX LIMITS",
        "examples" to "EXAMPLES:",
        "workspace" to "WORKSPACE"
    )

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (!agent.scriptEngine.available) {
            return "Scripting is unavailable (the GraalJS scripting jar is not installed)."
        }
        return sliceTopic(agent.promptFiles.load("coding"), args.stringArg("topic"))
    }

    internal fun sliceTopic(doc: String, topic: String?): String {
        val trimmed = doc.trim()
        if (trimmed.isEmpty()) return "Scripting API reference is empty."
        val key = topic?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { "all" } ?: "all"
        if (key == "all") return trimmed
        if (key !in VALID_TOPICS) {
            return "Unknown scriptApi topic '$topic'. Valid topics: ${VALID_TOPICS.joinToString(", ")}."
        }

        val sections = parseSections(trimmed)
        val wanted = when (key) {
            "bot" -> listOf("bot", "skills")
            "tools" -> listOf("intro", "tools", "results", "sandbox")
            "world" -> listOf("world", "naming")
            "menu" -> listOf("menu")
            "mods" -> listOf("mods", "registry", "naming")
            "examples" -> listOf("examples", "workspace")
            else -> emptyList()
        }
        val joined = wanted.mapNotNull { sections[it]?.takeIf(String::isNotBlank) }.joinToString("\n\n")
        return joined.ifBlank { trimmed }
    }

    private fun parseSections(doc: String): Map<String, String> {
        val lines = doc.lines()
        val starts = mutableListOf<Pair<String, Int>>()
        for (i in lines.indices) {
            val line = lines[i]
            val match = SECTION_HEADERS.firstOrNull { (_, prefix) -> line.startsWith(prefix) }
            if (match != null) starts += match.first to i
        }
        if (starts.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        val introEnd = starts.first().second
        if (introEnd > 0) {
            val intro = lines.subList(0, introEnd).joinToString("\n").trim()
            if (intro.isNotEmpty()) result["intro"] = intro
        }
        for (idx in starts.indices) {
            val (name, from) = starts[idx]
            val to = if (idx + 1 < starts.size) starts[idx + 1].second else lines.size
            val body = lines.subList(from, to).joinToString("\n").trim()
            if (body.isNotEmpty()) result[name] = body
        }
        return result
    }
}
