package org.mindcraftce.packagecli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/**
 * OAuth 2.0 Device Authorization Grant + token store for Andy API (Mindcraft CE).
 * Uses the exact same on-disk schema as core's AndyAuth so CLI/web sign-in works
 * seamlessly across all bots launched in the package.
 */
object AndyOAuth {
    const val DEFAULT_BASE_URL = "https://andy.mindcraft-ce.com/api/v1"
    const val DEFAULT_ORIGIN = "https://andy.mindcraft-ce.com"
    const val DEFAULT_MODEL = "auto/mindcraft"
    const val ENV_AUTH_FILE = "ANDY_AUTH_FILE"
    const val CLIENT_TITLE = "mindcraft-unleashed"

    @Serializable
    data class Credentials(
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

    data class Discovery(
        val apiOrigin: String,
        val issuer: String,
        val clientId: String,
        val scopes: List<String>,
        val deviceAuthorizationEndpoint: String,
        val tokenEndpoint: String,
        val revocationEndpoint: String? = null,
    )

    data class DeviceAuth(
        val discovery: Discovery,
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String? = null,
        val expiresInSec: Int = 600,
        val intervalSec: Int = 5,
    )

    data class AccountInfo(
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

    private val defaultHttp: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private val refreshLock = Any()
    private val discoveryCache = ConcurrentHashMap<String, Pair<Discovery, Long>>()
    private const val DISCOVERY_TTL_SEC = 600L
    private const val REFRESH_SKEW_SEC = 60L

    fun authFile(layout: Layout, vars: Map<String, String> = System.getenv()): Path {
        System.getProperty("mindcraft.andy.authFile")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return Path.of(it).toAbsolutePath().normalize()
        }
        vars[ENV_AUTH_FILE]?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return Path.of(it).toAbsolutePath().normalize()
        }
        return layout.andyAuthFile
    }

    fun originOf(apiBaseUrl: String): String {
        val raw = apiBaseUrl.trim().ifEmpty { DEFAULT_BASE_URL }
        val uri = try {
            URI(raw)
        } catch (e: Exception) {
            throw PackageException("invalid Andy API URL '$raw': ${e.message}")
        }
        val scheme = uri.scheme?.lowercase() ?: throw PackageException("Andy API URL must include http:// or https://")
        if (scheme != "https" && scheme != "http") throw PackageException("unsupported Andy API URL scheme '$scheme'")
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: throw PackageException("Andy API URL is missing host")
        val port = uri.port
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (port > 0 && !defaultPort) "$scheme://$host:$port" else "$scheme://$host"
    }

    fun load(file: Path): Credentials? {
        if (!file.isRegularFile()) return null
        return runCatching {
            PkgJson.decodeFromString(Credentials.serializer(), Files.readString(file, StandardCharsets.UTF_8))
        }.getOrNull()
    }

    fun loadForOrigin(apiBaseUrl: String, file: Path): Credentials? {
        val creds = load(file) ?: return null
        val targetOrigin = runCatching { originOf(apiBaseUrl) }.getOrNull() ?: return null
        val storedOrigin = runCatching { originOf(creds.apiOrigin) }.getOrNull() ?: return null
        return creds.takeIf { storedOrigin == targetOrigin }
    }

    fun save(creds: Credentials, file: Path) {
        val normalized = file.toAbsolutePath().normalize()
        val encoded = PkgJson.encodeToString(Credentials.serializer(), creds) + "\n"
        writeAtomically(normalized, encoded)
        DotEnv.restrict(normalized)
    }

    fun clear(file: Path): Boolean = runCatching { Files.deleteIfExists(file) }.getOrDefault(false)

    fun clearDiscoveryCache() = discoveryCache.clear()

