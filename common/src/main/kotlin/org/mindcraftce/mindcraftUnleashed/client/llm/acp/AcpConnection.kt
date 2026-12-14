package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolBridge
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.bool
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.io.BufferedWriter
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class AcpRequestException(val code: Int, message: String, val data: JsonElement?) :
    RuntimeException(message)

// one acp subprocess over newline-delimited json-rpc 2.0 stdio
class AcpConnection private constructor(private val spec: Spec) {

    data class Spec(
        val command: List<String>,
        val env: Map<String, String>,
        val autoApprove: Boolean,
        // process per lane so long turns don't block other roles
        val lane: String = "main",
        val jail: AcpJail? = null,
    ) {
        init {
            require(command.isNotEmpty()) { "ACP command must not be empty" }
        }
        val display: String get() = command.joinToString(" ")
    }

    private val logger = LoggerFactory.getLogger("MindcraftACP")
    private val startLock = Mutex()
    @Volatile private var process: Process? = null
    @Volatile private var writer: BufferedWriter? = null
    private val writeLock = Any()

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()

    private val sessionListeners = ConcurrentHashMap<String, (JsonObject) -> Unit>()

    @Volatile var authenticated = false

    // bumped on every restart
    @Volatile var generation = 0L
        private set

    @Volatile var agentInfo: JsonObject? = null
        private set

    fun supportsImageInput(): Boolean =
        agentInfo?.obj("agentCapabilities")?.obj("promptCapabilities")?.bool("image") == true

    fun addSessionListener(sessionId: String, listener: (JsonObject) -> Unit) {
        sessionListeners[sessionId] = listener
    }

    fun removeSessionListener(sessionId: String) {
        sessionListeners.remove(sessionId)
    }

    suspend fun ensureStarted(timeoutMs: Long) {
        if (process?.isAlive == true) return
        startLock.withLock {
            if (process?.isAlive == true) return
            start(timeoutMs)
        }
    }

    private suspend fun start(timeoutMs: Long) {
        failAllPending("ACP agent process restarting")

        logger.info("Starting ACP agent: ${spec.display} (${spec.lane})")
        authenticated = false
        generation++
        val builder = ProcessBuilder(spec.command)
        // inherited CLAUDECODE trips claude-agent-acp's nested session guard, drop it since the agent has its own stdio (acpEnv can still add it back)
        builder.environment().remove("CLAUDECODE")
        builder.environment().putAll(spec.env)
        val proc = try {
            builder.start()
        } catch (e: Exception) {
            throw IllegalStateException(
                "Failed to launch ACP agent '${spec.display}'. Is it installed and on PATH? (${e.message})", e)
        }
        process = proc
        writer = proc.outputStream.bufferedWriter()

        Thread({ readLoop(proc) }, "acp-reader-${spec.command.first()}").apply {
            isDaemon = true
            start()
        }
        Thread({ stderrLoop(proc) }, "acp-stderr-${spec.command.first()}").apply {
            isDaemon = true
            start()
        }

        val result = withTimeout(timeoutMs) {
            request("initialize", buildJsonObject {
                put("protocolVersion", 1)
                putJsonObject("clientCapabilities") {
                    // only advertise fs when there's a jail
                    putJsonObject("fs") {
                        put("readTextFile", spec.jail != null)
                        put("writeTextFile", spec.jail != null)
                    }
                    put("terminal", false)
                }
                putJsonObject("clientInfo") {
                    put("name", "mindcraft-unleashed")
                    put("title", "Mindcraft Unleashed")
                    put("version", "1.0")
                }
            })
        }.jsonObject
        agentInfo = result
        val name = result.obj("agentInfo")?.str("name") ?: spec.command.first()
        logger.info("ACP agent ready: $name ${result.obj("agentInfo")?.str("version") ?: ""} (${spec.lane}, protocolVersion=${result["protocolVersion"]})")
    }

    suspend fun request(method: String, params: JsonObject): JsonElement {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        try {
            send {
                put("id", id)
                put("method", method)
                put("params", params)
            }
            return deferred.await()
        } finally {
            pending.remove(id)
        }
    }

