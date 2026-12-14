package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class LayerChange(
    val version: Int,
    val time: Long,
    val kind: String,
    val files: List<String>,
    val reason: String,
    val gap: String? = null,
    val by: String = "packdev",
)

// versioned bot layer packs under <library>/packs/<modid>/ with history, diffs and staging copies
object PackLayers {
    const val KEEP = 20
    const val CHANGELOG = "CHANGELOG.jsonl"
    const val DIFF = "CHANGE.diff"
    private const val VERSION = "VERSION"
    private const val MOD_VERSION = "MOD_VERSION"
    private val META = setOf(CHANGELOG, VERSION, MOD_VERSION, ModPack.STORE_FILE)

    fun root(): Path = Library.root.resolve("packs")
    fun live(modId: String): Path = root().resolve(modId)
    private fun history(modId: String): Path = Library.root.resolve("history").resolve(modId)
    private fun stagingRoot(modId: String): Path = Library.root.resolve("staging").resolve(modId)

    fun version(modId: String): Int = live(modId).resolve(VERSION).takeIf { it.isRegularFile() }?.readText()?.trim()?.toIntOrNull() ?: 0

    fun modVersion(modId: String): String? = live(modId).resolve(MOD_VERSION).takeIf { it.isRegularFile() }?.readText()?.trim()

    fun changelog(modId: String): List<LayerChange> {
        val f = live(modId).resolve(CHANGELOG)
        if (!f.isRegularFile()) return emptyList()
        return f.readLines().mapNotNull { runCatching { LenientJson.decodeFromString(LayerChange.serializer(), it) }.getOrNull() }
    }

    fun historyVersions(modId: String): List<Int> =
        history(modId).takeIf { it.isDirectory() }?.listDirectoryEntries()?.mapNotNull { it.name.toIntOrNull() }?.sorted().orEmpty()

    fun historyDiff(modId: String, version: Int): String? =
        history(modId).resolve(version.toString()).resolve(DIFF).takeIf { it.isRegularFile() }?.readText()

    @Synchronized
    fun stage(modId: String): Path {
        val dir = stagingRoot(modId).resolve("${version(modId) + 1}-${System.currentTimeMillis()}")
        dir.createDirectories()
        copyContent(live(modId), dir)
        return dir
    }

    fun discardStaging(dir: Path) {
        if (dir.startsWith(Library.root.resolve("staging"))) deleteTree(dir)
    }

    @Synchronized
    fun promote(modId: String, staged: Path, reason: String, gap: String? = null, by: String = "packdev", modVersion: String? = null): Int? {
        val live = live(modId)
        val changes = diff(live, staged)
        if (changes.isEmpty()) return null
        val next = version(modId) + 1
        val incoming = Files.createTempDirectory(root().also { it.createDirectories() }, ".incoming-$modId")
        copyContent(staged, incoming)
        live.resolve(ModPack.STORE_FILE).takeIf { it.isRegularFile() }?.let { Files.copy(it, incoming.resolve(ModPack.STORE_FILE)) }
        live.resolve(CHANGELOG).takeIf { it.isRegularFile() }?.let { Files.copy(it, incoming.resolve(CHANGELOG)) }
        (modVersion ?: modVersion(modId))?.let { incoming.resolve(MOD_VERSION).writeText(it) }
        replaceLive(modId, incoming, next, changes)
        append(modId, LayerChange(next, System.currentTimeMillis(), "promote", changes.map { it.path }, reason, gap, by))
        return next
    }

    fun previousContent(modId: String, path: String): ByteArray? {
        val current = live(modId).resolve(path).takeIf { it.isRegularFile() }?.readBytes()
        return historyVersions(modId).asReversed().asSequence()
            .map { history(modId).resolve(it.toString()).resolve(path) }
            .mapNotNull { f -> f.takeIf { it.isRegularFile() }?.readBytes() }
            .firstOrNull { !it.contentEquals(current) }
    }

    @Synchronized
    fun rollbackFile(modId: String, path: String, reason: String, gap: String? = null, by: String = "health"): Int? {
        val live = live(modId)
        val current = live.resolve(path).takeIf { it.isRegularFile() }?.readBytes()
        val older = historyVersions(modId).asReversed().asSequence()
            .map { history(modId).resolve(it.toString()).resolve(path) }
            .map { f -> f.takeIf { it.isRegularFile() }?.readBytes() }
            .firstOrNull { !it.contentEquals(current) }
        if (current == null && older == null) return null
        val next = version(modId) + 1
        val incoming = Files.createTempDirectory(root().also { it.createDirectories() }, ".incoming-$modId")
        copyContent(live, incoming, keepMeta = true)
        val target = incoming.resolve(path)
        if (older == null) {
            Files.deleteIfExists(target)
        } else {
            target.parent.createDirectories()
            Files.write(target, older)
        }
        val changes = diff(live, incoming)
        replaceLive(modId, incoming, next, changes)
        append(modId, LayerChange(next, System.currentTimeMillis(), if (older == null) "remove" else "rollback", listOf(path), reason, gap, by))
        return next
    }

