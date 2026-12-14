package org.mindcraftce.mindcraftUnleashed.client.llm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders

@Serializable
data class TranscriptEntry(
    val role: String,
    val content: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val finishReason: String? = null,
    val reasoning: String? = null,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
)

object LlmTranscripts {
    private val logger = LoggerFactory.getLogger("MindcraftTranscript")
    private val lineJson = Json {
        encodeDefaults = false
        explicitNulls = false
    }
    private val replays = ConcurrentHashMap<Path, Replay>()
    private val recorders = ConcurrentHashMap<Path, Recorder>()

    fun forRole(base: LlmClient, settings: LlmConfig, role: String): LlmClient = when {
        LlmProviders.kindOf(settings.provider) == LlmProviders.Kind.REPLAY -> ReplayLlmClient(replay(settings.replay), role)
        settings.record.isNotBlank() -> RecordingLlmClient(base, recorder(settings.record), role)
        else -> base
    }

    fun replay(path: String): Replay = replays.computeIfAbsent(resolve(path)) { Replay(it) }

    fun recorder(path: String): Recorder = recorders.computeIfAbsent(resolve(path)) { Recorder(it) }

    fun rewind() = replays.values.forEach { it.rewind() }

    private fun resolve(path: String): Path = Path.of(path.trim()).toAbsolutePath().normalize()

    fun encode(entry: TranscriptEntry): String = lineJson.encodeToString(TranscriptEntry.serializer(), entry)

    fun decode(line: String): TranscriptEntry? =
        runCatching { LenientJson.decodeFromString(TranscriptEntry.serializer(), line) }.getOrNull()

    class Recorder internal constructor(val file: Path) {
            @Synchronized fun append(entry: TranscriptEntry) {
            try {
                file.parent?.let(Files::createDirectories)
                Files.writeString(file, encode(entry) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            } catch (e: Exception) {
                logger.warn("Could not record an LLM reply to {}: {}", file, e.toString())
            }
        }
    }

    class Replay internal constructor(val file: Path) {
        private var byRole: Map<String, ArrayDeque<TranscriptEntry>> = emptyMap()
        private val exhausted = mutableSetOf<String>()

        init {
            rewind()
        }

        @Synchronized fun rewind() {
            exhausted.clear()
            val lines = runCatching { Files.readAllLines(file) }.getOrElse {
                logger.warn("Replay transcript {} unreadable: {}", file, it.toString())
                emptyList()
            }
            byRole = lines
                .filter { it.isNotBlank() }
                .mapNotNull(::decode)
                .groupBy { it.role }
                .mapValues { ArrayDeque(it.value) }
        }

        @Synchronized fun next(role: String): TranscriptEntry? {
            byRole[role]?.removeFirstOrNull()?.let { return it }
            if (exhausted.add(role)) {
                logger.warn("Replay transcript {} has no more '{}' replies", file, role)
                BrainEventBus.emit("replay_exhausted", mapOf("role" to role))
            }
            return null
        }
    }
}

class RecordingLlmClient(
    private val delegate: LlmClient,
    private val recorder: LlmTranscripts.Recorder,
    private val role: String,
) : LlmClient {
    override val providerName get() = delegate.providerName

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse {
        val response = delegate.chatCompletion(messages, tools, temperature, maxTokens, onToken)
        recorder.append(TranscriptEntry(
            role, response.content, response.toolCalls, response.finishReason, response.reasoning,
            response.usage?.promptTokens ?: 0, response.usage?.completionTokens ?: 0,
        ))
        return response
    }
}

class ReplayLlmClient(private val replay: LlmTranscripts.Replay, private val role: String) : LlmClient {
    override val providerName = "replay"

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse {
        val entry = replay.next(role) ?: return LlmResponse(null, null, "stop", Usage(costUsd = 0.0))
        entry.content?.let { onToken?.invoke(it) }
        return LlmResponse(
            entry.content, entry.toolCalls, entry.finishReason,
            Usage(promptTokens = entry.promptTokens, completionTokens = entry.completionTokens, costUsd = 0.0),
            reasoning = entry.reasoning,
        )
    }
}
