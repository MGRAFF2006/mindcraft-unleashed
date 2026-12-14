package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.bool
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

class AndyAuthException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

@Serializable
data class AndyCredentials(
    val version: Int = 1,
    val apiOrigin: String,
    val issuer: String,
    val clientId: String,
    val accessToken: String,
    val refreshToken: String = "",
    val expiresAtEpochSec: Long = 0L,
    val accountId: String = "",
    val username: String = "",
    val email: String = "",
    val tier: String = "",
)

data class AndyOAuthDiscovery(
    val apiOrigin: String,
    val issuer: String,
    val clientId: String,
    val scopes: List<String>,
    val deviceAuthorizationEndpoint: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String? = null,
)

data class AndyDeviceAuthorization(
    val discovery: AndyOAuthDiscovery,
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val verificationUriComplete: String? = null,
    val expiresInSec: Int = 600,
    val intervalSec: Int = 5,
)

data class AndyAccountInfo(
    val accountId: String,
    val username: String,
    val email: String,
    val tier: String,
    val usageTier: String,
    val authMethod: String,
    val suspended: Boolean,
    val logContentOptIn: Boolean,
    val usage: JsonObject? = null,
)

object AndyAuth {
    const val DEFAULT_BASE_URL = "https://andy.mindcraft-ce.com/api/v1"
    const val DEFAULT_ORIGIN = "https://andy.mindcraft-ce.com"
    const val DEFAULT_MODEL = "auto/mindcraft"
    const val ENV_AUTH_FILE = "ANDY_AUTH_FILE"
    const val CLIENT_TITLE = "mindcraft-unleashed"

    private val logger = LoggerFactory.getLogger("MindcraftAndyAuth")
    private val defaultHttp: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private val storeJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val refreshLock = Any()
    private val discoveryCache = ConcurrentHashMap<String, Pair<AndyOAuthDiscovery, Long>>()
    private val DISCOVERY_TTL_SEC = 600L
    private val REFRESH_SKEW_SEC = 60L
    private val SESSION_SAFE = Regex("[^A-Za-z0-9._:-]")