    fun discover(apiBaseUrl: String = DEFAULT_BASE_URL, http: HttpClient = defaultHttp, forceRefresh: Boolean = false): Discovery {
        val origin = originOf(apiBaseUrl)
        val now = Instant.now().epochSecond
        if (!forceRefresh && http === defaultHttp) {
            discoveryCache[origin]?.let { (cached, expiresAt) -> if (now < expiresAt) return cached }
        }
        val publicCfg = getJson("$origin/api/public-config", http)
        val oauth = publicCfg["oauth"] as? JsonObject
            ?: throw PackageException("Andy server at $origin does not advertise OAuth sign-in (/api/public-config missing oauth)")
        val issuer = oauth.s("issuer")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("Andy OAuth config at $origin is missing issuer")
        val clientId = oauth.s("client_id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("Andy OAuth config at $origin is missing client_id")
        val scopes = (oauth["scopes"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?.ifEmpty { null }
            ?: listOf("openid", "profile", "email", "offline_access")

        val wellKnown = getJson("$issuer/.well-known/openid-configuration", http)
        val deviceEndpoint = wellKnown.s("device_authorization_endpoint")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("OIDC issuer $issuer does not advertise device_authorization_endpoint")
        val tokenEndpoint = wellKnown.s("token_endpoint")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("OIDC issuer $issuer does not advertise token_endpoint")
        val revocationEndpoint = wellKnown.s("revocation_endpoint")?.trim()?.takeIf { it.isNotEmpty() }

        val result = Discovery(origin, issuer, clientId, scopes, deviceEndpoint, tokenEndpoint, revocationEndpoint)
        if (http === defaultHttp) discoveryCache[origin] = result to (now + DISCOVERY_TTL_SEC)
        return result
    }

    fun startDeviceFlow(apiBaseUrl: String = DEFAULT_BASE_URL, http: HttpClient = defaultHttp): DeviceAuth {
        val discovery = discover(apiBaseUrl, http, forceRefresh = true)
        val (status, body) = postForm(
            discovery.deviceAuthorizationEndpoint,
            mapOf("client_id" to discovery.clientId, "scope" to discovery.scopes.joinToString(" ")),
            http,
        )
        if (status !in 200..299) throw PackageException(oauthErrorMessage("Device authorization failed", status, body))
        val json = parseJsonObject(body, "device authorization response")
        val deviceCode = json.s("device_code")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("device authorization response missing device_code")
        val userCode = json.s("user_code")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("device authorization response missing user_code")
        val verificationUri = json.s("verification_uri")?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PackageException("device authorization response missing verification_uri")
        val verificationUriComplete = json.s("verification_uri_complete")?.trim()?.takeIf { it.isNotEmpty() }
        val expiresIn = (json.i("expires_in") ?: 600).coerceIn(30, 3600)
        val interval = (json.i("interval") ?: 5).coerceIn(0, 60)
        return DeviceAuth(discovery, deviceCode, userCode, verificationUri, verificationUriComplete, expiresIn, interval)
    }

    fun pollDeviceToken(
        auth: DeviceAuth,
        file: Path,
        http: HttpClient = defaultHttp,
        isCancelled: () -> Boolean = { false },
    ): Credentials {
        val deadlineNs = System.nanoTime() + Duration.ofSeconds(auth.expiresInSec.toLong()).toNanos()
        var intervalMs = if (auth.intervalSec <= 0) 20L else auth.intervalSec * 1000L
        while (System.nanoTime() < deadlineNs) {
            if (isCancelled()) throw PackageException("sign-in cancelled")
            sleepInterruptible(intervalMs, isCancelled)
            if (isCancelled()) throw PackageException("sign-in cancelled")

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
                val accessToken = json.s("access_token")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw PackageException("token response missing access_token")
                val refreshToken = json.s("refresh_token")?.trim().orEmpty()
                val expiresIn = (json.i("expires_in") ?: 3600).coerceAtLeast(1)
                val now = Instant.now().epochSecond
                val info = runCatching { fetchAccountWithToken(auth.discovery.apiOrigin, accessToken, http) }.getOrNull()
                val creds = Credentials(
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

            val errObj = runCatching { PkgJson.parseToJsonElement(body).jsonObject }.getOrNull()
            when (errObj?.s("error")?.trim()) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    intervalMs += 5_000L
                    continue
                }
                "expired_token" -> throw PackageException("sign-in code expired; start sign-in again")
                "access_denied" -> throw PackageException("sign-in was cancelled or denied")
                else -> throw PackageException(oauthErrorMessage("Sign-in failed", status, body))
            }
        }
        throw PackageException("sign-in timed out before approval")
    }

    fun validAccessToken(
        apiBaseUrl: String,
        file: Path,
        forceRefresh: Boolean = false,
        failedToken: String? = null,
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

        val tokenEndpoint = runCatching { discover(creds.apiOrigin, http).tokenEndpoint }.getOrNull()
            ?: return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
        val (status, body) = runCatching {
            postForm(
                tokenEndpoint,
                mapOf("grant_type" to "refresh_token", "refresh_token" to creds.refreshToken, "client_id" to creds.clientId),
                http,
            )
        }.getOrNull() ?: return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }

        if (status in 200..299) {
            val json = runCatching { parseJsonObject(body, "refresh response") }.getOrNull() ?: return null
            val accessToken = json.s("access_token")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val nextRefresh = json.s("refresh_token")?.trim()?.takeIf { it.isNotEmpty() } ?: creds.refreshToken
            val expiresIn = (json.i("expires_in") ?: 3600).coerceAtLeast(1)
            runCatching {
                save(creds.copy(accessToken = accessToken, refreshToken = nextRefresh, expiresAtEpochSec = Instant.now().epochSecond + expiresIn), file)
            }
            return accessToken
        }

        val errCode = runCatching { PkgJson.parseToJsonElement(body).jsonObject.s("error") }.getOrNull()
        if (status == 400 && errCode in setOf("invalid_grant", "invalid_client", "unauthorized_client")) {
            clear(file)
            return null
        }
        return creds.accessToken.takeIf { !forceRefresh && it.isNotBlank() && now < creds.expiresAtEpochSec }
    }

    fun fetchAccount(apiBaseUrl: String, file: Path, http: HttpClient = defaultHttp): AccountInfo? {
        val origin = originOf(apiBaseUrl)
        val token = validAccessToken(origin, file, http = http) ?: return null
        val info = try {
            fetchAccountWithToken(origin, token, http)
        } catch (_: UnauthorizedAccountException) {
            val refreshed = validAccessToken(origin, file, forceRefresh = true, failedToken = token, http = http) ?: return null
            fetchAccountWithToken(origin, refreshed, http)
        }
        loadForOrigin(origin, file)?.let { stored ->
            if (stored.accountId != info.accountId || stored.username != info.username || stored.email != info.email || stored.tier != info.tier) {
                runCatching { save(stored.copy(accountId = info.accountId, username = info.username, email = info.email, tier = info.tier), file) }
            }
        }
        return info
    }

    fun signOut(apiBaseUrl: String?, file: Path, http: HttpClient = defaultHttp): Boolean {
        val creds = load(file)
        if (creds != null) {
            val origin = apiBaseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { originOf(it) }.getOrNull() } ?: creds.apiOrigin
            val rev = runCatching { discover(origin, http).revocationEndpoint }.getOrNull()
            if (!rev.isNullOrBlank()) {
                if (creds.refreshToken.isNotBlank()) {
                    runCatching { postForm(rev, mapOf("client_id" to creds.clientId, "token" to creds.refreshToken, "token_type_hint" to "refresh_token"), http) }
                }
                if (creds.accessToken.isNotBlank()) {
                    runCatching { postForm(rev, mapOf("client_id" to creds.clientId, "token" to creds.accessToken, "token_type_hint" to "access_token"), http) }
                }
            }
        }
        return clear(file)
    }

