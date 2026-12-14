package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.KSerializer
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.createDirectories
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

class LockedJson<T>(private val name: String, private val serializer: KSerializer<T>, private val empty: () -> T) {
    fun file(): Path = Library.root.resolve(name)

    fun read(): T {
        val f = file()
        if (!f.isRegularFile()) return empty()
        return runCatching { LenientJson.decodeFromString(serializer, f.readText()) }.getOrElse { empty() }
    }

    fun lastModified(): Long = file().takeIf { it.isRegularFile() }?.getLastModifiedTime()?.toMillis() ?: 0

    @Synchronized
    fun <R> modify(change: (T) -> Pair<T, R>): R {
        val f = file()
        f.parent.createDirectories()
        FileChannel.open(f.resolveSibling("${f.fileName}.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { ch ->
            ch.lock().use {
                val (next, out) = change(read())
                val tmp = f.resolveSibling("${f.fileName}.tmp")
                Files.writeString(tmp, FileJson.encodeToString(serializer, next))
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return out
            }
        }
    }
}
