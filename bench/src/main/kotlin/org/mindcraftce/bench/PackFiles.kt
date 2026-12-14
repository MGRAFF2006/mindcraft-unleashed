package org.mindcraftce.bench

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.writeText

class PackFiles(private val root: Path) {
    private val written = mutableListOf<Path>()
    private val created = mutableListOf<Path>()

    fun install(files: Map<String, String>) {
        for ((rel, content) in files) {
            val target = root.resolve(rel).normalize()
            require(target.startsWith(root)) { "pack file '$rel' leaves mindcraft/mods" }
            var dir = target.parent
            val newDirs = mutableListOf<Path>()
            while (dir != null && dir.startsWith(root) && !dir.exists()) {
                newDirs.add(dir)
                dir = dir.parent
            }
            target.parent.createDirectories()
            created.addAll(newDirs.reversed())
            if (target.exists()) Files.move(target, backup(target), StandardCopyOption.REPLACE_EXISTING)
            target.writeText(content)
            written.add(target)
        }
    }

    fun restore() {
        for (f in written.reversed()) {
            f.deleteIfExists()
            backup(f).takeIf { it.exists() }?.let { Files.move(it, f) }
        }
        for (d in created.reversed()) runCatching { Files.deleteIfExists(d) }
        written.clear()
        created.clear()
    }

    val isEmpty: Boolean get() = written.isEmpty()

    private fun backup(f: Path) = f.resolveSibling("${f.fileName}.bench-backup")
}
