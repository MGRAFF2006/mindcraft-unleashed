package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.llm.model.*
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import java.io.BufferedReader

class ClaudeClient(config: LlmConfig) : HttpLlmClient(config) {
    override val providerName = "claude"

    private val baseUrl: String = LlmProviders.resolveBaseUrl(config).ifBlank { "https://api.anthropic.com" }

    init {
        logEndpoint("$baseUrl/v1/messages", "model" to config.model)
    }

    override val retryableStatuses: Set<Int> = RetryPolicy.DEFAULT_RETRYABLE + 529 // overloaded

    override fun requestUrl() = "$baseUrl/v1/messages"

    override fun headers(): Map<String, String> = mapOf(
        "x-api-key" to config.apiKey,
        "anthropic-version" to "2023-06-01"
    )

    override fun buildRequestBody(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        stream: Boolean
    ): JsonObject = buildJsonObject {
        put("model", config.model)
        put("max_tokens", maxTokens ?: config.maxTokens)
        put("temperature", temperature ?: config.temperature)
        if (stream) put("stream", true)
        // anthropic cache prefix order: tools -> system -> messages
        val system = messages.filter { it.role == "system" }.mapNotNull { it.content?.ifEmpty { null } }
        if (system.isNotEmpty()) putJsonArray("system") {
            system.forEachIndexed { i, text -> addJsonObject {
                put("type", "text")
                put("text", text)
                if (i == 0 || i == system.lastIndex) put("cache_control", EPHEMERAL)
            } }
        }
        val turns = messages.filter { it.role != "system" }
        val breakpoint = PromptCache.lastStableIndex(turns) {
            it.role == "tool" || !it.toolCalls.isNullOrEmpty() || !it.images.isNullOrEmpty() || !it.content.isNullOrEmpty()
        }
        val grouped = groupAdjacentTurns(turns)
        putJsonArray("messages") {
            // anthropic requires the first message to be user
            if (grouped.isNotEmpty() && grouped.first().first != "user") {
                addJsonObject {
                    put("role", "user")
                    put("content", "[turn start]")
                }
            }
            for (group in grouped) {
                add(encodeTurnGroup(group, breakpoint))
            }
        }
        if (!tools.isNullOrEmpty()) {
            putJsonArray("tools") {
                tools.forEachIndexed { i, tool -> addJsonObject {
                    put("name", tool.function.name)
                    put("description", tool.function.description)
                    put("input_schema", tool.function.parameters)
                    if (i == tools.lastIndex) put("cache_control", EPHEMERAL)
                } }
            }
        }
    }

    private fun apiRole(msg: ChatMessage): String = if (msg.role == "tool") "user" else msg.role

    // merge adjacent same-role turns (tool_result maps to user)
    private fun groupAdjacentTurns(turns: List<ChatMessage>): List<Pair<String, List<IndexedValue<ChatMessage>>>> {
        val groups = mutableListOf<Pair<String, MutableList<IndexedValue<ChatMessage>>>>()
        for ((i, msg) in turns.withIndex()) {
            val role = apiRole(msg)
            val last = groups.lastOrNull()
            if (last != null && last.first == role) last.second += IndexedValue(i, msg)
            else groups += role to mutableListOf(IndexedValue(i, msg))
        }
        return groups
    }

    private fun encodeTurnGroup(group: Pair<String, List<IndexedValue<ChatMessage>>>, breakpoint: Int): JsonObject {
        val (role, items) = group
        if (items.size == 1) {
            val (idx, msg) = items.single()
            return encodeMessage(msg, cached = idx == breakpoint)
        }
        val blocks = items.flatMap { (idx, msg) -> contentBlocks(msg, cached = idx == breakpoint) }
        return buildJsonObject {
            put("role", role)
            // anthropic rejects empty content arrays
            if (blocks.isEmpty()) put("content", "") else put("content", JsonArray(blocks))
        }
    }

