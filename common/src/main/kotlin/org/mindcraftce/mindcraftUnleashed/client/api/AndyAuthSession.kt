package org.mindcraftce.mindcraftUnleashed.client.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAccountInfo
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAuth
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyAuthException
import org.mindcraftce.mindcraftUnleashed.core.llm.AndyDeviceAuthorization
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages interactive OAuth Device Authorization sign-in for the in-mod dashboard API.
 */
object AndyAuthSession {
    private data class LoginState(
        val state: String = "idle",
        val origin: String = "",
        val userCode: String? = null,
        val verificationUri: String? = null,
        val verificationUriComplete: String? = null,
        val error: String? = null,
        val cancel: AtomicBoolean = AtomicBoolean(false),
    )

    private val lock = Any()
    private val current = AtomicReference(LoginState())

    fun statusJson(apiBaseUrl: String = AndyAuth.DEFAULT_BASE_URL, refreshAccount: Boolean = false): JsonObject {
        val targetBase = apiBaseUrl.trim().ifEmpty { AndyAuth.DEFAULT_BASE_URL }
        val origin = runCatching { AndyAuth.originOf(targetBase) }.getOrDefault(AndyAuth.DEFAULT_ORIGIN)
        var account: AndyAccountInfo? = null
        var refreshError: String? = null
        if (refreshAccount) {
            try {
                account = AndyAuth.fetchAccount(targetBase)
            } catch (e: Exception) {
                refreshError = e.message
            }
        }
        val stored = AndyAuth.loadForOrigin(targetBase)
        val login = current.get()
        return buildJsonObject {
            put("origin", origin)
            put("signedIn", stored != null)
            put("accountId", account?.accountId ?: stored?.accountId.orEmpty())
            put("username", account?.username ?: stored?.username.orEmpty())
            put("email", account?.email ?: stored?.email.orEmpty())
            put("tier", account?.tier ?: stored?.tier.orEmpty())
            account?.let { a ->
                put("usageTier", a.usageTier)
                put("suspended", a.suspended)
                put("logContentOptIn", a.logContentOptIn)
                a.usage?.let { put("usage", it) }
            }
            refreshError?.let { put("refreshError", it) }
            put("login", buildJsonObject {
                put("state", login.state)
                if (login.origin.isNotEmpty()) put("origin", login.origin)
                login.userCode?.let { put("userCode", it) }
                login.verificationUri?.let { put("verificationUri", it) }
                login.verificationUriComplete?.let { put("verificationUriComplete", it) }
                login.error?.let { put("error", it) }
            })
        }
    }

    fun startLogin(apiBaseUrl: String = AndyAuth.DEFAULT_BASE_URL): JsonObject {
        val targetBase = apiBaseUrl.trim().ifEmpty { AndyAuth.DEFAULT_BASE_URL }
        val auth: AndyDeviceAuthorization = AndyAuth.startDeviceFlow(targetBase)
        val cancel = AtomicBoolean(false)
        val pending = LoginState(
            state = "pending",
            origin = auth.discovery.apiOrigin,
            userCode = auth.userCode,
            verificationUri = auth.verificationUri,
            verificationUriComplete = auth.verificationUriComplete,
            cancel = cancel,
        )
        synchronized(lock) {
            current.getAndSet(pending).cancel.set(true)
        }
        Thread({
            try {
                AndyAuth.pollDeviceToken(auth, isCancelled = { cancel.get() })
                current.compareAndSet(pending, LoginState(state = "done", origin = auth.discovery.apiOrigin))
            } catch (e: AndyAuthException) {
                val msg = if (cancel.get()) null else (e.message ?: "Sign-in failed")
                current.compareAndSet(pending, LoginState(state = if (cancel.get()) "idle" else "error", origin = auth.discovery.apiOrigin, error = msg))
            } catch (e: Exception) {
                val msg = if (cancel.get()) null else (e.message ?: "Sign-in failed")
                current.compareAndSet(pending, LoginState(state = if (cancel.get()) "idle" else "error", origin = auth.discovery.apiOrigin, error = msg))
            }
        }, "andy-oauth-poll").apply { isDaemon = true }.start()
        return statusJson(targetBase, refreshAccount = false)
    }

    fun cancelLogin(apiBaseUrl: String = AndyAuth.DEFAULT_BASE_URL): JsonObject {
        synchronized(lock) {
            current.getAndSet(LoginState()).cancel.set(true)
        }
        return statusJson(apiBaseUrl, refreshAccount = false)
    }

    fun logout(apiBaseUrl: String = AndyAuth.DEFAULT_BASE_URL): JsonObject {
        synchronized(lock) {
            current.getAndSet(LoginState()).cancel.set(true)
        }
        val targetBase = apiBaseUrl.trim().ifEmpty { AndyAuth.DEFAULT_BASE_URL }
        AndyAuth.signOut(targetBase)
        return statusJson(targetBase, refreshAccount = false)
    }
}
