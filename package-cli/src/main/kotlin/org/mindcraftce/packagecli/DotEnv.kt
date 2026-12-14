package org.mindcraftce.packagecli

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText

object DotEnv {
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val OWNER_ONLY = PosixFilePermissions.fromString("rw-------")

    fun parse(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        text.lineSequence().forEachIndexed { i, raw ->
            val line = raw.trim().removePrefix("﻿")
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val body = line.removePrefix("export ").trimStart()
            val eq = body.indexOf('=')
            if (eq <= 0) throw IllegalArgumentException("line ${i + 1}: expected NAME=value")
            val name = body.substring(0, eq).trim()
            if (!NAME.matches(name)) throw IllegalArgumentException("line ${i + 1}: '$name' is not a variable name")
            out[name] = value(body.substring(eq + 1).trim(), i + 1)
        }
        return out
    }

    private fun value(v: String, line: Int): String = when {
        v.startsWith("'") -> {
            val end = v.indexOf('\'', 1)
            if (end < 0) throw IllegalArgumentException("line $line: unterminated single quote")
            v.substring(1, end)
        }
        v.startsWith("\"") -> {
            val sb = StringBuilder()
            var i = 1
            var closed = false
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    sb.append(
                        when (val n = v[i + 1]) {
                            'n' -> '\n'
                            't' -> '\t'
                            'r' -> '\r'
                            else -> n
                        }
                    )
                    i += 2
                    continue
                }
                if (c == '"') {
                    closed = true
                    break
                }
                sb.append(c)
                i++
            }
            if (!closed) throw IllegalArgumentException("line $line: unterminated double quote")
            sb.toString()
        }
        else -> {
            val hash = Regex("\\s#").find(v)?.range?.first
            (if (hash != null) v.substring(0, hash) else v).trim()
        }
    }

    fun read(file: Path): Map<String, String> {
        if (!file.exists()) return emptyMap()
        return try {
            parse(file.readText())
        } catch (e: IllegalArgumentException) {
            throw PackageException("$file: ${e.message}")
        }
    }

    fun quote(value: String): String =
        if (value.isNotEmpty() && value.all { it.isLetterOrDigit() || it in "_-.:/@+,=" }) value
        else "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    fun isName(name: String) = NAME.matches(name)

    fun update(file: Path, entries: Map<String, String?>, header: String? = null) {
        val lines = if (file.exists()) file.readText().lines().dropLastWhile { it.isEmpty() }.toMutableList<String?>()
        else header?.lines()?.map<String, String?> { "# $it" }?.toMutableList() ?: mutableListOf()
        val pending = LinkedHashMap(entries)
        for (i in lines.indices) {
            val name = lines[i]!!.trim().removePrefix("export ").substringBefore('=').trim()
            if (pending.containsKey(name)) lines[i] = pending.remove(name)?.let { "$name=${quote(it)}" }
        }
        pending.forEach { (k, v) -> if (v != null) lines += "$k=${quote(v)}" }
        Files.createDirectories(file.toAbsolutePath().parent)
        if (!file.exists()) createPrivate(file)
        Files.writeString(file, lines.filterNotNull().joinToString("\n", postfix = "\n"))
        restrict(file)
    }

    private fun createPrivate(file: Path) {
        if (Files.getFileAttributeView(file.toAbsolutePath().parent, PosixFileAttributeView::class.java) != null) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
        } else Files.createFile(file)
    }

    // null on non-posix filesystems like windows
    fun isPrivate(file: Path): Boolean? {
        val view = Files.getFileAttributeView(file, PosixFileAttributeView::class.java) ?: return null
        val perms = view.readAttributes().permissions()
        return perms.none { it in setOf(PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE) }
    }

    fun restrict(file: Path) {
        Files.getFileAttributeView(file, PosixFileAttributeView::class.java)?.setPermissions(OWNER_ONLY)
    }
}
