package org.mindcraftce.mindcraftUnleashed.client.api

import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface McpToolExecutor {
    val perTurnCap: Int
    fun schemas(allowed: Set<String>?): List<ToolSchema>
    suspend fun execute(name: String, argsJson: String): String
}

object McpToolBridge {
    private val logger = LoggerFactory.getLogger("MindcraftMCP")
    private val KNOWN_VERSIONS = setOf("2024-11-05", "2025-03-26", "2025-06-18")
    private const val LATEST_VERSION = "2025-06-18"

    @Volatile private var executor: McpToolExecutor? = null
    @Volatile private var port: Int = 0
    @Volatile private var authKey: String = ""

    class Window internal constructor(
        val token: String,
        internal val allowed: Set<String>,
        internal val cap: Int,
        private val port: Int,
        private val authKey: String,
    ) {
        internal val executedCalls = AtomicInteger(0)
        internal val executionLock = Mutex()
        @Volatile internal var open = true
        internal val running = AtomicInteger(0)
        @Volatile internal var lastActivityMs = System.currentTimeMillis()

        val busy: Boolean get() = running.get() > 0
        val lastActivity: Long get() = lastActivityMs

        // always loopback, acp clis run as local child processes
        val url: String get() = "http://127.0.0.1:$port/mcp/$token"
        val authHeader: String? get() = authKey.takeIf { it.isNotBlank() }?.let { "Bearer $it" }

        val executed: Int get() = executedCalls.get()
    }

    private val windows = ConcurrentHashMap<String, Window>()

    fun attach(executor: McpToolExecutor, port: Int, authKey: String) {
        this.executor = executor
        this.port = port
        this.authKey = authKey
    }

    fun detach() {
        executor = null
        windows.clear()
    }

    fun openWindow(allowed: Set<String>?): Window? {
        val exec = executor ?: return null
        val effective = allowed ?: exec.schemas(null).map { it.function.name }.toSet()
        val window = Window(
            token = UUID.randomUUID().toString().replace("-", ""),
            allowed = effective,
            cap = exec.perTurnCap,
            port = port,
            authKey = authKey,
        )
        windows[window.token] = window
        return window
    }

    fun closeWindow(window: Window) {
        window.open = false
        windows.remove(window.token)
    }

    fun rearm(window: Window): Boolean {
        if (!windows.containsKey(window.token) || executor == null) return false
        window.executedCalls.set(0)
        window.open = true
        return true
    }

    fun pause(window: Window) {
        window.open = false
    }

    fun isOpenWindowTool(name: String): Boolean =
        windows.values.any { it.open && name in it.allowed }

    fun register(server: HttpServer, authKey: String) {
        server.createContext("/mcp/") { ex ->
            try {
                if (!ApiRoutes.checkAuth(ex, authKey)) return@createContext
                if (ex.requestMethod != "POST") {
                    return@createContext ApiRoutes.sendError(ex, 405, "Method not allowed")
                }
                val token = ex.requestURI.path.removePrefix("/mcp/").trim('/')
                if (!windows.containsKey(token)) {
                    return@createContext ApiRoutes.sendError(ex, 404, "Unknown or expired tool window")
                }
                val body = ex.requestBody.bufferedReader().readText()
                val response = handleMessage(token, body)
                if (response == null) {
                    ex.sendResponseHeaders(202, -1)
                    ex.responseBody.close()
                } else {
                    ApiRoutes.sendJson(ex, 200, response.toString())
                }
            } catch (e: Exception) {
                logger.error("MCP request failed", e)
                runCatching { ApiRoutes.sendError(ex, 500, "internal error") }
            }
        }
    }

    fun handleMessage(token: String, body: String): JsonObject? {
        val message = try {
            LenientJson.parseToJsonElement(body) as? JsonObject ?: error("not an object")
        } catch (e: Exception) {
            return errorResponse(null, -32700, "Parse error: ${e.message}")
        }
        val id = message["id"]
        val method = message.str("method") ?: return errorResponse(id, -32600, "Missing method")
        if (id == null) return null // notification
        val window = windows[token] ?: return errorResponse(id, -32000, "Tool window expired")
        val params = message.obj("params")

        return when (method) {
            "initialize" -> {
                val requested = params?.str("protocolVersion")
                result(id, buildJsonObject {
                    put("protocolVersion", if (requested in KNOWN_VERSIONS) requested!! else LATEST_VERSION)
                    putJsonObject("capabilities") { putJsonObject("tools") {} }
                    putJsonObject("serverInfo") {
                        put("name", "mindcraft")
                        put("title", "Mindcraft Unleashed")
                        put("version", "1.0")
                    }
                })
            }
            "ping" -> result(id, buildJsonObject {})
            "tools/list" -> {
                val exec = executor ?: return errorResponse(id, -32000, "Bridge detached")
                result(id, buildJsonObject {
                    putJsonArray("tools") {
                        for (schema in exec.schemas(window.allowed)) {
                            add(buildJsonObject {
                                put("name", schema.function.name)
                                put("description", schema.function.description)
                                put("inputSchema", schema.function.parameters)
                            })
                        }
                    }
                })
            }
            "tools/call" -> handleToolCall(id, window, params)
            else -> errorResponse(id, -32601, "Method not found: $method")
        }
    }

    private fun handleToolCall(id: JsonElement, window: Window, params: JsonObject?): JsonObject {
        val exec = executor ?: return errorResponse(id, -32000, "Bridge detached")
        val name = params?.str("name") ?: return errorResponse(id, -32602, "Missing tool name")
        val argsJson = params.obj("arguments")?.toString() ?: "{}"

        // tool failures go back as isError results, not json-rpc errors
        fun toolError(text: String) = result(id, buildJsonObject {
            putJsonArray("content") {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", text)
                })
            }
            put("isError", true)
        })

        if (!window.open) return toolError("This tool window is closed; the turn is over.")
        if (name !in window.allowed) {
            return toolError("Tool '$name' is not granted for this directive. " +
                "Available: ${window.allowed.joinToString(", ")}")
        }
        if (window.executedCalls.incrementAndGet() > window.cap) {
            window.executedCalls.decrementAndGet()
            return toolError("Tool budget for this reply is exhausted (${window.cap} calls). " +
                "Finish your reply now: summarize progress, or call taskDone/taskBlocked.")
        }

        window.running.incrementAndGet()
        window.lastActivityMs = System.currentTimeMillis()
        val text = try {
            runBlocking {
                window.executionLock.withLock { exec.execute(name, argsJson) }
            }
        } catch (e: Exception) {
            logger.error("MCP tool '$name' failed", e)
            return toolError("Error executing '$name': ${e.message}")
        } finally {
            window.running.decrementAndGet()
            window.lastActivityMs = System.currentTimeMillis()
        }

        return result(id, buildJsonObject {
            putJsonArray("content") {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", text)
                })
            }
            put("isError", text.startsWith("Error"))
        })
    }

    private fun result(id: JsonElement, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun errorResponse(id: JsonElement?, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id ?: JsonNull)
        putJsonObject("error") {
            put("code", code)
            put("message", message)
        }
    }
}
