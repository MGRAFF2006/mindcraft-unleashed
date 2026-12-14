package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.str
import org.mindcraftce.mindcraftUnleashed.core.vision.sha256Hex
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

class Uploader(private val baseUrl: String, private val http: HttpClient = DEFAULT_CLIENT) {
    class UploadFailed(message: String) : Exception(message)

    fun upload(zip: Path, sessionId: String, manifest: JsonObject, contributor: String, secret: String): String {
        val created = post("/v1/bundles", buildJsonObject {
            put("contributor", contributor)
            put("secretHash", sha256Hex(secret.toByteArray()))
            put("sessionId", sessionId)
            put("bytes", zip.toFile().length())
            put("manifest", manifest)
        })
        val id = created.str("id") ?: throw UploadFailed("the service sent no bundle id")
        val uploadUrl = created.str("uploadUrl") ?: throw UploadFailed("the service sent no upload URL")
        val put = http.send(
            HttpRequest.newBuilder(URI(uploadUrl)).timeout(Duration.ofMinutes(10))
                .header("Content-Type", "application/zip")
                .PUT(HttpRequest.BodyPublishers.ofFile(zip)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        if (put.statusCode() !in 200..299) throw UploadFailed("upload refused (HTTP ${put.statusCode()})")
        post("/v1/bundles/$id/complete", buildJsonObject { put("contributor", contributor) })
        return id
    }

    fun deleteAll(contributor: String, secret: String) {
        val res = http.send(
            HttpRequest.newBuilder(URI(url("/v1/contributors/$contributor"))).timeout(Duration.ofSeconds(30))
                .header("X-Contributor-Secret", secret).DELETE().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        if (res.statusCode() !in 200..299 && res.statusCode() != 404) throw UploadFailed(error(res))
    }

    private fun post(path: String, body: JsonObject): JsonObject {
        val res = http.send(
            HttpRequest.newBuilder(URI(url(path))).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        if (res.statusCode() !in 200..299) throw UploadFailed(error(res))
        return runCatching { LenientJson.parseToJsonElement(res.body()) as JsonObject }.getOrElse { JsonObject(emptyMap()) }
    }

    private fun error(res: HttpResponse<String>): String {
        val msg = runCatching { (LenientJson.parseToJsonElement(res.body()) as JsonObject).str("error") }.getOrNull()
        return "HTTP ${res.statusCode()}" + (msg?.let { ": $it" } ?: "")
    }

    private fun url(path: String) = baseUrl.trim().trimEnd('/') + path

    companion object {
        private val DEFAULT_CLIENT: HttpClient by lazy {
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build()
        }
    }
}
