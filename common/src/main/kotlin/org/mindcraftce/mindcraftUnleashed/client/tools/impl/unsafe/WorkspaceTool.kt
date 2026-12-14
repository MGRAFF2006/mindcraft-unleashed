package org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.config.WorkspaceConfig
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

class Workspace(val root: Path, private val cfg: WorkspaceConfig) {
    class Refused(message: String) : Exception(message)

    fun space(scope: String, serverKey: String?): Path {
        val dir = when (scope) {
            "global" -> root.resolve("global")
            "server" -> root.resolve("servers").resolve(serverKey ?: throw Refused("not on a server or in a world, use scope=global"))
            else -> throw Refused("scope is global or server")
        }
        if (!dir.exists()) {
            dir.createDirectories()
            dir.resolve(MEMORY).writeText(memoryTemplate(if (scope == "global") "everything, on every server" else "the server or world '$serverKey'"))
        }
        return dir
    }

    fun resolve(space: Path, relative: String?): Path {
        val rel = relative?.trim()?.replace('\\', '/')?.trimStart('/')?.ifEmpty { null } ?: return space
        if (rel.split('/').any { it == ".." }) throw Refused("'..' is not allowed")
        val p = space.resolve(rel).normalize()
        if (!p.startsWith(space)) throw Refused("$rel is outside the workspace")
        // a symlink anywhere on the way could point out of the space
        var cur: Path? = p
        while (cur != null && cur != space) {
            if (Files.isSymbolicLink(cur)) throw Refused("$rel goes through a link")
            cur = cur.parent
        }
        return p
    }

    fun tree(dir: Path, max: Int = 200): String {
        val lines = mutableListOf<String>()
        Files.walk(dir).use { s ->
            s.filter { it != dir }.sorted().limit(max.toLong()).forEach { p ->
                val depth = dir.relativize(p).nameCount - 1
                lines += "  ".repeat(depth) + p.name + if (p.isDirectory()) "/" else " (${Files.size(p)}B)"
            }
        }
        return lines.joinToString("\n").ifEmpty { "(empty)" }
    }

    fun write(file: Path, text: String, append: Boolean) {
        val bytes = text.toByteArray(Charsets.UTF_8).size.toLong()
        val after = (if (append && file.exists()) Files.size(file) else 0L) + bytes
        if (after > cfg.maxFileKb.toLong() * 1024) throw Refused("the file would be ${after / 1024}KB; the limit is ${cfg.maxFileKb}KB")
        val used = usedBytes() - (if (file.exists() && !append) Files.size(file) else 0L)
        if (used + bytes > cfg.maxTotalMb.toLong() * 1024 * 1024) throw Refused("the workspace is full (${cfg.maxTotalMb}MB)")
        file.parent.createDirectories()
        if (append && file.exists()) Files.writeString(file, text, StandardOpenOption.APPEND) else file.writeText(text)
    }

    private fun usedBytes(): Long = if (!root.exists()) 0 else Files.walk(root).use { s ->
        s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.mapToLong { Files.size(it) }.sum()
    }

    companion object {
        const val MEMORY = "memory.md"

        fun memoryTemplate(what: String) = """
            |# Memory
            |Your notes for $what. You read this whenever you open this space, so keep it short and current:
            |what you are working on, where things are, what you learned, what to do next time.
            |
            |## Folder structure
            |- memory.md: this file
            |
            |## Notes
            |""".trimMargin()

        fun serverKey(host: String?, worldName: String?): String? {
            val raw = when {
                host != null -> {
                    val h = host.substringBeforeLast(':').trim('[', ']').lowercase()
                    val port = host.substringAfterLast(':', "").toIntOrNull()
                    val local = h == "localhost" || h.startsWith("127.") || h.startsWith("192.168.") || h.startsWith("10.") ||
                        Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(h) || h == "::1"
                    // a lan world gets a new port every time it's opened
                    when {
                        local -> "lan-$h"
                        port != null && port != 25565 -> "${h}_$port"
                        else -> h
                    }
                }
                worldName != null -> "world-$worldName"
                else -> return null
            }
            return raw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        }
    }
}

