package org.mindcraftce.mindcraftUnleashed.core.llm

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionProvider
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionRequest
import org.mindcraftce.mindcraftUnleashed.core.decision.HttpDecisionClient
import org.mindcraftce.mindcraftUnleashed.core.decision.Question
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AndyAuthTest {

    private fun parseForm(body: String): Map<String, String> = body.split("&")
        .filter { it.isNotBlank() }
        .associate { part ->
            val k = URLDecoder.decode(part.substringBefore('='), StandardCharsets.UTF_8)
            val v = URLDecoder.decode(part.substringAfter('=', ""), StandardCharsets.UTF_8)
            k to v
        }

    @Test
    fun andyIsFirstCloudProvider() {
        val cloud = LlmProviders.all().filter { !it.local && it.kind == LlmProviders.Kind.OPENAI }
        assertEquals("andy", cloud.first().id)
        for (alias in listOf("andy", "andy-api", "andy_api", "andyapi", "mce-andy")) {
            val p = LlmProviders.find(alias)
            assertNotNull(p, alias)
            assertEquals("andy", p!!.id)
            assertEquals(AndyAuth.DEFAULT_BASE_URL, p.defaultBaseUrl)
            assertFalse(p.requiresApiKey)
            assertFalse(p.local)
            assertEquals("ANDY_API_KEY", p.apiKeyEnvVar)
        }
        assertEquals(AndyAuth.DEFAULT_BASE_URL, LlmProviders.resolveBaseUrl(LlmConfig(provider = "andy")))
        assertEquals(DecisionProvider.ANDY, DecisionProvider.find("andy"))
    }

    @Test
    fun normalizesOriginsAndDefaultAuthPaths() {
        assertEquals("https://andy.mindcraft-ce.com", AndyAuth.originOf("https://andy.mindcraft-ce.com/api/v1"))
        assertEquals("https://andy.mindcraft-ce.com", AndyAuth.originOf("https://andy.mindcraft-ce.com:443/v1/"))
        assertEquals("http://127.0.0.1:8080", AndyAuth.originOf("http://127.0.0.1:8080/api/v1"))
        assertEquals("https://andy.mindcraft-ce.com", AndyAuth.originOf(""))
        assertThrows<AndyAuthException> { AndyAuth.originOf("ftp://andy.mindcraft-ce.com") }

        val prev = System.getProperty("mindcraft.andy.authFile")
        System.clearProperty("mindcraft.andy.authFile")
        try {
            assertEquals(
                Path.of("/custom/andy.json").toAbsolutePath().normalize(),
                AndyAuth.defaultAuthFile(env = mapOf("ANDY_AUTH_FILE" to "/custom/andy.json")::get, osName = "Linux", userHome = "/home/u"),
            )
            assertEquals(
                Path.of("/xdg/mindcraft-unleashed/andy-auth.json").toAbsolutePath().normalize(),
                AndyAuth.defaultAuthFile(env = mapOf("XDG_CONFIG_HOME" to "/xdg")::get, osName = "Linux", userHome = "/home/u"),
            )
            assertEquals(
                Path.of("/home/u/.config/mindcraft-unleashed/andy-auth.json").toAbsolutePath().normalize(),
                AndyAuth.defaultAuthFile(env = { null }, osName = "Linux", userHome = "/home/u"),
            )
            assertEquals(
                Path.of("/Users/u/Library/Application Support/mindcraft-unleashed/andy-auth.json").toAbsolutePath().normalize(),
                AndyAuth.defaultAuthFile(env = { null }, osName = "Mac OS X", userHome = "/Users/u"),
            )
            assertEquals(
                Path.of("/appdata/mindcraft-unleashed/andy-auth.json").toAbsolutePath().normalize(),
                AndyAuth.defaultAuthFile(env = mapOf("APPDATA" to "/appdata")::get, osName = "Windows 11", userHome = "/home/u"),
            )
        } finally {
            if (prev != null) System.setProperty("mindcraft.andy.authFile", prev)
        }
    }

    @Test
    fun deviceFlowRefreshOpenAiAndSignOutEndToEnd(@TempDir tmp: Path) {
        val authFile = tmp.resolve("andy-auth.json")
        val pollCount = AtomicInteger(0)
        val refreshCount = AtomicInteger(0)
        val chatAuthHeaders = CopyOnWriteArrayList<String?>()
        val chatCustomHeaders = CopyOnWriteArrayList<Map<String, String?>>()
        val revokedTokens = CopyOnWriteArrayList<String>()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:${server.address.port}"

        server.createContext("/api/public-config") { ex ->
            val body = """{"oauth":{"issuer":"$origin/issuer","client_id":"client-unleashed","scopes":["openid","profile","email","offline_access"]}}"""
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/issuer/.well-known/openid-configuration") { ex ->
            val body = """{
                "issuer":"$origin/issuer",
                "device_authorization_endpoint":"$origin/oauth/device",
                "token_endpoint":"$origin/oauth/token",
                "revocation_endpoint":"$origin/oauth/revoke"
            }"""
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/oauth/device") { ex ->
            val form = parseForm(ex.requestBody.bufferedReader().readText())
            assertEquals("client-unleashed", form["client_id"])
            assertTrue(form["scope"]!!.contains("offline_access"))
            val body = """{
                "device_code":"dev-code-1",
                "user_code":"ABCD-EFGH",
                "verification_uri":"$origin/device",
                "verification_uri_complete":"$origin/device?user_code=ABCD-EFGH",
                "expires_in":120,
                "interval":0
            }"""
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/oauth/token") { ex ->
            val form = parseForm(ex.requestBody.bufferedReader().readText())
            when (form["grant_type"]) {
                "urn:ietf:params:oauth:grant-type:device_code" -> {
                    val n = pollCount.incrementAndGet()
                    val (code, body) = when (n) {
                        1 -> 400 to """{"error":"authorization_pending"}"""
                        else -> 200 to """{"access_token":"tok-initial","refresh_token":"rt-1","expires_in":3600}"""
                    }
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(code, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                "refresh_token" -> {
                    val n = refreshCount.incrementAndGet()
                    val body = """{"access_token":"tok-refreshed-$n","refresh_token":"rt-rotated-$n","expires_in":3600}"""
                    val bytes = body.toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    ex.sendResponseHeaders(400, -1)
                    ex.responseBody.close()
                }
            }
        }
        server.createContext("/oauth/revoke") { ex ->
            val form = parseForm(ex.requestBody.bufferedReader().readText())
            form["token"]?.let { revokedTokens += it }
            ex.sendResponseHeaders(200, -1)
            ex.responseBody.close()
        }
        server.createContext("/api/oauth/me") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth == "Bearer tok-initial" || auth?.startsWith("Bearer tok-refreshed-") == true) {
                val body = """{"account_id":"acct_42","username":"alex","email":"alex@example.com","tier":"free","usage_tier":"free","auth_method":"oauth","suspended":false,"log_content_opt_in":false}"""
                val bytes = body.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                ex.sendResponseHeaders(401, -1)
                ex.responseBody.close()
            }
        }
        server.createContext("/api/v1/chat/completions") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            chatAuthHeaders += auth
            chatCustomHeaders += mapOf(
                "title" to ex.requestHeaders.getFirst("X-Title"),
                "agent" to ex.requestHeaders.getFirst("X-Mindcraft-Agent-Type"),
                "session" to ex.requestHeaders.getFirst("X-Mindcraft-Session-Id"),
                "datalog" to ex.requestHeaders.getFirst("X-Mindcraft-Data-Log"),
            )
            // Force a 401 when presented with the initial token to test automatic refresh + single retry!
            if (auth == "Bearer tok-initial") {
                val err = """{"error":{"message":"expired"}}""".toByteArray()
                ex.sendResponseHeaders(401, err.size.toLong())
                ex.responseBody.use { it.write(err) }
                return@createContext
            }
            val ok = """{"choices":[{"finish_reason":"stop","message":{"content":"hello from andy"}}],"usage":{"prompt_tokens":4,"completion_tokens":3}}""".toByteArray()
            ex.sendResponseHeaders(200, ok.size.toLong())
            ex.responseBody.use { it.write(ok) }
        }
        server.createContext("/api/v1/decisions") { ex ->
            assertEquals("Bearer tok-refreshed-1", ex.requestHeaders.getFirst("Authorization"))
            assertEquals("mindcraft-unleashed", ex.requestHeaders.getFirst("X-Title"))
            val ok = """{"model":"auto","answers":{"addressed":{"type":"noul","noul":0.92}}}""".toByteArray()
            ex.sendResponseHeaders(200, ok.size.toLong())
            ex.responseBody.use { it.write(ok) }
        }

        server.start()
        val prevProp = System.getProperty("mindcraft.andy.authFile")
        System.setProperty("mindcraft.andy.authFile", authFile.toString())
        AndyAuth.clearDiscoveryCache()
        try {
            // 1. Device flow
            val start = AndyAuth.startDeviceFlow("$origin/api/v1")
            assertEquals("ABCD-EFGH", start.userCode)
            assertEquals("$origin/device?user_code=ABCD-EFGH", start.verificationUriComplete)

            val creds = AndyAuth.pollDeviceToken(start, file = authFile)
            assertEquals("tok-initial", creds.accessToken)
            assertEquals("rt-1", creds.refreshToken)
            assertEquals("alex", creds.username)
            assertEquals("free", creds.tier)
            assertEquals(2, pollCount.get())

            // Verify owner-only file permissions on POSIX
            runCatching {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(authFile)))
            }

            // 2. Origin isolation: another origin must not receive our token
            assertNull(AndyAuth.validAccessToken("https://other.example.com/api/v1", file = authFile))

            // 3. OpenAiClient sends Mindcraft headers, catches 401, refreshes token, and retries once
            val llm = CallerTaggedLlmClient(
                OpenAiClient(LlmConfig(provider = "andy", baseUrl = "$origin/api/v1", model = "auto/mindcraft", dataLogAllowed = true)),
                LlmCaller(role = "brain", agent = "Steve", session = "sess-1234"),
            )
            val reply = runBlocking { llm.chatCompletion(listOf(ChatMessage("user", "hi"))) }
            assertEquals("hello from andy", reply.content)
            assertEquals(listOf("Bearer tok-initial", "Bearer tok-refreshed-1"), chatAuthHeaders)
            assertEquals(1, refreshCount.get())
            assertEquals("mindcraft-unleashed", chatCustomHeaders.last()["title"])
            assertEquals("brain", chatCustomHeaders.last()["agent"])
            assertEquals("sess-1234", chatCustomHeaders.last()["session"])
            assertEquals("allowed", chatCustomHeaders.last()["datalog"])
            assertEquals("rt-rotated-1", AndyAuth.load(authFile)!!.refreshToken)

            // 4. dataLogAllowed=false must omit X-Mindcraft-Data-Log completely
            val noLogClient = OpenAiClient(LlmConfig(provider = "andy", baseUrl = "$origin/api/v1", model = "auto", dataLogAllowed = false))
            val reply2 = runBlocking { noLogClient.chatCompletion(listOf(ChatMessage("user", "hi2"))) }
            assertEquals("hello from andy", reply2.content)
            assertNull(chatCustomHeaders.last()["datalog"])

            // 5. Explicit apiKey overrides OAuth
            val keyClient = OpenAiClient(LlmConfig(provider = "andy", baseUrl = "$origin/api/v1", model = "auto", apiKey = "andy_manual_key"))
            runBlocking { keyClient.chatCompletion(listOf(ChatMessage("user", "hi3"))) }
            assertEquals("Bearer andy_manual_key", chatAuthHeaders.last())

            // 6. DecisionProvider.ANDY works with Andy OAuth token
            val (decClient, decErr) = HttpDecisionClient.create(
                DecisionConfig(enabled = true, provider = "andy", url = "$origin/api/v1/decisions"),
                env = { null },
            )
            assertNull(decErr)
            val decRes = runBlocking {
                decClient!!.decide(DecisionRequest(JsonPrimitive("hello"), mapOf("addressed" to Question.YesNo("talking to bot?"))))
            }
            assertEquals(0.92, (decRes.answers["addressed"] as Answer.YesNo).probability, 1e-6)

            // 7. Account info fetch works
            val me = AndyAuth.fetchAccount("$origin/api/v1", file = authFile)
            assertEquals("alex", me!!.username)

            // 8. Sign out revokes both tokens and removes file
            assertTrue(AndyAuth.signOut("$origin/api/v1", file = authFile))
            assertFalse(Files.exists(authFile))
            assertTrue("rt-rotated-1" in revokedTokens)
            assertTrue("tok-refreshed-1" in revokedTokens)

            // 9. Anonymous request when signed out sends no Authorization header
            val anonReply = runBlocking { noLogClient.chatCompletion(listOf(ChatMessage("user", "anon"))) }
            assertEquals("hello from andy", anonReply.content)
            assertNull(chatAuthHeaders.last())
        } finally {
            server.stop(0)
            AndyAuth.clearDiscoveryCache()
            if (prevProp != null) System.setProperty("mindcraft.andy.authFile", prevProp) else System.clearProperty("mindcraft.andy.authFile")
        }
    }

    @Test
    fun invalidGrantClearsStoredCredentials(@TempDir tmp: Path) {
        val authFile = tmp.resolve("andy-auth.json")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val origin = "http://127.0.0.1:${server.address.port}"
        server.createContext("/api/public-config") { ex ->
            val b = """{"oauth":{"issuer":"$origin","client_id":"cid"}}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/.well-known/openid-configuration") { ex ->
            val b = """{"device_authorization_endpoint":"$origin/dev","token_endpoint":"$origin/tok"}""".toByteArray()
            ex.sendResponseHeaders(200, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.createContext("/tok") { ex ->
            val b = """{"error":"invalid_grant","error_description":"revoked"}""".toByteArray()
            ex.sendResponseHeaders(400, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.start()
        try {
            AndyAuth.save(
                AndyCredentials(
                    apiOrigin = origin,
                    issuer = origin,
                    clientId = "cid",
                    accessToken = "old-access",
                    refreshToken = "revoked-rt",
                    expiresAtEpochSec = Instant.now().epochSecond - 10,
                ),
                authFile,
            )
            assertNull(AndyAuth.validAccessToken("$origin/api/v1", file = authFile))
            assertFalse(Files.exists(authFile))
        } finally {
            server.stop(0)
            AndyAuth.clearDiscoveryCache()
        }
    }
}
