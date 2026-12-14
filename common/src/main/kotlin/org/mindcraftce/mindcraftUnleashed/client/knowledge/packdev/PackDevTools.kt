package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ModSourceTool
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DevSession(val mod: String, val gap: Gap, val stage: Path, private val check: suspend () -> StagingCheck.Report) {
    enum class Outcome { PROMOTE, PARK, WONTFIX }
    @Volatile var outcome: Outcome? = null
    @Volatile var summary: String = ""

    suspend fun runCheck(): StagingCheck.Report = check()

    fun file(rel: String): Path? {
        val clean = rel.trim().removePrefix("./").replace('\\', '/')
        if (clean.isEmpty() || clean.startsWith("/") || ".." in clean.split('/')) return null
        val p = stage.resolve(clean).normalize()
        return p.takeIf { it.startsWith(stage) }
    }

    val tools: List<Tool> by lazy { listOf(PackFiles(), ModSourceDev(), PackTest(), GapInfo(), Note(), Finish()) }

    private inner class PackFiles : Tool {
        override val name = "packFiles"
        override val description = "The draft of $mod's bot layer: list its files, read one, write one (whole content) or delete one. " +
            "Paths are relative: pack.json, tools/<name>.js, providers/<name>.js, recipes/<name>.js, machines/<name>.json, tests/<name>.js, knowledge/<name>.md"
        override val parameters = listOf(
            ToolParameter("action", "string", "list, read, write or delete", enum = listOf("list", "read", "write", "delete")),
            ToolParameter("path", "string", "File path in the draft", required = false),
            ToolParameter("content", "string", "write: the file's whole new content", required = false),
        )
        override val isAction = false

        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val action = args.stringArg("action") ?: return "action required"
            if (action == "list") {
                return PackLayers.contentFiles(stage).keys.sorted()
                    .ifEmpty { listOf("(empty draft)") }
                    .joinToString("\n")
            }
            val rel = args.stringArg("path") ?: return "path required"
            val f = file(rel) ?: return "'$rel' is outside the draft"
            return when (action) {
                "read" -> {
                    if (!f.isRegularFile()) return "no file $rel"
                    val text = f.readText()
                    if (text.length > MAX_READ) text.take(MAX_READ) + "\n... (cut at $MAX_READ chars)" else text
                }
                "write" -> {
                    val content = args.stringArg("content") ?: return "content required"
                    if (content.length > MAX_WRITE) return "too large (${content.length} chars, at most $MAX_WRITE); split it"
                    f.parent.createDirectories()
                    f.writeText(content)
                    "wrote $rel (${content.lines().size} lines)"
                }
                "delete" -> if (Files.deleteIfExists(f)) "deleted $rel" else "no file $rel"
                else -> "unknown action '$action'"
            }
        }
    }

    private inner class ModSourceDev : Tool {
        override val name = ModSourceTool.name
        override val description = ModSourceTool.description + ". mod defaults to $mod"
        override val parameters = ModSourceTool.parameters
        override val isAction = false

        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val effectiveArgs = if (args["mod"] == null && args["action"] != "mods") args + ("mod" to mod) else args
            val out = ModSourceTool.run(effectiveArgs)
            return if (out.length > MAX_READ) out.take(MAX_READ) + "\n... (cut; narrow it down)" else out
        }
    }

    private inner class PackTest : Tool {
        override val name = "packTest"
        override val description = "Check the draft: layout, syntax, what each file registers, clashes, Java prefixes, and whether the " +
            "host members it uses exist and pass the member check. Must PASS before finish(result=promote)"
        override val parameters = emptyList<ToolParameter>()
        override val isAction = false
        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String = runCheck().text()
    }

    private inner class GapInfo : Tool {
        override val name = "gapInfo"
        override val description = "The gap you are working on (what was missing, where it was seen, earlier notes) and $mod's other open gaps"
        override val parameters = emptyList<ToolParameter>()
        override val isAction = false
        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val g = Gaps.get(gap.id) ?: gap
            val others = Gaps.ranked().filter { it.mod == mod && it.id != g.id }.take(8)
            return buildString {
                append("Gap ${g.id} [${g.kind}] ${g.subject}: seen ${g.count}x, blocked a task ${g.blocked.size}x, by ${g.bots.joinToString()}\n")
                g.evidence.forEach { append("  evidence: ${it.text}\n") }
                g.notes.forEach { append("  note: $it\n") }
                if (others.isNotEmpty()) append("Other open gaps of $mod:\n").append(others.joinToString("\n") { "  ${it.id} [${it.kind}] ${it.subject} (${it.count}x)" })
            }.trimEnd()
        }
    }

    private inner class Note : Tool {
        override val name = "note"
        override val description = "Add a note to the gap for whoever works on it next (what you found, what you tried)"
        override val parameters = listOf(ToolParameter("text", "string", "The note"))
        override val isAction = false
        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val text = args.stringArg("text")?.trim()?.takeIf { it.isNotEmpty() } ?: return "text required"
            Gaps.update(gap.id) { it.copy(notes = (it.notes + text.take(500)).takeLast(20)) }
            return "noted"
        }
    }

    private inner class Finish : Tool {
        override val name = "finish"
        override val description = "End this unit of work. promote: the draft is done (packTest must PASS); park: you cannot finish it " +
            "now (say what is missing); wontfix: it is not something a pack can or should do"
        override val parameters = listOf(
            ToolParameter("result", "string", "promote, park or wontfix", enum = listOf("promote", "park", "wontfix")),
            ToolParameter("summary", "string", "One or two sentences: what you changed, or why not"),
        )
        override val isAction = false
        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val result = args.stringArg("result")?.lowercase() ?: return "result required"
            summary = args.stringArg("summary")?.trim().orEmpty()
            when (result) {
                "promote" -> {
                    val report = runCheck()
                    if (!report.ok) return "packTest does not pass; fix it first:\n" + report.text()
                    if (report.summary.any { it.startsWith("No changes") }) return "The draft has no changes; write the files first, or finish(result=park)."
                    outcome = Outcome.PROMOTE
                }
                "park" -> outcome = Outcome.PARK
                "wontfix" -> outcome = Outcome.WONTFIX
                else -> return "result is promote, park or wontfix"
            }
            return "finished: $result"
        }
    }

    companion object {
        const val MAX_READ = 16_000
        const val MAX_WRITE = 64_000
    }
}
