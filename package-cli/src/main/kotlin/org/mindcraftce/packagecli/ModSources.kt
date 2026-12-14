package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration

data class ModHit(
    val source: String,
    val project: String,
    val slug: String?,
    val name: String,
    val summary: String,
    val author: String?,
    val downloads: Long,
    val icon: String?,
    val url: String?,
    val side: String?,
) {
    fun json() = buildJsonObject {
        put("source", source)
        put("project", project)
        put("slug", slug)
        put("name", name)
        put("summary", summary)
        put("author", author)
        put("downloads", downloads)
        put("icon", icon)
        put("url", url)
        put("side", side)
    }
}

data class ModDep(val project: String, val file: String?)

data class ModFile(
    val source: String,
    val project: String,
    val id: String,
    val name: String,
    val fileName: String,
    // null when curseforge author disabled third-party downloads
    val url: String?,
    val sha1: String?,
    val sha512: String?,
    val size: Long,
    val date: String,
    val stable: Boolean,
    val required: List<ModDep>,
) {
    fun json() = buildJsonObject {
        put("id", id)
        put("name", name)
        put("fileName", fileName)
        put("size", size)
        put("date", date)
        put("stable", stable)
        put("downloadable", url != null)
    }
}

interface ModHttp {
    fun get(url: String, headers: Map<String, String> = emptyMap()): String
    fun download(url: String, target: Path, maxBytes: Long)
}

class JdkModHttp(private val userAgent: String) : ModHttp {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()

    override fun get(url: String, headers: Map<String, String>): String {
        val r = client.send(request(url, headers), HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() == 404) throw PackageException("not found: ${url.substringBefore('?')}")
        if (r.statusCode() == 401 || r.statusCode() == 403) throw PackageException("${URI(url).host} refused the request (${r.statusCode()}); check its API key")
        if (r.statusCode() !in 200..299) throw PackageException("${URI(url).host} answered ${r.statusCode()}")
        return r.body()
    }

    override fun download(url: String, target: Path, maxBytes: Long) {
        if (!url.startsWith("https://")) throw PackageException("refusing a download that is not https: $url")
        val r = client.send(request(url, emptyMap()), HttpResponse.BodyHandlers.ofInputStream())
        if (r.statusCode() !in 200..299) {
            r.body().close()
            throw PackageException("download failed (${r.statusCode()}): $url")
        }
        r.body().use { input ->
            Files.newOutputStream(target).use { output ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw PackageException("download is larger than ${maxBytes / 1_048_576} MB: $url")
                    output.write(buf, 0, n)
                }
            }
        }
    }

    private fun request(url: String, headers: Map<String, String>) = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(60))
        .header("User-Agent", userAgent).header("Accept", "application/json").also { b -> headers.forEach { (k, v) -> b.header(k, v) } }.build()
}

interface ModSource {
    val id: String
    fun search(query: String, loader: String, minecraft: String, limit: Int = 20): List<ModHit>
    fun project(project: String): ModHit
    fun files(project: String, loader: String, minecraft: String): List<ModFile>
    fun file(project: String, id: String): ModFile
    fun download(url: String, target: Path, maxBytes: Long)
}

private fun enc(s: String) = URLEncoder.encode(s, Charsets.UTF_8)
private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L
private fun JsonElement?.arr() = (this as? JsonArray).orEmpty()

class Modrinth(private val http: ModHttp, private val base: String = "https://api.modrinth.com/v2") : ModSource {
    override val id = "modrinth"

    override fun search(query: String, loader: String, minecraft: String, limit: Int): List<ModHit> {
        val facets = """[["project_type:mod"],["categories:$loader"],["versions:$minecraft"]]"""
        val o = json(http.get("$base/search?query=${enc(query)}&facets=${enc(facets)}&limit=$limit&index=relevance"))
        return o["hits"].arr().map { h -> h.jsonObject.let { hit(it, it.s("project_id")!!) } }
    }

    override fun project(project: String): ModHit {
        val o = json(http.get("$base/project/${enc(project)}"))
        return hit(o, o.s("id")!!)
    }