    fun defaultAuthFile(
        env: (String) -> String? = System::getenv,
        osName: String = System.getProperty("os.name").orEmpty(),
        userHome: String = System.getProperty("user.home").orEmpty().ifBlank { "." },
    ): Path {
        System.getProperty("mindcraft.andy.authFile")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return Path.of(it).toAbsolutePath().normalize()
        }
        env(ENV_AUTH_FILE)?.trim()?.takeIf { it.isNotEmpty() }?.let { return Path.of(it).toAbsolutePath().normalize() }
        val os = osName.lowercase()
        val base = when {
            "win" in os -> env("APPDATA")?.trim()?.takeIf { it.isNotEmpty() }?.let(Path::of)
                ?: Path.of(userHome, "AppData", "Roaming")
            "mac" in os -> Path.of(userHome, "Library", "Application Support")
            else -> env("XDG_CONFIG_HOME")?.trim()?.takeIf { it.isNotEmpty() }?.let(Path::of)
                ?: Path.of(userHome, ".config")
        }
        return base.resolve("mindcraft-unleashed").resolve("andy-auth.json").toAbsolutePath().normalize()
    }

    fun isAndyEndpoint(provider: String, baseUrl: String): Boolean {
        if (LlmProviders.find(provider)?.id == "andy") return true
        val host = runCatching { URI(baseUrl.trim()).host?.lowercase()?.removeSurrounding("[", "]") }.getOrNull() ?: return false
        return host == "andy.mindcraft-ce.com" || host == "andy.mindcraft-ce.dev"
    }

    fun originOf(apiBaseUrl: String): String {
        val raw = apiBaseUrl.trim().ifEmpty { DEFAULT_BASE_URL }
        val uri = try {
            URI(raw)
        } catch (e: Exception) {
            throw AndyAuthException("Invalid Andy API URL '$raw': ${e.message}", e)
        }
        val scheme = uri.scheme?.lowercase() ?: throw AndyAuthException("Andy API URL must include http:// or https://")
        if (scheme != "https" && scheme != "http") throw AndyAuthException("Unsupported Andy API URL scheme '$scheme'")
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: throw AndyAuthException("Andy API URL is missing host")
        val port = uri.port
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (port > 0 && !defaultPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    fun sanitizeSessionId(raw: String?): String? = raw?.trim()
        ?.replace(SESSION_SAFE, "-")
        ?.take(128)
        ?.takeIf { it.isNotEmpty() }

    fun load(file: Path = defaultAuthFile()): AndyCredentials? {
        if (!Files.isRegularFile(file)) return null
        return runCatching {
            storeJson.decodeFromString(AndyCredentials.serializer(), Files.readString(file, StandardCharsets.UTF_8))
        }.onFailure {
            logger.warn("Could not read Andy credentials from {}: {}", file, it.message)
        }.getOrNull()
    }

    fun loadForOrigin(apiBaseUrl: String = DEFAULT_BASE_URL, file: Path = defaultAuthFile()): AndyCredentials? {
        val creds = load(file) ?: return null
        val targetOrigin = runCatching { originOf(apiBaseUrl) }.getOrNull() ?: return null
        val storedOrigin = runCatching { originOf(creds.apiOrigin) }.getOrNull() ?: return null
        return creds.takeIf { storedOrigin == targetOrigin }
    }

    fun save(creds: AndyCredentials, file: Path = defaultAuthFile()) {
        val normalized = file.toAbsolutePath().normalize()
        normalized.parent?.let { Files.createDirectories(it) }
        val tmp = normalized.resolveSibling("${normalized.fileName}.tmp.${ProcessHandle.current().pid()}")
        val encoded = storeJson.encodeToString(AndyCredentials.serializer(), creds) + "\n"
        try {
            Files.writeString(tmp, encoded, StandardCharsets.UTF_8)
            restrictOwnerOnly(tmp)
            try {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, normalized, StandardCopyOption.REPLACE_EXISTING)
            }
            restrictOwnerOnly(normalized)
        } finally {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    fun clear(file: Path = defaultAuthFile()): Boolean = runCatching { Files.deleteIfExists(file) }.getOrDefault(false)

    fun clearDiscoveryCache() {
        discoveryCache.clear()
    }

    fun discover(
        apiBaseUrl: String = DEFAULT_BASE_URL,
        http: HttpClient = defaultHttp,
        forceRefresh: Boolean = false,
    ): AndyOAuthDiscovery {
        val origin = originOf(apiBaseUrl)
        val now = Instant.now().epochSecond
        if (!forceRefresh && http === defaultHttp) {
            discoveryCache[origin]?.let { (cached, expiresAt) ->
                if (now < expiresAt) return cached
            }
        }
        val publicCfg = getJson("$origin/api/public-config", http)
        val oauth = publicCfg.obj("oauth")
            ?: throw AndyAuthException("Andy server at $origin does not advertise OAuth sign-in (/api/public-config missing oauth)")
        val issuer = oauth.str("issuer")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("Andy OAuth config at $origin is missing issuer")
        val clientId = oauth.str("client_id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("Andy OAuth config at $origin is missing client_id")
        val scopes = oauth.arr("scopes")
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.ifEmpty { null }
            ?: listOf("openid", "profile", "email", "offline_access")

        val wellKnown = getJson("$issuer/.well-known/openid-configuration", http)
        val deviceEndpoint = wellKnown.str("device_authorization_endpoint")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("OIDC issuer $issuer does not advertise device_authorization_endpoint")
        val tokenEndpoint = wellKnown.str("token_endpoint")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("OIDC issuer $issuer does not advertise token_endpoint")
        val revocationEndpoint = wellKnown.str("revocation_endpoint")?.trim()?.takeIf { it.isNotEmpty() }

        val result = AndyOAuthDiscovery(
            apiOrigin = origin,
            issuer = issuer,
            clientId = clientId,
            scopes = scopes,
            deviceAuthorizationEndpoint = deviceEndpoint,
            tokenEndpoint = tokenEndpoint,
            revocationEndpoint = revocationEndpoint,
        )
        if (http === defaultHttp) {
            discoveryCache[origin] = result to (now + DISCOVERY_TTL_SEC)
        }
        return result
    }

    fun startDeviceFlow(
        apiBaseUrl: String = DEFAULT_BASE_URL,
        http: HttpClient = defaultHttp,
    ): AndyDeviceAuthorization {
        val discovery = discover(apiBaseUrl, http, forceRefresh = true)
        val (status, body) = postForm(
            discovery.deviceAuthorizationEndpoint,
            mapOf(
                "client_id" to discovery.clientId,
                "scope" to discovery.scopes.joinToString(" "),
            ),
            http,
        )
        if (status !in 200..299) {
            throw AndyAuthException(oauthErrorMessage("Device authorization failed", status, body))
        }
        val json = parseJsonObject(body, "device authorization response")
        val deviceCode = json.str("device_code")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("Device authorization response missing device_code")
        val userCode = json.str("user_code")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("Device authorization response missing user_code")
        val verificationUri = json.str("verification_uri")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AndyAuthException("Device authorization response missing verification_uri")
        val verificationUriComplete = json.str("verification_uri_complete")?.trim()?.takeIf { it.isNotEmpty() }
        val expiresIn = (json.int("expires_in") ?: 600).coerceIn(30, 3600)
        val interval = (json.int("interval") ?: 5).coerceIn(0, 60)
        return AndyDeviceAuthorization(
            discovery = discovery,
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verificationUri,
            verificationUriComplete = verificationUriComplete,
            expiresInSec = expiresIn,
            intervalSec = interval,
        )
    }

    fun pollDeviceToken(
        auth: AndyDeviceAuthorization,
        file: Path = defaultAuthFile(),
        http: HttpClient = defaultHttp,
        isCancelled: () -> Boolean = { false },
    ): AndyCredentials {
        val deadlineNs = System.nanoTime() + Duration.ofSeconds(auth.expiresInSec.toLong()).toNanos()
        var intervalMs = if (auth.intervalSec <= 0) 20L else auth.intervalSec * 1000L
        while (System.nanoTime() < deadlineNs) {
            if (isCancelled()) throw AndyAuthException("Sign-in cancelled.")
            sleepInterruptible(intervalMs, isCancelled)
            if (isCancelled()) throw AndyAuthException("Sign-in cancelled.")

            val (status, body) = postForm(
                auth.discovery.tokenEndpoint,
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to auth.deviceCode,
                    "client_id" to auth.discovery.clientId,
                ),
                http,
            )
            if (status in 200..299) {
                val json = parseJsonObject(body, "token response")
                val accessToken = json.str("access_token")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw AndyAuthException("Token response missing access_token")
                val refreshToken = json.str("refresh_token")?.trim().orEmpty()
                val expiresIn = (json.int("expires_in") ?: 3600).coerceAtLeast(1)
                val now = Instant.now().epochSecond
                val info = runCatching { fetchAccountWithToken(auth.discovery.apiOrigin, accessToken, http) }.getOrNull()
                val creds = AndyCredentials(
                    version = 1,
                    apiOrigin = auth.discovery.apiOrigin,
                    issuer = auth.discovery.issuer,
                    clientId = auth.discovery.clientId,
                    accessToken = accessToken,
                    refreshToken = refreshToken,
                    expiresAtEpochSec = now + expiresIn,
                    accountId = info?.accountId.orEmpty(),
                    username = info?.username.orEmpty(),
                    email = info?.email.orEmpty(),
                    tier = info?.tier.orEmpty(),
                )
                save(creds, file)
                return creds
            }

            val errObj = runCatching { LenientJson.parseToJsonElement(body).jsonObject }.getOrNull()
            when (errObj?.str("error")?.trim()) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    intervalMs += 5_000L
                    continue
                }
                "expired_token" -> throw AndyAuthException("Sign-in code expired; start sign-in again.")
                "access_denied" -> throw AndyAuthException("Sign-in was cancelled or denied.")
                else -> throw AndyAuthException(oauthErrorMessage("Sign-in failed", status, body))
            }
        }
        throw AndyAuthException("Sign-in timed out before approval.")
    }

    fun validAccessToken(
        apiBaseUrl: String = DEFAULT_BASE_URL,
        forceRefresh: Boolean = false,
        failedToken: String? = null,
        file: Path = defaultAuthFile(),
        http: HttpClient = defaultHttp,
    ): String? = synchronized(refreshLock) {
        val creds = loadForOrigin(apiBaseUrl, file) ?: return null
        val now = Instant.now().epochSecond
        val freshEnough = creds.accessToken.isNotBlank() && now + REFRESH_SKEW_SEC < creds.expiresAtEpochSec

        if (!forceRefresh && freshEnough) return creds.accessToken
        if (forceRefresh && failedToken != null && creds.accessToken.isNotBlank() && creds.accessToken != failedToken && freshEnough) {
            return creds.accessToken
        }

        if (creds.refreshToken.isBlank()) {
            return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
        }

        val tokenEndpoint = runCatching { discover(creds.apiOrigin, http).tokenEndpoint }.getOrElse { e ->
            logger.warn("Andy OAuth discovery failed during token refresh: {}", e.message)
            return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
        }
        val (status, body) = try {
            postForm(
                tokenEndpoint,
                mapOf(
                    "grant_type" to "refresh_token",
                    "refresh_token" to creds.refreshToken,
                    "client_id" to creds.clientId,
                ),
                http,
            )
        } catch (e: Exception) {
            logger.warn("Andy OAuth token refresh failed: {}", e.message)
            return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
        }

        if (status in 200..299) {
            val json = runCatching { parseJsonObject(body, "refresh response") }.getOrNull() ?: return null
            val accessToken = json.str("access_token")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val nextRefresh = json.str("refresh_token")?.trim()?.takeIf { it.isNotEmpty() } ?: creds.refreshToken
            val expiresIn = (json.int("expires_in") ?: 3600).coerceAtLeast(1)
            val updated = creds.copy(
                accessToken = accessToken,
                refreshToken = nextRefresh,
                expiresAtEpochSec = Instant.now().epochSecond + expiresIn,
            )
            runCatching { save(updated, file) }.onFailure { logger.warn("Failed to persist refreshed Andy token: {}", it.message) }
            return accessToken
        }

        val errCode = runCatching { LenientJson.parseToJsonElement(body).jsonObject.str("error") }.getOrNull()
        if (status == 400 && errCode in setOf("invalid_grant", "invalid_client", "unauthorized_client")) {
            logger.warn("Andy OAuth refresh token rejected ({}); clearing saved credentials — sign in again.", errCode)
            clear(file)
            return null
        }
        logger.warn("Andy OAuth token refresh returned HTTP {}", status)
        return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
    }

    fun fetchAccount(
        apiBaseUrl: String = DEFAULT_BASE_URL,
        file: Path = defaultAuthFile(),
        http: HttpClient = defaultHttp,
    ): AndyAccountInfo? {
        val origin = originOf(apiBaseUrl)
        val token = validAccessToken(origin, file = file, http = http) ?: return null
        val info = try {
            fetchAccountWithToken(origin, token, http)
        } catch (e: UnauthorizedAccountException) {
            val refreshed = validAccessToken(origin, forceRefresh = true, failedToken = token, file = file, http = http)
                ?: return null
            fetchAccountWithToken(origin, refreshed, http)
        }
        loadForOrigin(origin, file)?.let { stored ->
            if (stored.accountId != info.accountId || stored.username != info.username || stored.email != info.email || stored.tier != info.tier) {
                runCatching {
                    save(stored.copy(
                        accountId = info.accountId,
                        username = info.username,
                        email = info.email,
                        tier = info.tier,
                    ), file)
                }
            }
        }
        return info
    }

    fun signOut(
        apiBaseUrl: String? = null,
        file: Path = defaultAuthFile(),
        http: HttpClient = defaultHttp,
    ): Boolean {
        val creds = load(file)
        if (creds != null) {
            val origin = apiBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { originOf(it) }.getOrNull() }
                ?: creds.apiOrigin
            val revEndpoint = runCatching { discover(origin, http).revocationEndpoint }.getOrNull()
            if (!revEndpoint.isNullOrBlank()) {
                if (creds.refreshToken.isNotBlank()) {
                    runCatching {
                        postForm(revEndpoint, mapOf("client_id" to creds.clientId, "token" to creds.refreshToken, "token_type_hint" to "refresh_token"), http)
                    }
                }
                if (creds.accessToken.isNotBlank()) {
                    runCatching {
                        postForm(revEndpoint, mapOf("client_id" to creds.clientId, "token" to creds.accessToken, "token_type_hint" to "access_token"), http)
                    }
                }
            }
        }
        return clear(file)
    }

    private class UnauthorizedAccountException : RuntimeException("401")

    private fun fetchAccountWithToken(origin: String, token: String, http: HttpClient): AndyAccountInfo {
        val req = HttpRequest.newBuilder(URI.create("$origin/api/oauth/me"))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .header("X-Title", CLIENT_TITLE)
            .timeout(Duration.ofSeconds(15))
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (resp.statusCode() == 401) throw UnauthorizedAccountException()
        if (resp.statusCode() !in 200..299) {
            throw AndyAuthException("Failed to fetch Andy account info (HTTP ${resp.statusCode()})")
        }
        val json = parseJsonObject(resp.body(), "/api/oauth/me response")
        return AndyAccountInfo(
            accountId = json.str("account_id").orEmpty(),
            username = json.str("username").orEmpty(),
            email = json.str("email").orEmpty(),
            tier = json.str("tier").orEmpty(),
            usageTier = json.str("usage_tier").orEmpty(),
            authMethod = json.str("auth_method").orEmpty(),
            suspended = json.bool("suspended") ?: false,
            logContentOptIn = json.bool("log_content_opt_in") ?: false,
            usage = json.obj("usage"),
        )
    }

    private fun getJson(url: String, http: HttpClient): JsonObject {
        val req = HttpRequest.newBuilder(URI.create(url))
            .header("Accept", "application/json")
            .header("X-Title", CLIENT_TITLE)
            .timeout(Duration.ofSeconds(15))
            .GET()
            .build()
        val resp = try {
            http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw AndyAuthException("Could not reach $url: ${e.message}", e)
        }
        if (resp.statusCode() !in 200..299) {
            throw AndyAuthException("GET $url failed with HTTP ${resp.statusCode()}")
        }
        return parseJsonObject(resp.body(), url)
    }

    private fun postForm(url: String, params: Map<String, String>, http: HttpClient): Pair<Int, String> {
        val form = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
        }
        val req = HttpRequest.newBuilder(URI.create(url))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .header("X-Title", CLIENT_TITLE)
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
            .build()
        val resp = try {
            http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        } catch (e: Exception) {
            throw AndyAuthException("Could not reach $url: ${e.message}", e)
        }
        return resp.statusCode() to resp.body()
    }

    private fun parseJsonObject(body: String, source: String): JsonObject = try {
        LenientJson.parseToJsonElement(body).jsonObject
    } catch (e: Exception) {
        throw AndyAuthException("Invalid JSON from $source: ${e.message}", e)
    }

    private fun oauthErrorMessage(prefix: String, status: Int, body: String): String {
        val obj = runCatching { LenientJson.parseToJsonElement(body).jsonObject }.getOrNull()
        val detail = obj?.str("error_description")?.takeIf { it.isNotBlank() }
            ?: obj?.str("error")?.takeIf { it.isNotBlank() }
            ?: body.trim().take(200).ifBlank { "HTTP $status" }
        return "$prefix: $detail"
    }

    private fun sleepInterruptible(totalMs: Long, isCancelled: () -> Boolean) {
        val end = System.nanoTime() + totalMs * 1_000_000L
        while (System.nanoTime() < end) {
            if (isCancelled()) return
            val remainingMs = ((end - System.nanoTime()) / 1_000_000L).coerceIn(1L, 250L)
            try {
                Thread.sleep(remainingMs)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw AndyAuthException("Sign-in interrupted.", e)
            }
        }
    }

    private fun restrictOwnerOnly(file: Path) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
        } catch (_: UnsupportedOperationException) {
            val f = file.toFile()
            f.setReadable(false, false)
            f.setReadable(true, true)
            f.setWritable(false, false)
            f.setWritable(true, true)
        } catch (_: Exception) {
            // best effort on non-POSIX filesystems
        }
    }
}
