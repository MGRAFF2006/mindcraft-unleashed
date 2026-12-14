package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall

val TraceJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
}

const val TRACE_SCHEMA = 1

@Serializable
data class TraceMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val toolCallId: String? = null,
    val name: String? = null,
    val images: List<String>? = null,
)

@Serializable
data class TraceReply(
    val content: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val reasoning: String? = null,
    val finishReason: String? = null,
)

@Serializable
data class TraceUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val costUsd: Double? = null,
)

// system and tools are blob hashes, events in (eventsBefore, eventsAfter] happened during the call
@Serializable
data class TraceCall(
    val callId: String,
    val role: String,
    val ts: Long,
    val latencyMs: Long,
    val provider: String,
    val model: String,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    val system: String? = null,
    val tools: String? = null,
    val messages: List<TraceMessage>,
    val reply: TraceReply,
    val usage: TraceUsage? = null,
    val eventsBefore: Long,
    val eventsAfter: Long,
)

@Serializable
data class TraceEndpoint(val role: String, val provider: String, val model: String, val host: String)

@Serializable
data class TraceManifest(
    val schema: Int = TRACE_SCHEMA,
    val sessionId: String,
    val startedAt: String,
    val endedAt: String? = null,
    val modVersion: String = "",
    val minecraftVersion: String = "",
    val loader: String = "",
    val botName: String = "",
    val endpoints: List<TraceEndpoint> = emptyList(),
    val editedPrompts: List<String> = emptyList(),
    val packs: List<String> = emptyList(),
    // player names seen this session (tab list and chat), for swapping names when shared
    val players: List<String> = emptyList(),
    val calls: Int = 0,
    val decisions: Int = 0,
    val bytes: Long = 0,
    // false once an acp or replay role was used, or the trace hit its size cap
    val shareable: Boolean = true,
    val notShareableReason: String? = null,
    val truncated: Boolean = false,
    val totals: JsonObject? = null,
)

@Serializable
data class TraceFrame(
    val source: String,
    // blob id of the base frame without labels (raycast only)
    val base: String? = null,
    val labels: List<TraceLabel> = emptyList(),
)

@Serializable
data class TraceLabel(val text: String, val x: Int, val y: Int, val color: Int)
