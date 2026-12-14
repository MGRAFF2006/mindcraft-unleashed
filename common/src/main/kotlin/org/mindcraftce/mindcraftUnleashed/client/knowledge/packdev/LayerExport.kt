package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModData
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

// zips a bot layer for sharing and scans it for copied mod text or injection
object LayerExport {
    private const val MIN_COPY = 40
    private val LITERAL = Regex("\"((?:\\\\.|[^\"\\\\]){$MIN_COPY,})\"|'((?:\\\\.|[^'\\\\]){$MIN_COPY,})'|`([^`]{$MIN_COPY,})`")
    private val COMMENT = Regex("//(.{$MIN_COPY,})|/\\*([\\s\\S]{$MIN_COPY,}?)\\*/")
    private val INJECTION = listOf(
        Regex("(?i)ignore (all |the )?(previous|prior|above) (instructions|messages)"),
        Regex("(?i)\\byou are now\\b"),
        Regex("(?i)</?(system|assistant|user)>"),
        Regex("(?i)\\b(api[_ -]?key|password|secret token)\\b"),
        Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200B-\\u200F]"),
        Regex("[A-Za-z0-9+/=]{200,}"),
    )

    data class Flag(val file: String, val line: Int, val why: String, val text: String)

    fun scrub(mod: String, version: String?): List<Flag> {
        val live = PackLayers.live(mod)
        val reference = buildString {
            val src = version?.let { Library.cache(mod, it).resolve("src") }?.takeIf { it.isDirectory() }
            if (src != null) {
                Files.walk(src).use { stream ->
                    stream.filter { it.toString().endsWith(".java") }.forEach { file ->
                        append(runCatching { file.readText() }.getOrDefault("")).append('\n')
                    }
                }
            }
            ModData.langEntries(mod).values.forEach { append(it).append('\n') }
        }.lowercase()
        val flags = mutableListOf<Flag>()
        for ((rel, f) in PackLayers.contentFiles(live)) {
            val text = runCatching { f.readText() }.getOrDefault("")
            val lines = text.lines()
            fun lineOf(index: Int) = text.substring(0, index).count { it == '\n' } + 1
            if (rel.endsWith(".js")) {
                for (m in LITERAL.findAll(text) + COMMENT.findAll(text)) {
                    val body = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.trim() ?: continue
                    if (body.length >= MIN_COPY && body.lowercase() in reference) {
                        flags += Flag(rel, lineOf(m.range.first), "copied from the mod's code or strings", body.take(120))
                    }
                }
            }
            if (rel.endsWith(".md")) {
                lines.forEachIndexed { i, l ->
                    val trimmed = l.trim()
                    if (trimmed.length >= MIN_COPY && trimmed.lowercase() in reference) {
                        flags += Flag(rel, i + 1, "copied from the mod's strings or code", trimmed.take(120))
                    }
                }
            }
            lines.forEachIndexed { i, l ->
                if (INJECTION.any { it.containsMatchIn(l) }) {
                    flags += Flag(rel, i + 1, "text a model could take as an instruction, or a secret", l.trim().take(120))
                }
            }
        }
        return flags
    }

    fun write(mod: String, madeFor: String?): Path {
        val live = PackLayers.live(mod)
        val version = PackLayers.version(mod)
        val out = Library.root.resolve("exports").also { it.createDirectories() }.resolve("$mod-v$version.zip")
        ZipOutputStream(Files.newOutputStream(out)).use { zip ->
            zip.putNextEntry(ZipEntry("bundle.json"))
            val metadata = buildJsonObject {
                put("modid", mod)
                put("version", version)
                madeFor?.let { put("modVersion", it) }
                put("created", System.currentTimeMillis())
                put("trust", "untrusted")
                put("source", "pack developer (bot layer)")
            }
            zip.write(metadata.toString().toByteArray())
            zip.closeEntry()
            for ((rel, f) in PackLayers.contentFiles(live).toSortedMap()) {
                zip.putNextEntry(ZipEntry("packs/$mod/$rel"))
                Files.copy(f, zip)
                zip.closeEntry()
            }
        }
        return out
    }
}
