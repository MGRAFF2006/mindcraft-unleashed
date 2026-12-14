package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.bool
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.llm.model.*
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str

class GeminiClient(config: LlmConfig) : HttpLlmClient(config) {
    override val providerName = "gemini"

    private val baseUrl: String =
        LlmProviders.resolveBaseUrl(config).ifBlank { "https://generativelanguage.googleapis.com/v1beta" }

    init {
        logEndpoint("$baseUrl/models/${config.model}:generateContent")
    }

    override val supportsStreaming = false

    override fun requestUrl() = "$baseUrl/models/${config.model}:generateContent"

    override fun headers(): Map<String, String> = mapOf("x-goog-api-key" to config.apiKey)

    override fun buildRequestBody(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        stream: Boolean
    ): JsonObject = buildJsonObject {
        messages.systemText()?.let { system ->
            putJsonObject("system_instruction") { putJsonArray("parts") { addJsonObject { put("text", system) } } }
        }
        // merge adjacent same-role turns so multiple functionResponse parts share one user turn
        val grouped = mutableListOf<Pair<String, MutableList<ChatMessage>>>()
        for (msg in messages) {
            if (msg.role == "system") continue
            val role = if (msg.role == "assistant") "model" else "user"
            val last = grouped.lastOrNull()
            if (last != null && last.first == role) last.second += msg
            else grouped += role to mutableListOf(msg)
        }
        putJsonArray("contents") {
            if (grouped.isNotEmpty() && grouped.first().first != "user") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", "[turn start]") } }
                }
            }
            for ((role, group) in grouped) addJsonObject {
                put("role", role)
                putJsonArray("parts") {
                    for (msg in group) encodeParts(msg)
                }
            }
        }
        if (!tools.isNullOrEmpty()) {
            putJsonArray("tools") {
                addJsonObject {
                    putJsonArray("functionDeclarations") {
                        for (tool in tools) addJsonObject {
                            put("name", tool.function.name)
                            put("description", tool.function.description)
                            put("parameters", tool.function.parameters)
                        }
                    }
                }
            }
        }
        putJsonObject("generationConfig") {
            put("temperature", temperature ?: config.temperature)
            put("maxOutputTokens", maxTokens ?: config.maxTokens)
        }
    }

    private fun JsonArrayBuilder.encodeParts(msg: ChatMessage) {
        when {
            msg.role == "tool" && msg.toolCallId != null -> addJsonObject {
                putJsonObject("functionResponse") {
                    put("name", msg.name ?: "")
                    putJsonObject("response") { put("result", msg.content ?: "") }
                }
            }
            !msg.toolCalls.isNullOrEmpty() -> {
                for (call in msg.toolCalls) {
                    val args = runCatching { LenientJson.parseToJsonElement(call.function.arguments) }
                        .getOrElse { JsonObject(emptyMap()) }
                        .let { if (it is JsonObject) it else JsonObject(emptyMap()) }
                    addJsonObject {
                        putJsonObject("functionCall") {
                            put("name", call.function.name)
                            put("args", args)
                        }
                    }
                }
                msg.content?.takeIf { it.isNotEmpty() }?.let { text -> addJsonObject { put("text", text) } }
            }
            else -> {
                msg.images?.forEach { image ->
                    addJsonObject {
                        putJsonObject("inline_data") {
                            put("mime_type", image.mimeType)
                            put("data", image.base64)
                        }
                    }
                }
                addJsonObject { put("text", msg.content ?: "") }
            }
        }
    }

    override fun parseResponse(responseText: String): LlmResponse {
        val json = LenientJson.parseToJsonElement(responseText).jsonObject
        val candidate = json.arr("candidates")?.firstOrNull() as? JsonObject ?: return LlmResponse.EMPTY
        val parts = candidate.obj("content")?.arr("parts")?.map { it.jsonObject } ?: return LlmResponse.EMPTY
        val (thoughts, texts) = parts.filter { it.str("text") != null }.partition { it.bool("thought") == true }
        val toolCalls = parts.mapNotNull { it.obj("functionCall") }.mapIndexed { i, fc ->
            ToolCall("gemini_$i", function = FunctionCall(fc.str("name")!!, fc["args"]?.toString() ?: "{}"))
        }
        val finishReason = when (val reason = candidate.str("finishReason")) {
            "STOP" -> "stop"
            "MAX_TOKENS" -> "length"
            else -> if (toolCalls.isNotEmpty()) "tool_calls" else reason
        }
        return LlmResponse(
            content = texts.joinToString("") { it.str("text")!! }.ifEmpty { null },
            toolCalls = toolCalls.ifEmpty { null },
            finishReason = finishReason,
            usage = json.obj("usageMetadata")?.let(::parseUsage),
            reasoning = thoughts.joinToString("") { it.str("text")!! }.ifBlank { null }
        )
    }

    // include thoughts in completionTokens to match openai
    private fun parseUsage(u: JsonObject): Usage {
        val thoughts = u.int("thoughtsTokenCount") ?: 0
        return Usage(
            promptTokens = u.int("promptTokenCount") ?: 0,
            completionTokens = (u.int("candidatesTokenCount") ?: 0) + thoughts,
            cachedTokens = u.int("cachedContentTokenCount") ?: 0,
            reasoningTokens = thoughts
        )
    }
}
