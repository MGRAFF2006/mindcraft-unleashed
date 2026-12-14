package org.mindcraftce.packagecli

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import kotlin.io.path.exists
import kotlin.io.path.readText

class WebSecurity(private val token: String?, private val allowedHosts: Set<String>?) {
    data class Request(val method: String, val path: String, val headers: Map<String, String>)

    data class Denied(val status: Int, val message: String)

    fun check(r: Request): Denied? {
        val host = r.headers["host"]?.lowercase()
        if (allowedHosts != null && host !in allowedHosts) return Denied(403, "unexpected Host header; open the address mindcraft web printed")
        if (r.method != "GET" && r.method != "HEAD") {
            val fetchSite = r.headers["sec-fetch-site"]
            if (fetchSite != null && fetchSite != "same-origin" && fetchSite != "none") {
                return Denied(403, "cross-site request refused")
            }
            val origin = r.headers["origin"]
            if (origin != null && (host == null || origin.lowercase() !in setOf("http://$host", "https://$host"))) {
                return Denied(403, "cross-origin request refused")
            }
            val type = r.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()
            val jar = r.path == "/api/mods/upload" && type in JAR_TYPES
            if (type != "application/json" && !jar) return Denied(415, "send application/json")
        }
        if (token != null && r.path.startsWith("/api/") && r.path != "/api/session" && !authorized(r.headers)) return Denied(401, "token required")
        return null
    }

    fun authorized(headers: Map<String, String>): Boolean {
        if (token == null) return true
        val bearer = headers["authorization"]?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
        return listOfNotNull(bearer, cookie(headers)).any { matches(it) }
    }

    fun matches(candidate: String) = token != null && MessageDigest.isEqual(candidate.toByteArray(), token.toByteArray())

    fun sessionCookie(value: String) = "$COOKIE=$value; Path=/; HttpOnly; SameSite=Strict"

    private fun cookie(headers: Map<String, String>): String? =
        headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=')

    companion object {
        const val COOKIE = "mindcraft_web"
        val JAR_TYPES = setOf("application/java-archive", "application/x-java-archive", "application/octet-stream")

        fun loopbackHosts(host: String, port: Int): Set<String> {
            val h = host.lowercase().let { if (':' in it && !it.startsWith("[")) "[$it]" else it }
            return setOf("localhost", "127.0.0.1", "[::1]", h).flatMap { listOf("$it:$port", if (port == 80) it else null) }.filterNotNull().toSet()
        }

        // returns (token, created) from file or generates a new 600 file
        fun token(file: Path): Pair<String, Boolean> {
            if (file.exists()) file.readText().trim().takeIf { it.length >= 16 }?.let { return it to false }
            val t = Commands.randomToken(32)
            Files.createDirectories(file.toAbsolutePath().parent)
            Files.deleteIfExists(file)
            if (Files.getFileAttributeView(file.toAbsolutePath().parent, PosixFileAttributeView::class.java) != null) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else Files.createFile(file)
            Files.writeString(file, t + "\n")
            return t to true
        }
    }
}