    private fun contentBlocks(msg: ChatMessage, cached: Boolean): List<JsonObject> {
        fun JsonObjectBuilder.mark() { if (cached) put("cache_control", EPHEMERAL) }
        return when {
            msg.role == "tool" && !msg.toolCallId.isNullOrBlank() -> listOf(buildJsonObject {
                put("type", "tool_result")
                put("tool_use_id", msg.toolCallId)
                put("content", msg.content ?: "")
                mark()
            })
            msg.role == "tool" -> listOf(buildJsonObject {
                put("type", "text")
                put("text", "[${msg.name ?: "tool"} result]: ${msg.content ?: ""}")
                mark()
            })
            !msg.toolCalls.isNullOrEmpty() -> buildList {
                msg.content?.takeIf { it.isNotEmpty() }?.let { text ->
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", text)
                    })
                }
                msg.toolCalls.forEachIndexed { i, call ->
                    val input = runCatching { LenientJson.parseToJsonElement(call.function.arguments) }
                        .getOrElse { JsonObject(emptyMap()) }
                        .let { if (it is JsonObject) it else JsonObject(emptyMap()) }
                    add(buildJsonObject {
                        put("type", "tool_use")
                        put("id", call.id)
                        put("name", call.function.name)
                        put("input", input)
                        if (i == msg.toolCalls.lastIndex) mark()
                    })
                }
            }
            !msg.images.isNullOrEmpty() -> buildList {
                val text = msg.content?.takeIf { it.isNotEmpty() }
                msg.images.forEachIndexed { i, image ->
                    add(buildJsonObject {
                        put("type", "image")
                        putJsonObject("source") {
                            put("type", "base64")
                            put("media_type", image.mimeType)
                            put("data", image.base64)
                        }
                        if (text == null && i == msg.images.lastIndex) mark()
                    })
                }
                text?.let {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", it)
                        mark()
                    })
                }
            }
            !msg.content.isNullOrEmpty() -> listOf(buildJsonObject {
                put("type", "text")
                put("text", msg.content)
                mark()
            })
            else -> emptyList()
        }
    }

    private fun encodeMessage(msg: ChatMessage, cached: Boolean) = buildJsonObject {
        put("role", apiRole(msg))
        val plainUncachedText = msg.role != "tool" && msg.toolCalls.isNullOrEmpty() && msg.images.isNullOrEmpty() &&
            (!cached || msg.content.isNullOrEmpty())
        if (plainUncachedText) {
            // anthropic rejects empty text blocks, keep plain uncached messages as strings
            put("content", msg.content ?: "")
        } else {
            val blocks = contentBlocks(msg, cached)
            if (blocks.isEmpty()) put("content", "") else put("content", JsonArray(blocks))
        }
    }

    override fun parseStreamResponse(reader: BufferedReader, onToken: ((String) -> Unit)?): LlmResponse {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = mutableListOf<ToolCallBuilder>()
        var stopReason: String? = null
        var usage = JsonObject(emptyMap())

        reader.useLines { lines ->
            var event: String? = null
            for (line in lines) {
                if (line.startsWith("event: ")) {
                    event = line.substring(7).trim()
                    continue
                }
                if (!line.startsWith("data: ")) continue
                val data = line.substring(6).trim()
                if (data.isBlank()) continue
                val json = try {
                    LenientJson.parseToJsonElement(data).jsonObject
                } catch (e: SerializationException) {
                    logger.debug("Claude stream chunk parse error: {}", e.message)
                    continue
                } catch (e: IllegalArgumentException) {
                    logger.debug("Claude stream chunk parse error: {}", e.message)
                    continue
                }
                when (json.str("type") ?: event) {
                    "message_start" -> json.obj("message")?.obj("usage")?.let { usage = usage.mergedWith(it) }
                    "content_block_start" -> json.obj("content_block")?.takeIf { it.str("type") == "tool_use" }?.let {
                        toolCalls += ToolCallBuilder(it.str("id") ?: "", it.str("name") ?: "")
                    }
                    "content_block_delta" -> {
                        val delta = json.obj("delta") ?: continue
                        when (delta.str("type")) {
                            "text_delta" -> delta.str("text")?.let {
                                text.append(it)
                                onToken?.invoke(it)
                            }
                            "thinking_delta" -> delta.str("thinking")?.let {
                                reasoning.append(it)
                                onToken?.invoke(it)
                            }
                            "input_json_delta" -> delta.str("partial_json")?.let { toolCalls.lastOrNull()?.arguments?.append(it) }
                        }
                    }
                    "message_delta" -> {
                        json.obj("delta")?.str("stop_reason")?.let { stopReason = it }
                        // cumulative counts, override message_start
                        json.obj("usage")?.let { usage = usage.mergedWith(it) }
                    }
                }
            }
        }

        return LlmResponse(
            content = text.toString().ifBlank { null },
            toolCalls = toolCalls.map { ToolCall(it.id, function = FunctionCall(it.name, it.arguments.toString().ifBlank { "{}" })) }
                .ifEmpty { null },
            finishReason = mapStopReason(stopReason),
            usage = parseUsage(usage),
            reasoning = reasoning.toString().ifBlank { null }
        )
    }

    override fun parseResponse(responseText: String): LlmResponse {
        val json = LenientJson.parseToJsonElement(responseText).jsonObject
        val blocks = json.arr("content")?.map { it.jsonObject } ?: return LlmResponse.EMPTY
        val toolCalls = blocks.filter { it.str("type") == "tool_use" }.map {
            ToolCall(it.str("id")!!, function = FunctionCall(it.str("name")!!, it.getValue("input").toString()))
        }
        fun joined(type: String) = blocks.filter { it.str("type") == type }.mapNotNull { it.str(type) }
            .joinToString("").ifBlank { null }
        return LlmResponse(
            content = joined("text"),
            toolCalls = toolCalls.ifEmpty { null },
            finishReason = mapStopReason(json.str("stop_reason")),
            usage = json.obj("usage")?.let(::parseUsage),
            reasoning = joined("thinking")
        )
    }

    // anthropic excludes cache reads/writes from input_tokens
    private fun parseUsage(u: JsonObject): Usage {
        val cacheRead = u.int("cache_read_input_tokens") ?: 0
        val cacheWrite = u.int("cache_creation_input_tokens") ?: 0
        return Usage(
            promptTokens = (u.int("input_tokens") ?: 0) + cacheRead + cacheWrite,
            completionTokens = u.int("output_tokens") ?: 0,
            cachedTokens = cacheRead,
            cacheWriteTokens = cacheWrite
        )
    }

    private fun JsonObject.mergedWith(other: JsonObject) = JsonObject(this + other.filterValues { it !is JsonNull })

    private fun mapStopReason(reason: String?) = when (reason) {
        "end_turn" -> "stop"
        "tool_use" -> "tool_calls"
        "max_tokens" -> "length"
        else -> reason
    }

    private class ToolCallBuilder(val id: String, val name: String) {
        val arguments = StringBuilder()
    }

    private companion object {
        val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
    }
}
