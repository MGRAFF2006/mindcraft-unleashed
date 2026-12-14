package org.mindcraftce.packagecli

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.ChecksumException
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.headlessmc.sha256
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

class GithubReleasesTest {
    private val linuxX64 = Platform("linux", "x64")

    private fun fakeManifest(version: String = "0.5.31", compat: String = "26.3") = Manifest(
        modVersion = version,
        minecraft = compat,
        compat = compat,
        configVersion = ConfigMigrations.CURRENT,
        loaders = mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods")),
        headlessmc = Manifest.HeadlessMcPin("3.0.0-RC8", emptyMap()),
        files = emptyList(),
    )

    @Test
    fun parsesReleaseAssetsAndChecksums() {
        val json = """
            {
              "tag_name": "v0.5.32",
              "name": "v0.5.32",
              "html_url": "https://github.com/mindcraft-ce/mindcraft-unleashed/releases/tag/v0.5.32",
              "published_at": "2026-12-14T10:00:00Z",
              "prerelease": false,
              "body": "bug fixes",
              "assets": [
                { "name": "mindcraft-unleashed-0.5.32-mc26.1-linux-x64.zip", "browser_download_url": "https://example/mc26.1.zip", "size": 100 },
                { "name": "mindcraft-unleashed-0.5.32-mc26.3-linux-x64.zip", "browser_download_url": "https://example/mc26.3.zip", "size": 200, "digest": "sha256:${"a".repeat(64)}" },
                { "name": "mindcraft-unleashed-0.5.32-mc26.3-windows-x64.zip", "browser_download_url": "https://example/win.zip", "size": 205 },
                { "name": "SHA256SUMS.txt", "browser_download_url": "https://example/SHA256SUMS.txt", "size": 50 }
              ]
            }
        """.trimIndent()
        val rel = GithubReleases.parseRelease(PkgJson.parseToJsonElement(json).jsonObject)
        assertEquals("v0.5.32", rel.tag)
        assertEquals("0.5.32", rel.version)
        assertEquals(listOf("26.1", "26.3"), rel.availableCompat("linux-x64"))
        assertEquals("mindcraft-unleashed-0.5.32-mc26.3-linux-x64.zip", rel.packageAsset("26.3", "linux-x64")?.name)
        assertEquals("a".repeat(64), rel.packageAsset("26.3", "linux-x64")?.sha256)
        assertNull(rel.packageAsset("26.2", "linux-x64"))
        assertNotNull(rel.checksumsAsset())

        val sums = GithubReleases.parseChecksums(
            """
            # release hashes
            ${"b".repeat(64)}  mindcraft-unleashed-0.5.32-mc26.1-linux-x64.zip
            ${"c".repeat(64)} *dist/mindcraft-unleashed-0.5.32-mc26.3-windows-x64.zip
            """.trimIndent()
        )
        assertEquals("b".repeat(64), sums["mindcraft-unleashed-0.5.32-mc26.1-linux-x64.zip"])
        assertEquals("c".repeat(64), sums["mindcraft-unleashed-0.5.32-mc26.3-windows-x64.zip"])
    }

