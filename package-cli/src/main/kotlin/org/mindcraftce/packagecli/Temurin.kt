package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.mindcraftce.headlessmc.Downloads
import org.mindcraftce.headlessmc.Platform
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

// workaround: headlessmc 3.0.0-RC8's built-in java install can't parse foojay responses in the native binary
object Temurin {
    data class Build(val release: String, val file: String, val url: String, val sha256: String)

    fun apiUrl(feature: Int, platform: Platform): String {
        val os = if (platform.os == "macos") "mac" else platform.os
        val arch = if (platform.arch == "arm64") "aarch64" else platform.arch
        return "https://api.adoptium.net/v3/assets/latest/$feature/hotspot?architecture=$arch&image_type=jre&os=$os&vendor=eclipse"
    }

    fun parse(json: String): Build? {
        val first = (PkgJson.parseToJsonElement(json) as? JsonArray)?.firstOrNull()?.jsonObject ?: return null
        val pkg = first["binary"]?.jsonObject?.get("package")?.jsonObject ?: return null
        return Build(
            release = first["release_name"]!!.jsonPrimitive.content,
            file = pkg["name"]!!.jsonPrimitive.content,
            url = pkg["link"]!!.jsonPrimitive.content,
            sha256 = pkg["checksum"]!!.jsonPrimitive.content.lowercase()
        )
    }

    fun install(feature: Int, platform: Platform, javaDir: Path, log: (String) -> Unit): Path {
        val build = latest(feature, platform)
            ?: throw PackageException("Adoptium has no Temurin $feature JRE for ${platform.id}")
        val target = javaDir.resolve(build.release)
        home(target)?.let { return it }
        val archive = Downloads.verified(build.url, build.sha256, javaDir.resolve("downloads").resolve(build.file), log)
        val staging = javaDir.resolve("${build.release}.part")
        staging.toFile().deleteRecursively()
        staging.createDirectories()
        unpack(archive, staging)
        // a virus scanner on windows can hold freshly unpacked files open for a bit
        for (attempt in 1..5) {
            try {
                Files.move(staging, target)
                break
            } catch (e: AccessDeniedException) {
                if (attempt == 5) throw e
                Thread.sleep(1_000L * attempt)
            }
        }
        return home(target) ?: throw PackageException("${build.file} unpacked without a java binary")
    }

    // adoptium archives nest JAVA_HOME one level deep (three on macos)
    fun home(dir: Path): Path? {
        if (!dir.exists()) return null
        val exe = if (Platform.current().windows) "java.exe" else "java"
        return Files.walk(dir, 5).use { paths ->
            paths.filter { it.name == exe && it.parent?.name == "bin" && it.isRegularFile() }
                .map { it.parent.parent }
                .findFirst().orElse(null)
        }
    }

    private fun latest(feature: Int, platform: Platform): Build? {
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build()
        val response = http.send(
            HttpRequest.newBuilder(URI.create(apiUrl(feature, platform))).timeout(Duration.ofSeconds(30)).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        if (response.statusCode() == 404) return null
        if (response.statusCode() != 200) throw PackageException("Adoptium answered HTTP ${response.statusCode()}")
        return parse(response.body())
    }

    private fun unpack(archive: Path, into: Path) {
        if (archive.name.endsWith(".zip")) {
            ZipInputStream(Files.newInputStream(archive)).use { zip ->
                generateSequence { zip.nextEntry }.forEach { entry ->
                    val out = into.resolve(entry.name).normalize()
                    if (!out.startsWith(into)) throw PackageException("${archive.name}: entry ${entry.name} escapes the target")
                    if (entry.isDirectory) out.createDirectories()
                    else {
                        out.parent.createDirectories()
                        Files.copy(zip, out)
                    }
                }
            }
            return
        }
        // tar keeps exec permissions (linux, macos and windows 10+ have it)
        val tar = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", into.toString()).redirectErrorStream(true).start()
        val output = tar.inputStream.bufferedReader().readText()
        if (!tar.waitFor(5, TimeUnit.MINUTES) || tar.exitValue() != 0) {
            throw PackageException("unpacking ${archive.name} failed: ${output.trim().take(300)}")
        }
    }
}