object WorkspaceTool : Tool {
    override val name = "workspace"
    override val description = "UNSAFE (enabled by your owner): your own folder on this computer that persists across sessions. " +
        "scope=server (a folder for this server or world) or global (shared by all). action=open first: it shows memory.md " +
        "(your notes for that space) and the files. Then list, read, write, append, delete (path relative to the space). " +
        "Save code there as .js and run it later with runScript(file=..., scope=...). Keep memory.md up to date: what is " +
        "where, what you learned, what to do next."
    override val parameters = listOf(
        ToolParameter("action", "string", "open, list, read, write, append or delete",
            enum = listOf("open", "list", "read", "write", "append", "delete")),
        ToolParameter("scope", "string", "server (default) or global", required = false, enum = listOf("server", "global")),
        ToolParameter("path", "string", "file or folder inside the space, like notes/base.md or scripts/farm.js", required = false),
        ToolParameter("content", "string", "text to write or append", required = false),
    )
    override val isAction = false

    private val opened = ConcurrentHashMap.newKeySet<String>()

    fun resetSession() = opened.clear()

    fun workspace(agent: Agent): Workspace {
        val cfg = agent.config.unsafe.workspace
        val root = cfg.dir.trim().ifEmpty { null }?.let { Path.of(it) } ?: Platform.INSTANCE.gameDir.resolve("mindcraft/workspace")
        return Workspace(root.toAbsolutePath().normalize(), cfg)
    }

    suspend fun serverKey(agent: Agent): String? = onMainThread {
        val mc = agent.client
        Workspace.serverKey(mc.currentServer?.ip, mc.singleplayerServer?.worldData?.levelName)
    }

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val cfg = agent.config.unsafe.workspace
        if (!cfg.enabled) return "workspace is off (unsafe.workspace.enabled)"
        val action = args.stringArg("action")?.lowercase() ?: return "action is required"
        val scope = args.stringArg("scope")?.lowercase() ?: "server"
        return try {
            val ws = workspace(agent)
            val key = serverKey(agent)
            val space = ws.space(scope, key)
            val label = if (scope == "global") "global" else "server '$key'"
            val path = args.stringArg("path")
            // first touch of a space in a session shows its memory so the notes never get skipped
            val memory = if (opened.add(space.toString()) && action != "open") "[memory.md of the $label space]\n" + space.resolve(Workspace.MEMORY).readText().trim() + "\n\n" else ""
            memory + when (action) {
                "open" -> {
                    opened.add(space.toString())
                    "Workspace $label ($space)\n--- memory.md ---\n" + space.resolve(Workspace.MEMORY).readText().trim() +
                        "\n--- files ---\n" + ws.tree(space)
                }
                "list" -> ws.resolve(space, path).let { if (it.isDirectory()) ws.tree(it) else "${path ?: "."} is not a folder" }
                "read" -> {
                    val f = ws.resolve(space, path ?: return "path is required")
                    if (!f.isRegularFile()) "No file $path" else f.readText().let { if (it.length > 60_000) it.take(60_000) + "\n...(cut)" else it }
                }
                "write", "append" -> {
                    val f = ws.resolve(space, path ?: return "path is required")
                    if (f.isDirectory()) return "$path is a folder"
                    ws.write(f, args.stringArg("content") ?: return "content is required", append = action == "append")
                    "${if (action == "write") "Wrote" else "Appended to"} $path (${Files.size(f)}B)"
                }
                "delete" -> {
                    val f = ws.resolve(space, path ?: return "path is required")
                    when {
                        f == space -> "Will not delete the whole space"
                        f.name == Workspace.MEMORY && f.parent == space -> "memory.md stays; rewrite it instead"
                        f.isDirectory() -> {
                            f.toFile().deleteRecursively()
                            "Deleted folder $path"
                        }
                        f.exists() -> {
                            Files.delete(f)
                            "Deleted $path"
                        }
                        else -> "No file $path"
                    }
                }
                else -> "Unknown action '$action' (open, list, read, write, append, delete)"
            }
        } catch (e: Workspace.Refused) {
            "Refused: ${e.message}"
        }
    }
}
