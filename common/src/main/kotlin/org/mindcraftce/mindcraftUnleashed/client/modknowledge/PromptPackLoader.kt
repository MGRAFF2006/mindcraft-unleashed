package org.mindcraftce.mindcraftUnleashed.client.modknowledge

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

object PromptPackLoader {
    private val logger = LoggerFactory.getLogger("MindcraftPromptPacks")
    // cached by (file, mtime) since this runs on every brain prompt build, so live edits still pick up
    private var cachedKey: List<Pair<Path, Long>>? = null
    private var cachedText: String = ""

    fun load(gameDir: Path): String {
        val packDir = gameDir.resolve("config").resolve("mindcraft").resolve("prompt-packs")
        if (!packDir.exists()) return ""
        return try {
            val entries = packDir.listDirectoryEntries("*.md").sorted()
            val key = entries.map { it to it.getLastModifiedTime().toMillis() }
            synchronized(this) {
                if (key != cachedKey) {
                    cachedText = entries.joinToString("\n\n") { it.readText() }
                    cachedKey = key
                }
                cachedText
            }
        } catch (e: IOException) {
            logger.warn("Failed to load prompt packs from {}: {}", packDir, e.toString())
            ""
        }
    }
}