    @Test
    fun checksDownloadsAndVerifiesSha256FromGithub(@TempDir tmp: Path) {
        val payload = "fake-zip-bytes-0.5.32".toByteArray()
        val goodHash = sha256(payload)
        var downloads = 0

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        val assetName = "mindcraft-unleashed-0.5.32-mc26.3-linux-x64.zip"
        val releaseJson = """
            {
              "tag_name": "v0.5.32",
              "name": "v0.5.32",
              "html_url": "https://github.com/mindcraft-ce/mindcraft-unleashed/releases/tag/v0.5.32",
              "published_at": "2026-12-14T10:00:00Z",
              "prerelease": false,
              "body": "",
              "assets": [
                { "name": "$assetName", "browser_download_url": "$base/dl/$assetName", "size": ${payload.size} },
                { "name": "SHA256SUMS.txt", "browser_download_url": "$base/dl/SHA256SUMS.txt", "size": 100 }
              ]
            }
        """.trimIndent()

        var serveCorrupt = false
        server.createContext("/repos/mindcraft-ce/mindcraft-unleashed/releases/latest") { ex ->
            val b = releaseJson.toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/dl/SHA256SUMS.txt") { ex ->
            val b = "$goodHash  $assetName\n".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/dl/$assetName") { ex ->
            downloads++
            val b = if (serveCorrupt) "tampered".toByteArray() else payload
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.start()
        try {
            val gh = GithubReleases(repo = GithubReleases.DEFAULT_REPO, apiBase = base, token = null)
            val check = gh.check(fakeManifest("0.5.31", "26.3"), platform = linuxX64)
            assertTrue(check.updateAvailable)
            assertEquals("0.5.32", check.release.version)
            assertNotNull(check.asset)

            val upToDate = gh.check(fakeManifest("0.5.32", "26.3"), platform = linuxX64)
            assertFalse(upToDate.updateAvailable)

            val asset = check.asset!!
            val outDir = tmp.resolve("dl")
            val file = gh.download(check.release, asset, outDir)
            assertTrue(file.readBytes().contentEquals(payload))
            assertEquals(1, downloads)

            // cached hit skips re-download
            gh.download(check.release, asset, outDir)
            assertEquals(1, downloads)

            // tampered download fails sha256 check
            serveCorrupt = true
            val badDir = tmp.resolve("bad")
            assertThrows(ChecksumException::class.java) {
                gh.download(check.release, asset, badDir)
            }
            assertFalse(badDir.resolve(assetName).exists())
            assertFalse(badDir.resolve("$assetName.part").exists())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun webEndpointsExposeLatestReleaseAndRequireConfirm(@TempDir tmp: Path) {
        val ghServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val ghBase = "http://127.0.0.1:${ghServer.address.port}"
        val platform = Platform.current().id
        val assetName = "mindcraft-unleashed-0.5.32-mc26.3-$platform.zip"
        val releaseJson = """
            {
              "tag_name": "v0.5.32",
              "name": "v0.5.32",
              "html_url": "https://github.com/mindcraft-ce/mindcraft-unleashed/releases/tag/v0.5.32",
              "prerelease": false,
              "body": "",
              "assets": [
                { "name": "$assetName", "browser_download_url": "$ghBase/dl/$assetName", "size": 4096 }
              ]
            }
        """.trimIndent()
        ghServer.createContext("/repos/mindcraft-ce/mindcraft-unleashed/releases/latest") { ex ->
            val b = releaseJson.toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        ghServer.start()

        val home = tmp.resolve("pkg")
        val layout = Layout(home)
        layout.pack.resolve("mods").createDirectories()
        layout.pack.resolve("mods/mindcraft-unleashed-fabric-0.5.31.jar").writeText("mod")
        val m = Manifest.build(layout.pack, "0.5.31", "26.3", "26.3", mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods")))
        writeAtomically(layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(), m))

        val gh = GithubReleases(apiBase = ghBase, token = null)
        val web = WebServer(layout, "127.0.0.1", 0, null, releases = gh).start()
        try {
            val client = HttpClient.newHttpClient()
            val url = "http://127.0.0.1:${web.port}"
            val latestRes = client.send(
                HttpRequest.newBuilder(URI.create("$url/api/update/latest")).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, latestRes.statusCode())
            val body = PkgJson.parseToJsonElement(latestRes.body()).jsonObject
            assertTrue(body["updateAvailable"]!!.jsonPrimitive.boolean)
            assertEquals("0.5.32", body["latestVersion"]!!.jsonPrimitive.content)
            assertEquals(assetName, body["asset"]!!.jsonObject["name"]!!.jsonPrimitive.content)

            val noConfirm = client.send(
                HttpRequest.newBuilder(URI.create("$url/api/update/github"))
                    .header("Content-Type", "application/json")
                    .header("Sec-Fetch-Site", "same-origin")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(409, noConfirm.statusCode())
        } finally {
            web.close()
            ghServer.stop(0)
        }
    }
}
