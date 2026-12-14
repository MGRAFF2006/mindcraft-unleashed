package org.mindcraftce.mindcraftUnleashed.core.runtime

import kotlinx.serialization.KSerializer
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions

class AgentFiles(val dir: Path) {
    fun <T> read(name: String, serializer: KSerializer<T>): T? {
        val path = resolve(name)
        return if (Files.exists(path)) FileJson.decodeFromString(serializer, Files.readString(path)) else null
    }

    fun <T> write(name: String, serializer: KSerializer<T>, value: T) = writePrivate(resolve(name), FileJson.encodeToString(serializer, value))

    fun child(name: String): AgentFiles = AgentFiles(resolve(name))

    fun resolve(name: String): Path {
        require(name.matches(SAFE_NAME)) { "Invalid file name '$name'" }
        return dir.resolve(name)
    }

    fun writePrivate(path: Path, text: String) {
        val parent = path.parent
        Files.createDirectories(parent)
        val attributes = if ("posix" in parent.fileSystem.supportedFileAttributeViews())
            arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()
        val temp = Files.createTempFile(parent, ".unleashed-", ".tmp", *attributes)
        try {
            Files.writeString(temp, text)
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        val SAFE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}")
    }
}