    override fun files(project: String, loader: String, minecraft: String): List<ModFile> {
        val url = "$base/project/${enc(project)}/version?loaders=${enc("[\"$loader\"]")}&game_versions=${enc("[\"$minecraft\"]")}"
        return PkgJson.parseToJsonElement(http.get(url)).arr().map { file(it.jsonObject) }.sortedByDescending { it.date }
    }

    override fun file(project: String, id: String): ModFile = file(json(http.get("$base/version/${enc(id)}")))

    override fun download(url: String, target: Path, maxBytes: Long) = http.download(url, target, maxBytes)

    private fun hit(o: JsonObject, id: String): ModHit {
        val client = o.s("client_side")
        val server = o.s("server_side")
        val side = when {
            client == "unsupported" -> "server"
            server == "unsupported" -> "client"
            client != null || server != null -> "both"
            else -> null
        }
        val slug = o.s("slug")
        return ModHit(this.id, id, slug, o.s("title") ?: slug ?: id, o.s("description").orEmpty(), o.s("author"), o.l("downloads"),
            o.s("icon_url")?.ifBlank { null }, "https://modrinth.com/mod/${slug ?: id}", side)
    }

    private fun file(o: JsonObject): ModFile {
        val files = o["files"].arr().map { it.jsonObject }
        val f = files.firstOrNull { (it["primary"] as? JsonPrimitive)?.contentOrNull == "true" } ?: files.firstOrNull()
            ?: throw PackageException("Modrinth version ${o.s("id")} has no file")
        val hashes = f["hashes"] as? JsonObject
        val deps = o["dependencies"].arr().map { it.jsonObject }.filter { it.s("dependency_type") == "required" && it.s("project_id") != null }
            .map { ModDep(it.s("project_id")!!, it.s("version_id")) }
        return ModFile(id, o.s("project_id")!!, o.s("id")!!, o.s("version_number") ?: o.s("name") ?: "?", f.s("filename")!!, f.s("url"),
            hashes?.s("sha1"), hashes?.s("sha512"), f.l("size"), o.s("date_published").orEmpty(), o.s("version_type") == "release", deps)
    }

    private fun json(text: String) = PkgJson.parseToJsonElement(text).jsonObject
}

class CurseForge(private val http: ModHttp, private val key: String?, private val base: String = "https://api.curseforge.com/v1") : ModSource {
    override val id = "curseforge"

    override fun search(query: String, loader: String, minecraft: String, limit: Int): List<ModHit> {
        val url = "$base/mods/search?gameId=$MINECRAFT&classId=$MODS&searchFilter=${enc(query)}&gameVersion=${enc(minecraft)}" +
            "&modLoaderType=${loaderType(loader)}&sortField=2&sortOrder=desc&pageSize=$limit"
        return json(get(url))["data"].arr().map { hit(it.jsonObject) }
    }

    override fun project(project: String): ModHit = hit(json(get("$base/mods/${enc(project)}"))["data"]!!.jsonObject)

    override fun files(project: String, loader: String, minecraft: String): List<ModFile> {
        val url = "$base/mods/${enc(project)}/files?gameVersion=${enc(minecraft)}&modLoaderType=${loaderType(loader)}&pageSize=50"
        return json(get(url))["data"].arr().map { file(it.jsonObject) }.sortedByDescending { it.date }
    }

    override fun file(project: String, id: String): ModFile = file(json(get("$base/mods/${enc(project)}/files/${enc(id)}"))["data"]!!.jsonObject)

    override fun download(url: String, target: Path, maxBytes: Long) = http.download(url, target, maxBytes)

    private fun get(url: String): String {
        val k = key?.ifBlank { null } ?: throw PackageException("CurseForge needs an API key: get one at https://console.curseforge.com and set CURSEFORGE_API_KEY in the package's variables")
        return http.get(url, mapOf("x-api-key" to k))
    }

    private fun hit(o: JsonObject): ModHit {
        val id = (o["id"] as JsonPrimitive).content
        return ModHit(this.id, id, o.s("slug"), o.s("name") ?: id, o.s("summary").orEmpty(), o["authors"].arr().firstOrNull()?.jsonObject?.s("name"),
            o.l("downloadCount"), (o["logo"] as? JsonObject)?.s("thumbnailUrl"), (o["links"] as? JsonObject)?.s("websiteUrl"), null)
    }

    private fun file(o: JsonObject): ModFile {
        val hashes = o["hashes"].arr().map { it.jsonObject }
        fun hash(algo: Int) = hashes.firstOrNull { (it["algo"] as? JsonPrimitive)?.intOrNull == algo }?.s("value")
        val deps = o["dependencies"].arr().map { it.jsonObject }.filter { (it["relationType"] as? JsonPrimitive)?.intOrNull == REQUIRED }
            .map { ModDep((it["modId"] as JsonPrimitive).content, null) }
        return ModFile(id, (o["modId"] as JsonPrimitive).content, (o["id"] as JsonPrimitive).content, o.s("displayName") ?: o.s("fileName")!!,
            o.s("fileName")!!, o.s("downloadUrl")?.ifBlank { null }, hash(1), null, o.l("fileLength"), o.s("fileDate").orEmpty(),
            (o["releaseType"] as? JsonPrimitive)?.intOrNull == 1, deps)
    }

    private fun json(text: String) = PkgJson.parseToJsonElement(text).jsonObject

    companion object {
        const val MINECRAFT = 432
        const val MODS = 6
        const val REQUIRED = 3
        fun loaderType(loader: String) = when (loader) {
            "fabric" -> 4
            "neoforge" -> 6
            else -> throw UsageException("unknown loader $loader")
        }
    }
}

internal fun moveReplacing(from: Path, to: Path) {
    try {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING)
    }
}
