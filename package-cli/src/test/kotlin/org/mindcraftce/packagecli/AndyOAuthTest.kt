package org.mindcraftce.packagecli

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.Platform
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class AndyOAuthTest {
    private val http = HttpClient.newHttpClient()

    private fun parseForm(body: String): Map<String, String> = body.split("&")
        .filter { it.isNotBlank() }
        .associate { part ->
            URLDecoder.decode(part.substringBefore('='), StandardCharsets.UTF_8) to
                URLDecoder.decode(part.substringAfter('=', ""), StandardCharsets.UTF_8)
        }

    private fun setupPackage(tmp: Path): Layout {
        val layout = Layout(tmp.resolve("pkg"))
        layout.pack.resolve("mods").createDirectories()
        layout.defaults.resolve("profiles").createDirectories()
        layout.defaults.resolve("profiles/default.json").writeText("""{"name":"Bot"}""")
        layout.defaults.resolve("mindcraft.json").writeText(
            Path.of(System.getProperty("repo.root"), "package-cli/src/package/defaults/mindcraft.json").readText()
        )
        writeAtomically(
            layout.manifestFile,
            PkgJson.encodeToString(
                Manifest.serializer(),
                Manifest.build(layout.pack, "1.0", "26.3", "26.3", mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods"))),
            ),
        )
        layout.saveState(PackageState(javaHome = tmp.toString(), installed = mapOf("fabric" to "fabric 26.3")))
        return layout
    }

    @Test
    fun webOAuthFlowChecksModelListingAndLogout(@TempDir tmp: Path) {
        val layout = setupPackage(tmp)
        val pollCount = AtomicInteger(0)
        val revoked = CopyOnWriteArrayList<String>()
        val modelAuthHeaders = CopyOnWriteArrayList<String?>()

        val fakeAndy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:${fakeAndy.address.port}"

        fakeAndy.createContext("/api/public-config") { ex ->
            val b = """{"oauth":{"issuer":"$origin/oidc","client_id":"cid-cli","scopes":["openid","profile","email","offline_access"]}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.createContext("/oidc/.well-known/openid-configuration") { ex ->
            val b = """{
                "issuer":"$origin/oidc",
                "device_authorization_endpoint":"$origin/oidc/device",
                "token_endpoint":"$origin/oidc/token",
                "revocation_endpoint":"$origin/oidc/revoke"
            }""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.createContext("/oidc/device") { ex ->
            val b = """{
                "device_code":"dev-1",
                "user_code":"WXYZ-1234",
                "verification_uri":"$origin/device",
                "verification_uri_complete":"$origin/device?user_code=WXYZ-1234",
                "expires_in":120,
                "interval":0
            }""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.createContext("/oidc/token") { ex ->
            val form = parseForm(ex.requestBody.bufferedReader().readText())
            val (code, body) = when (form["grant_type"]) {
                "urn:ietf:params:oauth:grant-type:device_code" -> {
                    if (pollCount.incrementAndGet() == 1) 400 to """{"error":"authorization_pending"}"""
                    else 200 to """{"access_token":"tok-cli-1","refresh_token":"rt-cli-1","expires_in":3600}"""
                }
                "refresh_token" -> 200 to """{"access_token":"tok-cli-2","refresh_token":"rt-cli-2","expires_in":3600}"""
                else -> 400 to """{"error":"unsupported_grant_type"}"""
            }
            val b = body.toByteArray()
            ex.sendResponseHeaders(code, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.createContext("/oidc/revoke") { ex ->
            parseForm(ex.requestBody.bufferedReader().readText())["token"]?.let { revoked += it }
            ex.sendResponseHeaders(200, -1)
            ex.responseBody.close()
        }
        fakeAndy.createContext("/api/oauth/me") { ex ->
            val b = """{"account_id":"acct_9","username":"alex","email":"alex@example.com","tier":"supporter","usage_tier":"supporter","auth_method":"oauth","suspended":false,"log_content_opt_in":false}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.createContext("/api/v1/models") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            modelAuthHeaders += auth
            if (auth == "Bearer tok-cli-1") {
                ex.sendResponseHeaders(401, -1)
                ex.responseBody.close()
                return@createContext
            }
            val b = """{"data":[{"id":"auto/mindcraft"},{"id":"auto/fast"}]}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        fakeAndy.start()

        val web = WebServer(layout, "127.0.0.1", 0, token = null).start()
        val base = "http://127.0.0.1:${web.port}"
        val prevProp = System.getProperty("mindcraft.andy.authFile")
        System.clearProperty("mindcraft.andy.authFile")
        AndyOAuth.clearDiscoveryCache()
        try {
            fun call(method: String, path: String, body: String? = null): HttpResponse<String> {
                val b = HttpRequest.newBuilder(URI.create(base + path))
                if (body != null) {
                    b.header("Content-Type", "application/json")
                    b.method(method, HttpRequest.BodyPublishers.ofString(body))
                } else {
                    b.method(method, HttpRequest.BodyPublishers.noBody())
                }
                return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
            }

            // Create a bot pointing at fakeAndy
            val bot = layout.bot("bob")
            bot.config.parent.createDirectories()
            bot.meta.writeText(PkgJson.encodeToString(BotMeta.serializer(), BotMeta("bob", "fabric", "3G", account = "Steve")))
            bot.config.writeText("""{"llm":{"provider":"andy","baseUrl":"$origin/api/v1","model":"auto/mindcraft"},"decisions":{"enabled":true,"provider":"andy","url":"$origin/api/v1/decisions"},"api":{"enabled":false}}""")

            val checks = Checks(layout, probeHttp = { true }, probeTcp = { _, _ -> true })
            val beforeChecks = checks.bot(bot)
            assertEquals(Checks.Level.WARN, beforeChecks.first { it.id == "llm:auth" }.level)
            assertEquals("andy-login", beforeChecks.first { it.id == "llm:auth" }.action)
            assertEquals(Checks.Level.WARN, beforeChecks.first { it.id == "decisions" }.level)

            // Start Andy OAuth login via web API
            val startRes = call("POST", "/api/andy/login", """{"baseUrl":"$origin/api/v1"}""")
            assertEquals(202, startRes.statusCode(), startRes.body())
            val jobId = PkgJson.parseToJsonElement(startRes.body()).jsonObject["job"]!!.jsonPrimitive.content

            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
            lateinit var finalJob: JsonObject
            while (System.nanoTime() < deadline) {
                finalJob = PkgJson.parseToJsonElement(call("GET", "/api/jobs/$jobId").body()).jsonObject
                if (finalJob["state"]!!.jsonPrimitive.content != "running") break
                Thread.sleep(25)
            }
            assertEquals("done", finalJob["state"]!!.jsonPrimitive.content, finalJob.toString())
            assertEquals("WXYZ-1234", finalJob["loginCode"]!!.jsonPrimitive.content)
            assertEquals("$origin/device?user_code=WXYZ-1234", finalJob["loginUrl"]!!.jsonPrimitive.content)

            assertTrue(layout.andyAuthFile.exists())
            if (!Platform.current().windows) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(layout.andyAuthFile)))
            }

            // Auth status never exposes tokens
            val authRes = call("GET", "/api/andy/auth?baseUrl=$origin/api/v1&refresh=1")
            assertEquals(200, authRes.statusCode())
            assertFalse(authRes.body().contains("tok-cli-1"))
            assertFalse(authRes.body().contains("rt-cli-1"))
            val authJson = PkgJson.parseToJsonElement(authRes.body()).jsonObject
            assertTrue(authJson["signedIn"]!!.jsonPrimitive.boolean)
            assertEquals("alex", authJson["username"]!!.jsonPrimitive.content)
            assertEquals("supporter", authJson["tier"]!!.jsonPrimitive.content)

            // Status reports package.andy.signedIn & llmKey
            val stJson = PkgJson.parseToJsonElement(call("GET", "/api/status").body()).jsonObject["package"]!!.jsonObject
            assertTrue(stJson["llmKey"]!!.jsonPrimitive.boolean)
            assertTrue(stJson["andy"]!!.jsonObject["signedIn"]!!.jsonPrimitive.boolean)

            // Checks now pass for both Brain and Decisions
            val afterChecks = checks.bot(bot)
            assertEquals(Checks.Level.OK, afterChecks.first { it.id == "llm:auth" }.level)
            assertEquals(Checks.Level.OK, afterChecks.first { it.id == "decisions" }.level)

            // ConfigEdit.models uses Andy OAuth token, refreshes on 401, and lists models
            val models = ConfigEdit(layout, bot).models("llm", "andy", "$origin/api/v1")
            assertEquals(listOf("auto/fast", "auto/mindcraft"), models)
            assertEquals(listOf("Bearer tok-cli-1", "Bearer tok-cli-2"), modelAuthHeaders)

            // Launch passes ANDY_AUTH_FILE to bots
            val launch = Launch.prepare(layout, bot)
            assertEquals(layout.andyAuthFile.toString(), launch.env[AndyOAuth.ENV_AUTH_FILE])

            // Logout revokes tokens and deletes auth file
            val outRes = call("POST", "/api/andy/logout", """{"baseUrl":"$origin/api/v1"}""")
            assertEquals(200, outRes.statusCode())
            assertFalse(PkgJson.parseToJsonElement(outRes.body()).jsonObject["signedIn"]!!.jsonPrimitive.boolean)
            assertFalse(layout.andyAuthFile.exists())
            assertTrue("rt-cli-2" in revoked)
            assertTrue("tok-cli-2" in revoked)
        } finally {
            web.close()
            fakeAndy.stop(0)
            AndyOAuth.clearDiscoveryCache()
            if (prevProp != null) System.setProperty("mindcraft.andy.authFile", prevProp)
        }
    }

    @Test
    fun scrubsAndyKeysAndRefreshTokens() {
        assertEquals("andy_***", Secrets.scrub("andy_secret1234567890"))
        assertEquals("andy_***", Secrets.scrub("andy_bot_secret1234567890"))
        assertEquals("refresh_token= ***", Secrets.scrub("refresh_token=supersecret"))
    }
}
