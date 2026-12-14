package org.mindcraftce.mindcraftUnleashed.core.agent

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.*

class PromptFiles(private val promptDir: Path) {
    private val logger = LoggerFactory.getLogger("MindcraftPrompts")

    private data class Cached(val mtime: Long, val text: String)
    private val cache = ConcurrentHashMap<String, Cached>()

    // sha-256 of last written defaults so untouched files refresh without overwriting user edits
    private val manifestFile = promptDir.resolve(".prompt-default-hashes")

    init {
        promptDir.createDirectories()
        syncDefaults()
    }

    fun load(name: String): String {
        val file = promptDir.resolve("$name.txt")
        if (!file.exists()) return getDefault(name)
        val mtime = file.getLastModifiedTime().toMillis()
        cache[name]?.takeIf { it.mtime == mtime }?.let { return it.text }
        val text = file.readText().trim()
        cache[name] = Cached(mtime, text)
        return text
    }

    fun editedNames(): List<String> = NAMES.filter { name ->
        val file = promptDir.resolve("$name.txt")
        if (!file.exists()) return@filter false
        val onDisk = try {
            file.readText().trim()
        } catch (e: IOException) {
            logger.warn("Failed to read prompt file {}: {}", file, e.message)
            null
        }
        onDisk != getDefault(name)
    }

    private fun syncDefaults() {
        val manifest = loadManifest()
        var manifestChanged = false
        for (name in NAMES) {
            val content = getDefault(name) + "\n"
            val curHash = sha256(content)
            val file = promptDir.resolve("$name.txt")
            if (!file.exists()) {
                file.writeText(content)
                manifest[name] = curHash
                manifestChanged = true
                logger.info("Created default prompt file: $file")
                continue
            }
            if (manifest[name] == curHash) continue
            val fileHash = sha256(file.readText())
            when {
                manifest[name] != null && manifest[name] == fileHash -> {
                    file.writeText(content)
                    cache.remove(name)
                    manifest[name] = curHash
                    manifestChanged = true
                    logger.info("Refreshed prompt file to updated default: $file")
                }
                manifest[name] == null && fileHash == curHash -> {
                    manifest[name] = curHash
                    manifestChanged = true
                }
                manifest[name] == null -> {
                    logger.warn("On-disk prompt '$name.txt' shadows an updated built-in default. " +
                        "Delete $file to regenerate it with the latest content, or keep your customization.")
                }
                else -> {} // user edited
            }
        }
        if (manifestChanged) saveManifest(manifest)
    }

    private fun loadManifest(): MutableMap<String, String> {
        if (!manifestFile.exists()) return mutableMapOf()
        return try {
            manifestFile.readLines().mapNotNull { line ->
                val i = line.indexOf('=')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap(mutableMapOf())
        } catch (e: IOException) {
            logger.warn("Failed to read prompt-defaults manifest: {}", e.message)
            mutableMapOf()
        }
    }

    private fun saveManifest(manifest: Map<String, String>) {
        try {
            manifestFile.writeText(manifest.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
        } catch (e: IOException) {
            logger.warn("Failed to write prompt-defaults manifest: {}", e.message)
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun getDefault(name: String): String = DEFAULTS.getOrPut(name) {
        PromptFiles::class.java.getResourceAsStream("/assets/mindcraft-unleashed/prompts/$name.txt")
            ?.use { it.readBytes().toString(Charsets.UTF_8).trim() } ?: ""
    }

    companion object {
        val NAMES = listOf(
            "system", "character", "navigation-tips", "resource-chains", "coding",
            "safety", "goal-guide", "rules", "task-rules", "rp-agent",
            "brain-system", "brain-helper", "social-agent", "reflector"
        )
        private val DEFAULTS = ConcurrentHashMap<String, String>()
    }
}
