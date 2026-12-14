package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import java.nio.file.Path

object Library {
    @Volatile var overrideRoot: Path? = null

    val root: Path
        get() = overrideRoot ?: System.getenv("MINDCRAFT_LIBRARY")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
            ?: Platform.INSTANCE.gameDir.resolve("mindcraft").resolve("library")

    fun cache(modId: String, version: String): Path = root.resolve("cache").resolve(safe(modId)).resolve(safe(version))

    fun cacheVersions(modId: String): Path = root.resolve("cache").resolve(safe(modId))

    fun safe(s: String): String = s.replace(Regex("[^A-Za-z0-9_.+-]"), "_").ifEmpty { "_" }
}