    fun notify(method: String, params: JsonObject) = send {
        put("method", method)
        put("params", params)
    }

    private fun send(body: JsonObjectBuilder.() -> Unit) {
        val w = writer ?: throw IllegalStateException("ACP connection not started")
        val line = buildJsonObject {
            put("jsonrpc", "2.0")
            body()
        }.toString()
        synchronized(writeLock) {
            w.write(line)
            w.write("\n")
            w.flush()
        }
    }

    private fun readLoop(proc: Process) {
        try {
            proc.inputStream.bufferedReader().forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                try {
                    dispatch(LenientJson.parseToJsonElement(line).jsonObject)
                } catch (e: Exception) {
                    logger.warn("ACP: undecodable message from agent: ${line.take(300)} (${e.message})")
                }
            }
        } catch (e: Exception) {
            logger.warn("ACP: reader for '${spec.display}' terminated: ${e.message}")
        } finally {
            failAllPending("ACP agent process exited (${spec.display})")
        }
    }

    private fun stderrLoop(proc: Process) {
        try {
            proc.errorStream.bufferedReader().forEachLine { line ->
                if (line.isNotBlank()) logger.info("[${spec.command.first()}] $line")
            }
        } catch (_: Exception) {
            // readLoop handles the exit
        }
    }

    private fun dispatch(message: JsonObject) {
        val id = (message["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
        val method = message.str("method")
        when {
            method == null && id != null -> {
                val deferred = pending.remove(id) ?: run {
                    logger.debug("ACP: response for unknown/abandoned request id=$id")
                    return
                }
                val error = message.obj("error")
                if (error != null) {
                    deferred.completeExceptionally(
                        AcpRequestException(error.int("code") ?: 0, error.str("message") ?: "unknown ACP error", error["data"]))
                } else {
                    deferred.complete(message["result"] ?: JsonNull)
                }
            }
            method != null && id != null -> handleAgentRequest(id, method, message.obj("params"))
            method != null -> handleNotification(method, message.obj("params"))
            else -> logger.warn("ACP: message with neither id nor method: ${message.toString().take(200)}")
        }
    }

    private fun handleNotification(method: String, params: JsonObject?) {
        if (method != "session/update" || params == null) return
        val listener = sessionListeners[params.str("sessionId") ?: return] ?: return
        val update = params.obj("update") ?: return
        try {
            listener(update)
        } catch (e: Exception) {
            logger.warn("ACP: session/update listener failed: ${e.message}")
        }
    }

    private fun handleAgentRequest(id: Long, method: String, params: JsonObject?) {
        when (method) {
            "session/request_permission" -> send {
                put("id", id)
                put("result", permissionAnswer(params))
            }
            "fs/read_text_file", "fs/write_text_file" -> {
                val answer = spec.jail?.let { fileRequest(it, method, params) }
                    ?: Result.failure(IllegalStateException("Method not supported by Mindcraft ACP client: $method"))
                send {
                    put("id", id)
                    answer.fold(
                        onSuccess = { put("result", it) },
                        onFailure = { e ->
                            putJsonObject("error") {
                                put("code", -32000)
                                put("message", e.message ?: "refused")
                            }
                        },
                    )
                }
            }
            else -> send {
                put("id", id)
                putJsonObject("error") {
                    put("code", -32601)
                    put("message", "Method not supported by Mindcraft ACP client: $method")
                }
            }
        }
    }

    private fun permissionAnswer(params: JsonObject?): JsonObject {
        val options = params?.arr("options")?.mapNotNull { it as? JsonObject }.orEmpty()
        val mindcraftTool = isMindcraftToolRequest(params)
        val allowed = mindcraftTool || spec.jail?.let { jailAllows(it, params) } ?: spec.autoApprove
        val wanted = if (allowed) listOf("allow_once", "allow_always")
                     else listOf("reject_once", "reject_always")
        val choice = wanted.firstNotNullOfOrNull { kind -> options.firstOrNull { it.str("kind") == kind } }
        val title = params?.obj("toolCall")?.str("title") ?: "tool call"
        logger.info("ACP: permission request for '$title' -> ${choice?.str("kind") ?: "cancelled"}" +
            if (mindcraftTool) " (mindcraft MCP tool)" else "")
        return buildJsonObject {
            putJsonObject("outcome") {
                if (choice != null) {
                    put("outcome", "selected")
                    put("optionId", choice.str("optionId") ?: "")
                } else {
                    put("outcome", "cancelled")
                }
            }
        }
    }

    private fun jailAllows(jail: AcpJail, params: JsonObject?): Boolean {
        val call = params?.obj("toolCall") ?: return false
        val kind = call.str("kind") ?: return false
        val paths = call.arr("locations")?.mapNotNull { (it as? JsonObject)?.str("path") }.orEmpty().map { Paths.get(it) }
        if (paths.isEmpty()) return kind == "think"
        return when (kind) {
            "read", "search" -> paths.all(jail::canRead)
            "edit", "delete", "move" -> paths.all(jail::canWrite)
            else -> false
        }
    }

    private fun fileRequest(jail: AcpJail, method: String, params: JsonObject?): Result<JsonObject> = runCatching {
        val raw = params?.str("path") ?: throw IllegalArgumentException("path required")
        val path = Paths.get(raw).let { if (it.isAbsolute) it else jail.writeRoot.resolve(it) }
        if (method == "fs/write_text_file") {
            if (!jail.canWrite(path)) throw SecurityException("writing outside the sandbox is refused: $raw (write under ${jail.writeRoot})")
            Files.createDirectories(path.toAbsolutePath().parent)
            Files.writeString(path, params.str("content") ?: "")
            logger.info("ACP jail: wrote {}", jail.writeRoot.relativize(path.toAbsolutePath().normalize()))
            buildJsonObject {}
        } else {
            if (!jail.canRead(path)) throw SecurityException("reading outside the sandbox is refused: $raw")
            if (!Files.isRegularFile(path)) throw IllegalArgumentException("no such file: $raw")
            val lines = Files.readAllLines(path)
            val from = ((params.int("line") ?: 1) - 1).coerceIn(0, lines.size)
            val limit = params.int("limit") ?: lines.size
            buildJsonObject { put("content", lines.drop(from).take(limit).joinToString("\n")) }
        }
    }.onFailure { logger.info("ACP jail: {} {} refused: {}", method, params?.str("path"), it.message) }

    // claude code names mcp tools mcp__mindcraft__<tool>, other agents just show the tool name as title
    private fun isMindcraftToolRequest(params: JsonObject?): Boolean {
        val toolCall = params?.obj("toolCall") ?: return false
        if ("mcp__mindcraft__" in toolCall.toString()) return true
        val title = toolCall.str("title") ?: return false
        return McpToolBridge.isOpenWindowTool(title.removePrefix("mindcraft__").substringBefore(" ").trim())
    }

    private fun failAllPending(reason: String) {
        for (id in pending.keys.toList()) pending.remove(id)?.completeExceptionally(IllegalStateException(reason))
    }

    fun close() {
        failAllPending("ACP connection closed")
        process?.destroy()
        process = null
        writer = null
    }

    companion object {
        internal fun create(spec: Spec) = AcpConnection(spec)
    }
}

object AcpConnections {
    private val connections = ConcurrentHashMap<AcpConnection.Spec, AcpConnection>()

    @Volatile var shuttingDown = false
        private set

    init {
        Runtime.getRuntime().addShutdownHook(Thread({
            shuttingDown = true
            connections.values.forEach { it.close() }
        }, "acp-shutdown"))
    }

    fun get(spec: AcpConnection.Spec): AcpConnection =
        connections.computeIfAbsent(spec) { AcpConnection.create(it) }

    fun release(connection: AcpConnection) {
        connections.entries.removeIf { it.value === connection }
        connection.close()
    }

    fun tokenize(commandLine: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        for (c in commandLine) {
            when {
                quote != null -> if (c == quote) quote = null else current.append(c)
                c == '"' || c == '\'' -> quote = c
                c.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.clear()
                    }
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }
}