    @Synchronized
    fun removeFiles(modId: String, paths: List<String>, reason: String, by: String = "update"): Int? {
        val live = live(modId)
        val present = paths.filter { live.resolve(it).isRegularFile() }
        if (present.isEmpty()) return null
        val next = version(modId) + 1
        val incoming = Files.createTempDirectory(root().also { it.createDirectories() }, ".incoming-$modId")
        copyContent(live, incoming, keepMeta = true)
        present.forEach { Files.deleteIfExists(incoming.resolve(it)) }
        replaceLive(modId, incoming, next, diff(live, incoming))
        append(modId, LayerChange(next, System.currentTimeMillis(), "remove", present, reason, null, by))
        return next
    }

    private fun replaceLive(modId: String, incoming: Path, next: Int, changes: List<FileChange>) {
        val live = live(modId)
        incoming.resolve(VERSION).writeText(next.toString())
        if (live.isDirectory()) {
            val old = history(modId).resolve(version(modId).toString())
            deleteTree(old)
            old.parent.createDirectories()
            Files.move(live, old, StandardCopyOption.ATOMIC_MOVE)
            old.resolve(DIFF).writeText(changes.joinToString("\n") { it.text })
        } else {
            live.parent.createDirectories()
        }
        Files.move(incoming, live, StandardCopyOption.ATOMIC_MOVE)
        historyVersions(modId).dropLast(KEEP).forEach { deleteTree(history(modId).resolve(it.toString())) }
    }

    private fun append(modId: String, change: LayerChange) {
        val f = live(modId).resolve(CHANGELOG)
        Files.writeString(f, LenientJson.encodeToString(LayerChange.serializer(), change) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }

    data class FileChange(val path: String, val kind: String, val text: String)

    fun diff(from: Path, to: Path): List<FileChange> {
        val a = contentFiles(from)
        val b = contentFiles(to)
        return (a.keys + b.keys).sorted().mapNotNull { rel ->
            val x = a[rel]?.readBytes()
            val y = b[rel]?.readBytes()
            when {
                x != null && y != null && x.contentEquals(y) -> null
                x == null -> FileChange(rel, "added", lineDiff(rel, emptyList(), String(y!!).lines()))
                y == null -> FileChange(rel, "removed", lineDiff(rel, String(x).lines(), emptyList()))
                else -> FileChange(rel, "changed", lineDiff(rel, String(x).lines(), String(y).lines()))
            }
        }
    }

    fun contentFiles(dir: Path): Map<String, Path> {
        if (!dir.isDirectory()) return emptyMap()
        return Files.walk(dir).use { s ->
            s.filter { it.isRegularFile() }.toList()
                .associateBy { dir.relativize(it).invariantSeparatorsPathString }
                .filterKeys { it !in META && !it.startsWith(".") }
        }
    }

    private fun copyContent(from: Path, to: Path, keepMeta: Boolean = false) {
        if (!from.isDirectory()) return
        Files.walk(from).use { s ->
            for (f in s.filter { it.isRegularFile() }.toList()) {
                val rel = from.relativize(f).invariantSeparatorsPathString
                if (!keepMeta && rel in META) continue
                val target = to.resolve(rel)
                target.parent.createDirectories()
                Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    fun deleteTree(dir: Path) {
        if (!dir.exists()) return
        Files.walk(dir).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
    }

    fun lineDiff(name: String, a: List<String>, b: List<String>): String {
        val header = "--- a/$name\n+++ b/$name"
        if (a.size * b.size > 4_000_000) return "$header\n(file replaced: ${a.size} -> ${b.size} lines)"
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) {
            for (j in b.indices.reversed()) {
                lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        val ops = mutableListOf<String>()
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            when {
                i < a.size && j < b.size && a[i] == b[j] -> {
                    ops += " ${a[i]}"
                    i++
                    j++
                }
                i < a.size && (j == b.size || lcs[i + 1][j] >= lcs[i][j + 1]) -> {
                    ops += "-${a[i]}"
                    i++
                }
                else -> {
                    ops += "+${b[j]}"
                    j++
                }
            }
        }
        val keep = BooleanArray(ops.size)
        ops.forEachIndexed { k, op ->
            if (op[0] != ' ') {
                for (c in maxOf(0, k - 2)..minOf(ops.size - 1, k + 2)) {
                    keep[c] = true
                }
            }
        }
        val out = StringBuilder(header)
        var skipped = false
        ops.forEachIndexed { k, op ->
            if (keep[k]) {
                if (skipped) out.append("\n@@")
                out.append('\n').append(op)
                skipped = false
            } else {
                skipped = true
            }
        }
        return out.toString()
    }
}
