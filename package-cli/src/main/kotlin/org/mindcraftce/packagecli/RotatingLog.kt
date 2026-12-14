package org.mindcraftce.packagecli

import java.io.Closeable
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize

class RotatingLog(val file: Path, private val maxBytes: Long = 10L * 1024 * 1024, private val keep: Int = 5) : Closeable {
    private var out: OutputStream? = null
    private var size = 0L

    @Synchronized
    fun write(bytes: ByteArray, off: Int = 0, len: Int = bytes.size) {
        var o = out ?: open()
        if (size > 0 && size + len > maxBytes) {
            rotate()
            o = open()
        }
        o.write(bytes, off, len)
        o.flush()
        size += len
    }

    fun line(text: String) = write("${LocalDateTime.now().format(STAMP)} $text\n".toByteArray())

    fun stream(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = this@RotatingLog.write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) = this@RotatingLog.write(b, off, len)
    }

    @Synchronized
    override fun close() {
        out?.close()
        out = null
    }

    private fun open(): OutputStream {
        Files.createDirectories(file.toAbsolutePath().parent)
        size = if (file.exists()) file.fileSize() else 0
        return Files.newOutputStream(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND).also { out = it }
    }

    private fun rotate() {
        close()
        rotated(keep).deleteIfExists()
        for (i in keep - 1 downTo 1) {
            val from = rotated(i)
            if (from.exists()) Files.move(from, rotated(i + 1), StandardCopyOption.REPLACE_EXISTING)
        }
        if (file.exists()) Files.move(file, rotated(1), StandardCopyOption.REPLACE_EXISTING)
        size = 0
    }

    private fun rotated(i: Int): Path = file.resolveSibling("${file.fileName}.$i")

    companion object {
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
