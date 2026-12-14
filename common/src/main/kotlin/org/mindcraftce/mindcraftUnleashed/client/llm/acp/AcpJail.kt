package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import java.nio.file.Files
import java.nio.file.Path

data class AcpJail(val writeRoot: Path, val readRoots: List<Path> = emptyList()) {
    private fun real(p: Path): Path {
        val abs = p.toAbsolutePath().normalize()
        // resolve symlinks through the nearest existing parent for paths that don't exist yet
        var existing: Path? = abs
        while (existing != null && !Files.exists(existing)) existing = existing.parent
        val base = existing?.let { runCatching { it.toRealPath() }.getOrNull() } ?: return abs
        return base.resolve(existing.relativize(abs)).normalize()
    }

    private fun under(p: Path, root: Path) = real(p).startsWith(real(root))

    fun canWrite(path: Path): Boolean = under(path, writeRoot)

    fun canRead(path: Path): Boolean = canWrite(path) || readRoots.any { under(path, it) }
}