    fun statusJson(
        apiBaseUrl: String = DEFAULT_BASE_URL,
        file: Path,
        refreshAccount: Boolean = false,
        http: HttpClient = defaultHttp,
    ): JsonObject {
        val targetBase = apiBaseUrl.trim().ifEmpty { DEFAULT_BASE_URL }
        val origin = runCatching { originOf(targetBase) }.getOrDefault(DEFAULT_ORIGIN)
        var account: AccountInfo? = null
        var refreshError: String? = null
        if (refreshAccount) {
            try {
                account = fetchAccount(targetBase, file, http)
            } catch (e: Exception) {
                refreshError = e.message
            }
        }
        val stored = loadForOrigin(targetBase, file)
        return buildJsonObject {
            put("origin", origin)
            put("signedIn", stored != null)
            put("accountId", account?.accountId ?: stored?.accountId.orEmpty())
            put("username", account?.username ?: stored?.username.orEmpty())
            put("email", account?.email ?: stored?.email.orEmpty())
            put("tier", account?.tier ?: stored?.tier.orEmpty())
            put("authFile", file.toString())
            account?.let { a ->
                put("usageTier", a.usageTier)
                put("suspended", a.suspended)
                put("logContentOptIn", a.logContentOptIn)
                a.usage?.let { put("usage", it) }
            }
            refreshError?.let { put("refreshError", it) }
        }
    }

    private class UnauthorizedAccountException : RuntimeException("401")

    private fun fetchAccountWithToken(origin: String, token: String, http: HttpClient): AccountInfo {
        val req = HttpRequest.newBuilder(URI.create("$origin/api/oauth/me"))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
            .header("X-Title", CLIENT_TITLE)
            .timeout(Duration.ofSeconds(15))
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (resp.statusCode() == 401) throw UnauthorizedAccountException()
        if (resp.statusCode() !in 200..299) throw PackageException("failed to fetch Andy account info (HTTP ${resp.statusCode()})")
        val json = parseJsonObject(resp.body(), "/api/oauth/me response")
        return AccountInfo(
            accountId = json.s("account_id").orEmpty(),
            username = json.s("username").orEmpty(),
            email = json.s("email").orEmpty(),
            tier = json.s("tier").orEmpty(),
            usageTier = json.s("usage_tier").orEmpty(),
            authMethod = json.s("auth_method").orEmpty(),
            suspended = (json["suspended"] as? JsonPrimitive)?.booleanOrNull ?: false,
            logContentOptIn = (json["log_content_opt_in"] as? JsonPrimitive)?.booleanOrNull ?: false,
            usage = json["usage"] as? JsonObject,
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
            throw PackageException("could not reach $url: ${e.message}")
        }
        if (resp.statusCode() !in 200..299) throw PackageException("GET $url failed with HTTP ${resp.statusCode()}")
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
            throw PackageException("could not reach $url: ${e.message}")
        }
        return resp.statusCode() to resp.body()
    }

    private fun parseJsonObject(body: String, source: String): JsonObject = try {
        PkgJson.parseToJsonElement(body).jsonObject
    } catch (e: Exception) {
        throw PackageException("invalid JSON from $source: ${e.message}")
    }

    private fun oauthErrorMessage(prefix: String, status: Int, body: String): String {
        val obj = runCatching { PkgJson.parseToJsonElement(body).jsonObject }.getOrNull()
        val detail = obj?.s("error_description")?.takeIf { it.isNotBlank() }
            ?: obj?.s("error")?.takeIf { it.isNotBlank() }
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
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw PackageException("sign-in interrupted")
            }
        }
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
}
