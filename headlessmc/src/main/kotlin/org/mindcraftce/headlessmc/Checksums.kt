package org.mindcraftce.headlessmc

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration

fun digest(algorithm: String, file: Path): String {
    val md = MessageDigest.getInstance(algorithm)
    Files.newInputStream(file).use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().hex()
}

fun sha256(file: Path): String = digest("SHA-256", file)

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

class ChecksumException(message: String) : IllegalStateException(message)

object Downloads {
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build()

    fun verified(url: String, sha256: String, target: Path, log: (String) -> Unit = {}): Path {
        if (Files.exists(target) && sha256(target) == sha256) return target
        Files.createDirectories(target.toAbsolutePath().parent)
        val tmp = target.resolveSibling("${target.fileName}.part")
        log("downloading $url")
        val response = http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofFile(tmp))
        if (response.statusCode() != 200) {
            Files.deleteIfExists(tmp)
            throw IllegalStateException("$url answered HTTP ${response.statusCode()}")
        }
        val actual = sha256(tmp)
        if (actual != sha256) {
            Files.deleteIfExists(tmp)
            throw ChecksumException("$url: sha256 mismatch, expected $sha256, got $actual")
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        return target
    }
}
