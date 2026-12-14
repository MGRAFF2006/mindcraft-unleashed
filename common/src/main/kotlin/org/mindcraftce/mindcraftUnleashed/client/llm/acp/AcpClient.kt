package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolBridge
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

// LlmClient over a local acp subprocess, reuses a session while history only grows and sends tools inline or over mcp
class AcpClient(
    private val config: LlmConfig,
    private val cwdOverride: Path? = null,
    private val lane: String = "main",
    private val jailReadRoots: List<Path> = emptyList(),
) : LlmClient {
    override val providerName = "acp:${config.provider.trim().lowercase()}"

    private val logger = LoggerFactory.getLogger("MindcraftACP")
    private val tag = "$providerName[$lane]"
    @Volatile private var warnedAboutNativeTools = false
    @Volatile private var warnedAboutBridgeDown = false

    private val agentKey: String? = config.apiKey.trim().takeIf { it.isNotEmpty() }?.let { key ->
        foreignKey(config.provider, key)?.let { owner ->
            logger.warn("$tag: apiKey looks like $owner's key, not this agent's; it is not passed to the agent (remove it, or set acpAuthMethod)")
            null
        } ?: key
    }

    private val connection: AcpConnection by lazy {
        val commandLine = LlmProviders.resolveAcpCommand(config)
        check(commandLine.isNotBlank()) {
            "ACP provider '${config.provider}' has no command: set llm.acpCommand " +
                "(like \"claude-agent-acp\") or use a preset (claude-code, codex, antigravity)"
        }
        val env = buildMap {
            putAll(config.acpEnv)
            val keyVar = LlmProviders.find(config.provider)?.apiKeyEnvVar ?: ""
            if (agentKey != null && keyVar.isNotBlank() && keyVar !in this) put(keyVar, agentKey)
        }
        AcpConnections.get(AcpConnection.Spec(
            command = AcpConnections.tokenize(commandLine),
            env = env,
            autoApprove = config.acpAutoApprove,
            lane = lane,
            jail = if (config.acpFilePolicy == "jail") AcpJail(workspaceDir(), jailReadRoots) else null,
        ))
    }

    fun release() = AcpConnections.release(connection)

    private class Conversation(
        val sessionId: String,
        var sent: List<Int>,
        val tools: Set<String>?,
        val window: McpToolBridge.Window?,
        val generation: Long,
        var lastReply: String?,
    )

    // keyed by system prompt hash so loops sharing a lane keep their own sessions
    private val conversations = LinkedHashMap<Int, Conversation>()
    private val conversationLocks = ConcurrentHashMap<Int, Mutex>()

    override suspend fun chatCompletion(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        onToken: ((String) -> Unit)?
    ): LlmResponse {
        if (!tools.isNullOrEmpty() && !config.acpExposeTools && !warnedAboutNativeTools) {
            warnedAboutNativeTools = true
            logger.warn("$tag: native tool schemas are not supported over ACP and were " +
                "dropped; set nativeToolCalls=false (inline prompts) or acpExposeTools=true (MCP)")
        }
        val key = messages.firstOrNull()?.let(::fingerprint) ?: 0
        val lock = conversationLocks.computeIfAbsent(key) { Mutex() }
        return lock.withLock { turn(key, messages, tools, onToken) }
    }

    private suspend fun turn(key: Int, messages: List<ChatMessage>, tools: List<ToolSchema>?, onToken: ((String) -> Unit)?): LlmResponse {
        val toolNames = if (config.acpExposeTools) tools?.map { it.function.name }?.toSet() else null
        val setupMs = config.timeoutSeconds.toLong() * 1000
        val started = System.currentTimeMillis()
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val activity = TurnActivity()
        var conversation: Conversation? = null
        var reused = false
        var sentCount = 0

        try {
            connection.ensureStarted(setupMs)
            val images = messages.lastOrNull { !it.images.isNullOrEmpty() }?.images.orEmpty()
            val sendImages = images.isNotEmpty() && connection.supportsImageInput()

            val (conv, delta) = withTimeout(setupMs) { session(key, messages, toolNames) }
            conversation = conv
            reused = delta != null
            sentCount = delta?.size ?: messages.size
            val text = if (delta != null) renderDelta(delta, conv.window != null, images.isNotEmpty() && !sendImages)
                else renderTranscript(messages, mcpTools = conv.window != null, droppedImages = images.isNotEmpty() && !sendImages)

            connection.addSessionListener(conv.sessionId) { update ->
                activity.touch()
                collectUpdate(update, content, reasoning, activity, onToken)
            }
            var stopped: String? = null
            val result = try {
                coroutineScope {
                    val prompt = async {
                        connection.request("session/prompt", buildJsonObject {
                            put("sessionId", conv.sessionId)
                            putJsonArray("prompt") {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", text)
                                })
                                if (sendImages) {
                                    for (image in images) {
                                        add(buildJsonObject {
                                            put("type", "image")
                                            put("data", image.base64)
                                            put("mimeType", image.mimeType)
                                        })
                                    }
                                }
                            }
                        }).jsonObject
                    }
                    val watchdog = launch {
                        val idleMs = config.timeoutSeconds.toLong().coerceAtLeast(5) * 1000
                        val capMs = config.acpMaxTurnSeconds.toLong() * 1000
                        while (isActive) {
                            delay(WATCH_MS)
                            val now = System.currentTimeMillis()
                                        val busy = activity.openTools.values.any { now - it.second < STALE_TOOL_MS } || conv.window?.busy == true
                            val last = maxOf(activity.last.get(), conv.window?.lastActivity ?: 0L)
                            stopped = when {
                                capMs > 0 && now - started > capMs -> "the turn ran over ${config.acpMaxTurnSeconds}s"
                                !busy && now - last > idleMs -> "no sign of work for ${(now - last) / 1000}s"
                                else -> null
                            }
                            if (stopped != null) {
                                prompt.cancel()
                                break
                            }
                        }
                    }
                    try {
                        prompt.await()
                    } finally {
                        watchdog.cancel()
                    }
                }
            } catch (e: CancellationException) {
                if (stopped == null) throw e
                null
            } finally {
                connection.removeSessionListener(conv.sessionId)
                conv.window?.let(McpToolBridge::pause)
            }

            if (result == null) {
                cancelSession(conv.sessionId)
                drop(key)
                val why = "ACP turn stopped: $stopped"
                logger.warn("$tag: $why after ${elapsed(started)}, ${activity.calls} tool calls; set timeoutSeconds/acpMaxTurnSeconds to allow more")
                emitTurn(started, activity, "stopped", reused, sentCount, null, why)
                return LlmResponse.error(why).copy(externalToolCalls = conv.window?.executed ?: 0)
            }

            val reply = content.toString().ifBlank { null }
            conv.lastReply = reply
            val usage = parseUsage(result)
            val stop = result.str("stopReason")
            logger.info("$tag: turn ${stop ?: "done"} in ${elapsed(started)}: ${activity.calls} tool calls, " +
                (if (reused) "session kept (+$sentCount messages)" else "new session ($sentCount messages)") +
                (usage?.let { ", ${it.promptTokens} in / ${it.completionTokens} out tokens" } ?: ""))
            if (reasoning.isNotEmpty()) logger.debug("$tag: agent thinking:\n{}", reasoning.toString().take(4000))
            emitTurn(started, activity, stop ?: "end_turn", reused, sentCount, usage, null)
            return LlmResponse(
                content = reply,
                toolCalls = null,
                finishReason = mapStopReason(stop),
                usage = usage,
                reasoning = reasoning.toString().ifBlank { null },
                externalToolCalls = conv.window?.executed ?: 0,
            )
        } catch (e: CancellationException) {
            conversation?.let {
                cancelSession(it.sessionId)
                drop(key)
            }
            throw e
        } catch (e: AcpRequestException) {
            drop(key)
            logger.error("$tag: agent error ${e.code}: ${e.message}")
            return LlmResponse.error("ACP agent: ${e.message}${authHint(e)}")
        } catch (e: Exception) {
            drop(key)
            if (AcpConnections.shuttingDown) {
                logger.debug("$tag: request ended by the shutdown: {}", e.message)
                return LlmResponse.error("ACP agent stopped with the game")
            }
            logger.error("$tag: request failed: ${e.message}")
            return LlmResponse.error(e.message)
        }
    }

    private suspend fun session(key: Int, messages: List<ChatMessage>, toolNames: Set<String>?): Pair<Conversation, List<ChatMessage>?> {
        val prints = messages.map(::fingerprint)
        val kept = synchronized(conversations) { conversations[key] }
        if (kept != null && config.acpReuseSession && kept.generation == connection.generation &&
            kept.tools == toolNames && (kept.window == null || McpToolBridge.rearm(kept.window))) {
            val same = prints.zip(kept.sent).takeWhile { (a, b) -> a == b }.size
            if (same >= kept.sent.size - 1 && same > 0 && prints.size > same) {
                kept.sent = prints
                val delta = messages.drop(same).dropWhile { it.role == "assistant" && it.content?.trim() == kept.lastReply?.trim() }
                if (delta.isNotEmpty()) return kept to delta
            }
        }
        drop(key)
        val window = if (config.acpExposeTools) McpToolBridge.openWindow(toolNames).also {
            if (it == null && !warnedAboutBridgeDown) {
                warnedAboutBridgeDown = true
                logger.warn("$tag: acpExposeTools=true but the MCP bridge is not attached (api.enabled=false or agent not started); the agent gets no tools")
            }
        } else null
        val created = newSession(buildJsonObject {
            put("cwd", workspaceDir().toString())
            putJsonArray("mcpServers") {
                if (window != null) add(buildJsonObject {
                    put("type", "http")
                    put("name", "mindcraft")
                    put("url", window.url)
                    putJsonArray("headers") {
                        window.authHeader?.let { header ->
                            add(buildJsonObject {
                                put("name", "Authorization")
                                put("value", header)
                            })
                        }
                    }
                })
            }
        })
        val sid = created.str("sessionId") ?: error("agent returned no sessionId")
        applySessionSettings(sid, created)
        val conv = Conversation(sid, prints, toolNames, window, connection.generation, null)
        synchronized(conversations) {
            conversations[key] = conv
            while (conversations.size > MAX_CONVERSATIONS) conversations.remove(conversations.keys.first())?.window?.let(McpToolBridge::closeWindow)
        }
        if (!config.acpReuseSession) conv.sent = emptyList()
        return conv to null
    }

    private fun drop(key: Int) {
        synchronized(conversations) { conversations.remove(key) }?.window?.let(McpToolBridge::closeWindow)
    }

    private fun fingerprint(m: ChatMessage): Int =
        listOf(m.role, m.name, m.content, m.toolCalls?.joinToString { it.function.name + it.function.arguments }).hashCode()

    private class TurnActivity {
        val last = AtomicLong(System.currentTimeMillis())
        val openTools = ConcurrentHashMap<String, Pair<String, Long>>()
        @Volatile var calls = 0
        fun touch() = last.set(System.currentTimeMillis())
    }

    private fun cancelSession(sessionId: String) {
        runCatching { connection.notify("session/cancel", buildJsonObject { put("sessionId", sessionId) }) }
    }

    private fun collectUpdate(update: JsonObject, content: StringBuilder, reasoning: StringBuilder, activity: TurnActivity, onToken: ((String) -> Unit)?) {
        when (update.str("sessionUpdate")) {
            "agent_message_chunk" -> textOf(update)?.let { chunk ->
                content.append(chunk)
                onToken?.invoke(chunk)
            }
            "agent_thought_chunk" -> textOf(update)?.let { reasoning.append(it) }
            "tool_call" -> {
                val id = update.str("toolCallId") ?: "?"
                val title = update.str("title") ?: "unnamed tool"
                val status = update.str("status")
                // codex wraps tool calls in a "Guardian Review" step, don't count it twice
                if (isReview(title)) {
                    logger.debug("$tag:   {}", title)
                    return
                }
                reasoning.append("\n[agent tool] ").append(title).append("\n")
                if (status == null || status == "pending" || status == "in_progress") activity.openTools[id] = title to System.currentTimeMillis()
                activity.calls++
                val input = update["rawInput"]?.toString()?.takeIf { it != "null" && it != "{}" }
                logger.info("$tag: -> $title" + (input?.let { " " + it.take(300) } ?: ""))
                BrainEventBus.emit("acp_tool", mapOf("lane" to lane, "phase" to "start", "title" to title, "input" to (input?.take(300) ?: "")))
            }
            "tool_call_update" -> {
                val id = update.str("toolCallId") ?: return
                val status = update.str("status") ?: return
                if (status != "completed" && status != "failed") return
                val (title, since) = activity.openTools.remove(id) ?: ((update.str("title") ?: "tool") to System.currentTimeMillis())
                if (isReview(title)) return
                val out = toolText(update).replace(Regex("\\s+"), " ").trim().take(240)
                val took = ((System.currentTimeMillis() - since) / 100) / 10.0
                logger.info("$tag: <- $title $status (${took}s)" + (if (out.isNotEmpty()) ": $out" else ""))
                BrainEventBus.emit("acp_tool", mapOf("lane" to lane, "phase" to status, "title" to title, "result" to out, "seconds" to took.toString()))
            }
        }
    }

    private fun isReview(title: String) = title.equals("Guardian Review", ignoreCase = true)

    private fun toolText(update: JsonObject): String {
        val blocks = (update["content"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val text = blocks.mapNotNull { b -> (b.obj("content") ?: b).takeIf { it.str("type") == "text" }?.str("text") }.joinToString(" ")
        return text.ifEmpty { update["rawOutput"]?.toString()?.takeIf { it != "null" }.orEmpty() }
    }

    private fun emitTurn(started: Long, activity: TurnActivity, stop: String, reused: Boolean, sent: Int, usage: Usage?, error: String?) {
        BrainEventBus.emit("acp_turn", buildMap {
            put("lane", lane)
            put("agent", providerName)
            put("model", config.model)
            put("seconds", ((System.currentTimeMillis() - started) / 1000.0).fixed(1))
            put("tools", activity.calls.toString())
            put("stop", stop)
            put("session", if (reused) "kept" else "new")
            put("messages", sent.toString())
            usage?.let { put("tokens", "${it.promptTokens}/${it.completionTokens}") }
            error?.let { put("error", it) }
        })
    }

    private fun elapsed(started: Long) = ((System.currentTimeMillis() - started) / 1000.0).fixed(1) + "s"

    private fun textOf(update: JsonObject): String? =
        update.obj("content")?.takeIf { it.str("type") == "text" }?.str("text")

    // non-standard usage some agents add (claude-agent-acp)
    private fun parseUsage(result: JsonObject): Usage? =
        result.obj("usage")?.let { Usage(it.int("inputTokens") ?: 0, it.int("outputTokens") ?: 0) }

    private fun mapStopReason(stopReason: String?): String = when (stopReason) {
        "max_tokens" -> "length"
        "refusal", "cancelled" -> stopReason
        else -> "stop"
    }

    private fun authHint(e: AcpRequestException): String {
        if (authMethodIds().isEmpty() || !isAuthRequired(e)) return ""
        return "; the agent needs a sign-in: set acpAuthMethod to one of ${authMethodIds().joinToString()}, " +
            "or sign in once with its own CLI (like `claude auth login`, `codex login`), or set apiKey"
    }

    private fun authMethodIds(): List<String> =
        (connection.agentInfo?.get("authMethods") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("id") }

    // acp auth_required is -32000, some agents only say it in the message
    private fun isAuthRequired(e: AcpRequestException) = e.code == -32000 || "auth" in (e.message ?: "").lowercase()

    private suspend fun newSession(params: JsonObject): JsonObject = try {
        connection.request("session/new", params).jsonObject
    } catch (e: AcpRequestException) {
        if (connection.authenticated || !isAuthRequired(e)) throw e
        val ids = authMethodIds()
        val method = config.acpAuthMethod.trim().ifEmpty { null }
            ?: ids.firstOrNull { agentKey != null && Regex("api[-_]?key").containsMatchIn(it.lowercase()) }
            ?: throw e
        if (method !in ids) throw AcpRequestException(e.code, "acpAuthMethod '$method' is not one the agent offers (${ids.joinToString()})", e.data)
        logger.info("$tag: signing in with '$method'")
        connection.request("authenticate", buildJsonObject { put("methodId", method) })
        connection.authenticated = true
        connection.request("session/new", params).jsonObject
    }

    private val warned = ConcurrentHashMap.newKeySet<String>()

    private fun warnOnce(key: String, message: String) {
        if (warned.add(key)) logger.warn("$tag: $message")
    }

    private suspend fun applySessionSettings(sid: String, session: JsonObject) {
        val model = config.model.trim()
        val effort = config.reasoningEffort?.trim().orEmpty()
        if (model.isEmpty() && effort.isEmpty()) return
        var options = (session["configOptions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun option(category: String) = options.firstOrNull { it.str("category") == category }
        fun choices(o: JsonObject) = (o["options"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val legacy = session.obj("models")
        val legacyIds = (legacy?.get("availableModels") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("modelId") }
        fun wantedIds(v: String) = listOf(v, v.substringAfterLast('/')).distinct()

        suspend fun choose(o: JsonObject, wanted: String, what: String): String? {
            val all = choices(o)
            val pick = wantedIds(wanted).firstNotNullOfOrNull { w ->
                all.firstOrNull { it.str("value").equals(w, true) } ?: all.firstOrNull { it.str("name").equals(w, true) }
            }
            if (pick == null) {
                warnOnce("$what:$wanted", "$what '$wanted' is not offered (${all.mapNotNull { it.str("value") }.joinToString()}); using ${o.str("currentValue")}")
                return null
            }
            val value = pick.str("value")!!
            if (value != o.str("currentValue")) {
                val answer = runCatching {
                    connection.request("session/set_config_option", buildJsonObject {
                        put("sessionId", sid)
                        put("configId", o.str("id"))
                        put("value", value)
                    })
                }.onFailure {
                    warnOnce("$what-set", "could not set $what '$value': ${it.message}")
                    return null
                }.getOrNull()
                ((answer as? JsonObject)?.get("configOptions") as? JsonArray)?.let { updated -> options = updated.mapNotNull { it as? JsonObject } }
            }
            return value
        }

        suspend fun setLegacy(id: String): Boolean = runCatching {
            connection.request("session/set_model", buildJsonObject {
                put("sessionId", sid)
                put("modelId", id)
            })
        }.onFailure { warnOnce("set_model:$id", "could not set model '$id': ${it.message}") }.isSuccess

        val modelOption = option("model")
        var chosenModel: String? = null
        if (model.isNotEmpty()) {
            chosenModel = when {
                modelOption != null -> choose(modelOption, model, "model")
                legacyIds.isNotEmpty() -> {
                    val bases = wantedIds(model)
                    val id = bases.firstNotNullOfOrNull { b -> legacyIds.firstOrNull { it.equals("$b[$effort]", true) } }
                        ?: bases.firstNotNullOfOrNull { b -> legacyIds.firstOrNull { it.equals(b, true) || it.substringBefore('[').equals(b, true) } }
                    if (id == null) warnOnce("model:$model", "model '$model' is not offered (${legacyIds.map { it.substringBefore('[') }.distinct().joinToString()})")
                    id?.takeIf { setLegacy(it) }?.also { if ('[' in it && it.endsWith("[$effort]", true)) return }?.substringBefore('[')
                }
                else -> {
                    warnOnce("model-none", "the agent offers no model choice; '$model' is ignored")
                    null
                }
            }
        }
        if (effort.isEmpty()) return
        val effortOption = option("thought_level")
        if (effortOption != null) {
            choose(effortOption, effort, "reasoning effort")
            return
        }
        // old codex model ids encode effort as base[effort]
        val base = (chosenModel ?: option("model")?.str("currentValue") ?: legacy?.str("currentModelId"))?.substringBefore('[') ?: return
        legacyIds.firstOrNull { it.equals("$base[$effort]", true) }?.let { setLegacy(it) }
            ?: warnOnce("effort:$base:$effort", "$base offers no reasoning effort choice; '$effort' is ignored")
    }

    private fun renderTranscript(
        messages: List<ChatMessage>,
        mcpTools: Boolean = false,
        droppedImages: Boolean = false,
    ): String = buildString {
        append("You are driven programmatically over the Agent Client Protocol as a chat model. ")
        append("Below is the conversation so far. Follow the [system] instructions exactly and ")
        append("reply with only the assistant's next message, no preamble, no commentary about ")
        append("this transcript. Later turns of this session bring only the messages that are new.\n")
        if (mcpTools) append(MCP_RULES)
        appendMessages(messages)
        if (droppedImages) append("\n[a first-person image was attached but this agent does not support images]\n")
        append("\n[assistant]\n")
    }

    private fun renderDelta(messages: List<ChatMessage>, mcpTools: Boolean, droppedImages: Boolean): String = buildString {
        append("New messages since your last reply (a newer status replaces the earlier one). Reply with only the ")
        append("assistant's next message, following the [system] instructions from the start of this session.\n")
        if (mcpTools) append(MCP_RULES)
        appendMessages(messages)
        if (droppedImages) append("\n[a first-person image was attached but this agent does not support images]\n")
        append("\n[assistant]\n")
    }

    private fun StringBuilder.appendMessages(messages: List<ChatMessage>) {
        for (message in messages) {
            val label = when (message.role) {
                "tool" -> "tool result${message.name?.let { ":$it" } ?: ""}"
                else -> message.role
            }
            append("\n[").append(label).append("]\n")
            message.content?.let { append(it).append("\n") }
            message.toolCalls?.forEach { call ->
                append("(called tool ").append(call.function.name).append(" with ").append(call.function.arguments).append(")\n")
            }
        }
    }

    private fun workspaceDir(): Path {
        val configured = config.acpCwd.trim()
        val dir = when {
            cwdOverride != null -> cwdOverride
            configured.isNotEmpty() -> Paths.get(configured)
            else -> defaultWorkspace()
        }.toAbsolutePath()
        runCatching { Files.createDirectories(dir) }.onFailure { logger.warn("creating ACP work dir failed: {}", it.toString()) }
        return dir
    }

    private fun defaultWorkspace(): Path = runCatching { Platform.INSTANCE.gameDir.resolve("mindcraft/acp-workspace") }
        .getOrElse { Paths.get(System.getProperty("user.dir"), "mindcraft-acp-workspace") }

    companion object {
        private const val WATCH_MS = 500L
        private const val MAX_CONVERSATIONS = 4
        private const val STALE_TOOL_MS = 600_000L
        private const val MCP_RULES = "The tools of the 'mindcraft' MCP server act directly in the Minecraft world. " +
            "Carry out the task by CALLING those tools now, within this turn; do not describe or promise actions in " +
            "text, and do not use any other tools. When you stop calling tools, reply with a short factual report of " +
            "what happened.\n"

        // provider the key looks like it's from, if different from provider
        fun foreignKey(provider: String, key: String): String? {
            val owner = when {
                key.startsWith("sk-or-") -> "OpenRouter"
                key.startsWith("sk-ant-") -> "Anthropic"
                key.startsWith("AIza") -> "Google"
                key.startsWith("sk-") -> "OpenAI"
                else -> return null
            }
            val own = when (LlmProviders.find(provider)?.id) {
                "claude-code" -> "Anthropic"
                "codex" -> "OpenAI"
                "antigravity" -> "Google"
                else -> return null
            }
            return owner.takeIf { it != own }
        }
    }
}
