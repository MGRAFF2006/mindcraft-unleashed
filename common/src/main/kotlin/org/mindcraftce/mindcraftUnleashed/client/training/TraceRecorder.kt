package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.config.TrainingConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionRequest
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionResult
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameParts
import org.mindcraftce.mindcraftUnleashed.core.vision.sha256Hex
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class TraceRecorder(
    private val root: Path,
    private val settings: () -> TrainingConfig,
    private val partsOf: (ByteArray) -> FrameParts? = { null },
) {
    private val logger = LoggerFactory.getLogger("MindcraftTrace")
    private val lock = Any()
    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val bytes = AtomicLong()
    private val calls = AtomicInteger()
    private val decisions = AtomicInteger()
    private val callIds = AtomicLong()
    private val seenPlayers = linkedSetOf<String>()
    private val callback: (BrainEvent) -> Unit = { onEvent(it) }
    private val fileStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())

    @Volatile var dir: Path? = null
        private set

    @Volatile private var manifest: TraceManifest? = null

    val active: Boolean get() = settings().capture && dir != null && !stopped.get() && manifest?.shareable == true

    // sets up the session dir once, ignoring reconnects
    fun start(initial: TraceManifest.() -> TraceManifest = { this }) {
        if (!started.compareAndSet(false, true)) return
        try {
            val id = "${fileStamp.format(Instant.now())}-${"%04x".format((Math.random() * 0x10000).toInt())}"
            val d = root.resolve(id)
            Files.createDirectories(d.resolve("blobs"))
            manifest = TraceManifest(sessionId = id, startedAt = Instant.now().toString()).initial()
            dir = d
            writeManifest()
            BrainEventBus.subscribe(callback)
            logger.info("Training trace: {}", d)
        } catch (e: Exception) {
            logger.error("Failed to start the training trace", e)
        }
    }

    fun block(reason: String) {
        val m = manifest ?: return
        if (!m.shareable) return
        updateManifest { copy(shareable = false, notShareableReason = reason) }
        logger.info("Training trace stopped: {}", reason)
    }

    fun setEndpoints(endpoints: List<TraceEndpoint>) {
        if (manifest?.endpoints == endpoints) return
        updateManifest { copy(endpoints = (this.endpoints + endpoints).distinct()) }
    }

    fun notePlayers(names: Collection<String>) {
        val seen = synchronized(seenPlayers) {
            var added = false
            for (name in names) {
                if (name.isNotBlank() && seenPlayers.add(name)) {
                    added = true
                }
            }
            if (!added) return
            seenPlayers.toList()
        }
        updateManifest { copy(players = seen) }
    }

    fun close(totals: JsonObject? = null) {
        if (dir == null) return
        BrainEventBus.unsubscribe(callback)
        updateManifest { copy(endedAt = Instant.now().toString(), totals = totals) }
    }

    fun wrap(client: LlmClient, role: String, config: () -> LlmConfig): LlmClient = TracingLlmClient(client, role, config, this)

    internal fun record(
        role: String, cfg: LlmConfig, messages: List<ChatMessage>, tools: List<ToolSchema>?,
        temperature: Double?, maxTokens: Int?, response: LlmResponse, ts: Long, latencyMs: Long,
        eventsBefore: Long, eventsAfter: Long,
    ) {
        if (!active) return
        try {
            val system = messages.filter { it.role == "system" }.mapNotNull { it.content }
                .ifEmpty { null }?.joinToString("\n\n")?.let { blob(it.toByteArray(), "txt") }
            val toolsId = tools?.takeIf { it.isNotEmpty() }
                ?.let { blob(TraceJson.encodeToString(ListSerializer(ToolSchema.serializer()), it).toByteArray(), "json") }
            val call = TraceCall(
                callId = "c${callIds.incrementAndGet()}", role = role, ts = ts, latencyMs = latencyMs,
                provider = cfg.provider, model = cfg.model, temperature = temperature, maxTokens = maxTokens,
                system = system, tools = toolsId,
                messages = messages.filter { it.role != "system" }.map(::traceMessage),
                reply = TraceReply(response.content, response.toolCalls, response.reasoning, response.finishReason),
                usage = response.usage?.let {
                    TraceUsage(it.promptTokens, it.completionTokens, it.cachedTokens, it.reasoningTokens, it.costUsd)
                },
                eventsBefore = eventsBefore, eventsAfter = eventsAfter,
            )
            append("calls.jsonl", TraceJson.encodeToString(TraceCall.serializer(), call))
            calls.incrementAndGet()
            writeManifest()
        } catch (e: Exception) {
            logger.warn("Could not record an LLM call to the training trace: {}", e.toString())
        }
    }

    fun recordDecision(provider: String, model: String, purpose: String, request: DecisionRequest, result: DecisionResult, latencyMs: Long) {
        if (!active) return
        try {
            val d = TraceDecision(
                callId = "d${callIds.incrementAndGet()}", purpose = purpose, ts = System.currentTimeMillis() - latencyMs,
                latencyMs = latencyMs, provider = provider, model = model, state = request.state,
                questions = DecisionJson.questions(request.questions), answers = DecisionJson.answers(result.answers),
                image = request.image?.takeIf { settings().includeImages }?.let { image(it.base64) },
                costUsd = result.costUsd, eventsAfter = BrainEventBus.lastEventId,
            )
            append("decisions.jsonl", TraceJson.encodeToString(TraceDecision.serializer(), d))
            decisions.incrementAndGet()
            writeManifest()
        } catch (e: Exception) {
            logger.warn("Could not record a decision to the training trace: {}", e.toString())
        }
    }

    private fun traceMessage(m: ChatMessage) = TraceMessage(
        m.role, m.content, m.toolCalls, m.toolCallId, m.name,
        m.images?.takeIf { settings().includeImages }?.mapNotNull { image(it.base64) }?.ifEmpty { null },
    )

    private fun image(base64: String): String? {
        val jpeg = runCatching { Base64.getDecoder().decode(base64) }.getOrNull() ?: return null
        val id = blob(jpeg, "jpg") ?: return null
        val sidecar = dir?.resolve("blobs/$id.frame.json") ?: return id
        if (!Files.exists(sidecar)) {
            val frame = partsOf(jpeg)?.let { p ->
                TraceFrame(p.source, p.base?.let { blob(it, "jpg") }, p.labels.map { TraceLabel(it.text, it.x, it.y, it.color) })
            } ?: TraceFrame("unknown")
            write(sidecar, TraceJson.encodeToString(TraceFrame.serializer(), frame).toByteArray())
        }
        return id
    }

    private fun blob(data: ByteArray, ext: String): String? {
        val id = sha256Hex(data)
        val file = dir?.resolve("blobs/$id.$ext") ?: return null
        if (!Files.exists(file)) write(file, data)
        return id
    }

    private fun onEvent(ev: BrainEvent) {
        if (ev.type in SKIPPED_EVENTS || !active) return
        // catch players who chatted and left before the next tab-list poll so their name still gets swapped
        (ev.data["sender"] ?: ev.data["speaker"])?.takeIf { ev.type in SPEAKER_EVENTS && PLAYER_NAME.matches(it) && it.lowercase() !in NOT_PLAYERS }
            ?.let { notePlayers(listOf(it)) }
        append("events.jsonl", TraceJson.encodeToString(BrainEvent.serializer(), ev))
    }

    private fun append(name: String, line: String) {
        val file = dir?.resolve(name) ?: return
        write(file, (line + "\n").toByteArray(), append = true)
    }

    private fun write(file: Path, data: ByteArray, append: Boolean = false) {
        if (stopped.get()) return
        if (bytes.addAndGet(data.size.toLong()) > settings().maxSessionMb * 1024L * 1024L) {
            if (stopped.compareAndSet(false, true)) {
                logger.warn("Training trace reached {} MB; recording stops for this session", settings().maxSessionMb)
                updateManifest { copy(truncated = true) }
            }
            return
        }
        synchronized(lock) {
            try {
                if (append) Files.write(file, data, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                else Files.write(file, data)
            } catch (e: Exception) {
                logger.warn("Training trace write to {} failed: {}", file.fileName, e.toString())
            }
        }
    }

    private fun updateManifest(change: TraceManifest.() -> TraceManifest) {
        synchronized(lock) { manifest = manifest?.change() }
        writeManifest()
    }

    private fun writeManifest() {
        val d = dir ?: return
        val m = synchronized(lock) { manifest?.copy(calls = calls.get(), decisions = decisions.get(), bytes = bytes.get()) } ?: return
        synchronized(lock) {
            runCatching { Files.writeString(d.resolve(MANIFEST), TraceJson.encodeToString(TraceManifest.serializer(), m)) }
                .onFailure { logger.warn("Training trace manifest write failed: {}", it.toString()) }
        }
    }

    companion object {
        const val MANIFEST = "manifest.json"

        // skip high frequency streaming and heartbeat events, calls already have the full text
        private val SKIPPED_EVENTS = setOf("llm_token", "brain_token", "status_update", "vision_frame", "llm_request")
        private val SPEAKER_EVENTS = setOf("message_received", "voice_transcript", "chat_ignored")
        private val PLAYER_NAME = Regex("[A-Za-z0-9_]{3,16}")
        private val NOT_PLAYERS = setOf("api", "user", "system", "server", "dashboard", "console", "rcon")
    }
}

class TracingLlmClient(
    private val delegate: LlmClient,
    private val role: String,
    private val config: () -> LlmConfig,
    private val recorder: TraceRecorder,
) : LlmClient {
    override val providerName get() = delegate.providerName

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse {
        if (!recorder.active) return delegate.chatCompletion(messages, tools, temperature, maxTokens, onToken)
        val before = BrainEventBus.lastEventId
        val ts = System.currentTimeMillis()
        val response = delegate.chatCompletion(messages, tools, temperature, maxTokens, onToken)
        recorder.record(role, config(), messages, tools, temperature, maxTokens, response, ts,
            System.currentTimeMillis() - ts, before, BrainEventBus.lastEventId)
        return response
    }
}
