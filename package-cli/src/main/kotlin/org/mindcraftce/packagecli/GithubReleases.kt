package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.ChecksumException
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.headlessmc.sha256
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

// checks and downloads mindcraft-unleashed releases from github
class GithubReleases(
    val repo: String = System.getenv("MINDCRAFT_UPDATE_REPO")?.trim()?.ifEmpty { null } ?: DEFAULT_REPO,
    private val apiBase: String = DEFAULT_API,
    private val token: String? = System.getenv("GITHUB_TOKEN")?.ifBlank { null } ?: System.getenv("GH_TOKEN")?.ifBlank { null },
    private val http: HttpClient = defaultHttp(),
) {
    data class Asset(val name: String, val url: String, val size: Long, val sha256: String?)

    data class Release(
        val tag: String,
        val version: String,
        val name: String,
        val url: String,
        val publishedAt: String?,
        val prerelease: Boolean,
        val notes: String,
        val assets: List<Asset>,
    ) {
        fun packageAsset(compat: String, platform: String): Asset? {
            val suffix = "-mc$compat-$platform.zip"
            return assets.firstOrNull { it.name.startsWith("mindcraft-unleashed-") && it.name.endsWith(suffix) }
        }

        fun availableCompat(platform: String): List<String> {
            val re = Regex("""^mindcraft-unleashed-.+-mc([^-]+)-${Regex.escape(platform)}\.zip$""")
            return assets.mapNotNull { re.matchEntire(it.name)?.groupValues?.get(1) }.distinct().sortedWith(VersionRanges::compare)
        }

        fun checksumsAsset(): Asset? = assets.firstOrNull { it.name == "SHA256SUMS.txt" }
    }

    data class CheckResult(
        val repo: String,
        val currentVersion: String,
        val currentMc: String,
        val currentCompat: String,
        val targetCompat: String,
        val platform: String,
        val release: Release,
        val asset: Asset?,
        val availableCompat: List<String>,
        val updateAvailable: Boolean,
    ) {
        fun json(): JsonObject = buildJsonObject {
            put("repo", repo)
            put("currentVersion", currentVersion)
            put("currentMc", currentMc)
            put("currentCompat", currentCompat)
            put("targetCompat", targetCompat)
            put("platform", platform)
            put("tag", release.tag)
            put("latestVersion", release.version)
            put("name", release.name)
            put("url", release.url)
            put("publishedAt", release.publishedAt)
            put("prerelease", release.prerelease)
            put("notes", release.notes)
            put("updateAvailable", updateAvailable)
            put("availableMc", buildJsonArray { availableCompat.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            if (asset != null) {
                put("asset", buildJsonObject {
                    put("name", asset.name)
                    put("url", asset.url)
                    put("size", asset.size)
                })
            }
        }
    }

    fun fetch(version: String? = null, includePrerelease: Boolean = false): Release {
        if (!version.isNullOrBlank()) {
            val raw = version.trim()
            val candidates = if (raw.startsWith("v")) listOf(raw, raw.removePrefix("v")) else listOf("v$raw", raw)
            var last404: String? = null
            for (tag in candidates.distinct()) {
                val enc = URLEncoder.encode(tag, Charsets.UTF_8)
                val res = getJson("${apiBase.trimEnd('/')}/repos/$repo/releases/tags/$enc", allow404 = true)
                if (res != null) return parseRelease(res.jsonObject)
                last404 = tag
            }
            throw PackageException("no GitHub release found for $repo tag $last404 (https://github.com/$repo/releases)")
        }

        if (!includePrerelease) {
            val latest = getJson("${apiBase.trimEnd('/')}/repos/$repo/releases/latest", allow404 = true)
            if (latest != null) return parseRelease(latest.jsonObject)
        }
        val list = getJson("${apiBase.trimEnd('/')}/repos/$repo/releases?per_page=10", allow404 = false)!!.jsonArray
        val picked = list.map { parseRelease(it.jsonObject) }
            .firstOrNull { includePrerelease || !it.prerelease }
            ?: list.firstOrNull()?.let { parseRelease(it.jsonObject) }
            ?: throw PackageException("no GitHub releases published yet at https://github.com/$repo/releases")
        return picked
    }

    fun check(manifest: Manifest, version: String? = null, compat: String? = null, platform: Platform = Platform.current()): CheckResult {
        val release = fetch(version)
        val wantCompat = compat?.trim()?.ifEmpty { null } ?: manifest.compat
        val asset = release.packageAsset(wantCompat, platform.id)
        val newer = VersionRanges.compare(release.version, manifest.modVersion) > 0 || wantCompat != manifest.compat
        return CheckResult(
            repo = repo,
            currentVersion = manifest.modVersion,
            currentMc = manifest.minecraft,
            currentCompat = manifest.compat,
            targetCompat = wantCompat,
            platform = platform.id,
            release = release,
            asset = asset,
            availableCompat = release.availableCompat(platform.id),
            updateAvailable = newer,
        )
    }

    fun download(release: Release, asset: Asset, targetDir: Path, out: (String) -> Unit = {}): Path {
        val expectedSha = asset.sha256 ?: fetchExpectedSha(release, asset.name)
        val target = targetDir.createDirectories().resolve(asset.name)
        if (target.exists() && expectedSha != null && sha256(target) == expectedSha) {
            out("Using cached ${asset.name} (sha256 verified)")
            return target
        }
        val tmp = target.resolveSibling("${asset.name}.part")
        out("Downloading ${asset.name} (${formatSize(asset.size)}) from GitHub...")
        val req = request(asset.url, accept = "application/octet-stream").timeout(Duration.ofMinutes(10)).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofFile(tmp))
        if (res.statusCode() != 200) {
            Files.deleteIfExists(tmp)
            throw PackageException("download failed: ${asset.url} returned HTTP ${res.statusCode()}")
        }
        val actual = sha256(tmp)
        if (expectedSha != null && actual != expectedSha) {
            Files.deleteIfExists(tmp)
            throw ChecksumException("${asset.name}: sha256 mismatch, expected $expectedSha, got $actual")
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        if (expectedSha != null) out("Verified sha256 for ${asset.name}")
        return target
    }

    private fun fetchExpectedSha(release: Release, assetName: String): String? {
        val sums = release.checksumsAsset() ?: return null
        val req = request(sums.url, accept = "application/octet-stream").timeout(Duration.ofSeconds(30)).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) return null
        return parseChecksums(res.body())[assetName]
    }

    private fun getJson(url: String, allow404: Boolean): kotlinx.serialization.json.JsonElement? {
        val res = try {
            http.send(request(url, accept = "application/vnd.github+json").timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString())
        } catch (e: Exception) {
            throw PackageException("could not reach GitHub ($url): ${e.message}")
        }
        if (allow404 && res.statusCode() == 404) return null
        if (res.statusCode() == 403 && res.headers().firstValue("x-ratelimit-remaining").orElse("") == "0") {
            throw PackageException("GitHub API rate limit reached; try again later or set GITHUB_TOKEN")
        }
        if (res.statusCode() != 200) {
            throw PackageException("GitHub API returned HTTP ${res.statusCode()} for $url")
        }
        return PkgJson.parseToJsonElement(res.body())
    }

    private fun request(url: String, accept: String): HttpRequest.Builder {
        val b = HttpRequest.newBuilder(URI.create(url))
            .header("Accept", accept)
            .header("User-Agent", "mindcraft-unleashed")
        if (!token.isNullOrBlank()) b.header("Authorization", "Bearer $token")
        return b
    }

    companion object {
        const val DEFAULT_REPO = "mindcraft-ce/mindcraft-unleashed"
        const val DEFAULT_API = "https://api.github.com"

        fun defaultHttp(): HttpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build()

        fun parseRelease(obj: JsonObject): Release {
            val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull
                ?: throw PackageException("GitHub release is missing tag_name")
            val version = tag.removePrefix("v")
            val assets = (obj["assets"] as? JsonArray).orEmpty().mapNotNull { el ->
                val a = el.jsonObject
                val name = a["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val url = a["browser_download_url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val size = a["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val digest = a["digest"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
                    ?.substringAfter(':')
                    ?.lowercase()
                    ?.takeIf { it.length == 64 }
                Asset(name, url, size, digest)
            }
            return Release(
                tag = tag,
                version = version,
                name = obj["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { null } ?: tag,
                url = obj["html_url"]?.jsonPrimitive?.contentOrNull ?: "https://github.com/$DEFAULT_REPO/releases/tag/$tag",
                publishedAt = obj["published_at"]?.jsonPrimitive?.contentOrNull,
                prerelease = obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true,
                notes = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                assets = assets,
            )
        }

        fun parseChecksums(text: String): Map<String, String> = buildMap {
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                val parts = trimmed.split(Regex("\\s+"), limit = 2)
                if (parts.size != 2) continue
                val hash = parts[0].lowercase()
                val file = parts[1].removePrefix("*").substringAfterLast('/')
                if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }) put(file, hash)
            }
        }

        private fun formatSize(bytes: Long): String = when {
            bytes >= 1024L * 1024 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> "%.0f KB".format(java.util.Locale.ROOT, bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
