package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

// vineflower types stay out of here so it links without the scripting jar
object ClassDecompiler {
    private val logger = LoggerFactory.getLogger("MindcraftDecompiler")
    const val NOT_INSTALLED = "Decompiling needs the mindcraft-unleashed-scripting jar (it carries Vineflower) in the mods folder."

    val available: Boolean by lazy {
        runCatching { Class.forName("org.jetbrains.java.decompiler.api.Decompiler", false, javaClass.classLoader) }.isSuccess
    }

    fun source(index: CodeIndex, className: String, otherIndexes: () -> List<CodeIndex> = { emptyList() }): Result<String>? {
        val outer = className.substringBefore('$')
        if (index.get(outer) == null) return null
        val cached = Library.cache(index.modId, index.version).resolve("src").resolve(outer.replace('.', '/') + ".java")
        if (Files.isRegularFile(cached)) return runCatching { cached.readText() }
        if (!available) return Result.failure(IllegalStateException(NOT_INSTALLED))
        val classes = index.withNested(outer).mapNotNull { c -> index.bytes(c.name)?.let { c.name.replace('.', '/') to it } }.toMap()
        val loader = javaClass.classLoader
        val library: (String) -> ByteArray? = { internal ->
            val dotted = internal.replace('/', '.')
            index.bytes(dotted)
                ?: otherIndexes().firstNotNullOfOrNull { it.bytes(dotted) }
                ?: loader.getResourceAsStream("$internal.class")?.use { it.readBytes() }
        }
        return runCatching {
            val started = System.currentTimeMillis()
            val text = Vineflower.decompile(classes, library, timeoutSeconds = 10)
            check(text.isNotBlank()) { "Vineflower produced no source for $outer" }
            logger.info("Decompiled {} in {} ms", outer, System.currentTimeMillis() - started)
            runCatching {
                cached.parent.createDirectories()
                cached.writeText(text)
            }
            text
        }
    }

    fun method(source: String, name: String): String? {
        val lines = source.lines()
        val decl = Regex("""^( {4}|\t)(?!return\b)[\w<>\[\]?,. @]*\b${Regex.escape(name)}\(""")
        val parts = mutableListOf<String>()
        var i = 0
        while (i < lines.size) {
            if (!decl.containsMatchIn(lines[i])) {
                i++
                continue
            }
            var start = i
            while (start > 0 && lines[start - 1].trimStart().startsWith("@")) start--
            var depth = 0
            var opened = false
            var end = i
            while (end < lines.size) {
                val l = lines[end].replace(Regex("\"(\\\\.|[^\"\\\\])*\""), "\"\"")
                depth += l.count { it == '{' } - l.count { it == '}' }
                if (l.contains('{')) opened = true
                if ((opened && depth <= 0) || (!opened && l.trimEnd().endsWith(";"))) break
                end++
            }
            parts += lines.subList(start, minOf(end + 1, lines.size)).joinToString("\n")
            i = end + 1
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n\n")
    }
}
