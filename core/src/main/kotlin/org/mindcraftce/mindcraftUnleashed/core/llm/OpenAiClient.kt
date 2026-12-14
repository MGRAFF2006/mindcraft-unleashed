package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.double
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.llm.model.*
import org.mindcraftce.mindcraftUnleashed.core.obj
import org.mindcraftce.mindcraftUnleashed.core.str
import java.io.BufferedReader
import java.net.http.HttpRequest

class OpenAiClient(config: LlmConfig, tuning: LlmTuning = LlmTuning.NONE) : HttpLlmClient(config, tuning) {
    override val providerName = "openai-compatible"

    private val baseUrl: String = LlmProviders.resolveBaseUrl(config)

    private val isOpenRouter = LlmProviders.find(config.provider)?.id == "openrouter" || "openrouter.ai" in baseUrl

    private val isAndy = AndyAuth.isAndyEndpoint(config.provider, baseUrl)

    // strict openai-compatible servers (mistral, groq) reject unknown top-level fields
    private val acceptsCacheKey = isOpenRouter || LlmProviders.find(config.provider)?.id == "openai" || "api.openai.com" in baseUrl

    init {
        val details = buildList {
            add("provider" to config.provider)
            add("model" to config.model)
            if (isAndy && config.apiKey.isBlank()) {
                add("auth" to if (AndyAuth.loadForOrigin(baseUrl) != null) "oauth" else "anonymous")
            }
        }
        logEndpoint("${baseUrl.ifBlank { "<unset!>" }}/chat/completions", *details.toTypedArray())
    }

    override fun requestUrl() = "$baseUrl/chat/completions"

    override fun headers(): Map<String, String> = headers(LlmCall(LlmCaller(tuning.loop ?: "unknown"), ""))

    override fun headers(call: LlmCall): Map<String, String> = buildMap {
        val token = config.apiKey.trim().ifEmpty {
            if (isAndy) AndyAuth.validAccessToken(baseUrl).orEmpty() else ""
        }
        if (token.isNotEmpty()) put("Authorization", "Bearer $token")
        if (isOpenRouter) {
            put("HTTP-Referer", "https://github.com/mindcraft-ce/mindcraft-unleashed")
            put("X-Title", "Mindcraft Unleashed")
        } else if (isAndy) {
            put("X-Title", AndyAuth.CLIENT_TITLE)
            call.caller.role.trim().takeIf { it.isNotEmpty() }?.let { put("X-Mindcraft-Agent-Type", it) }
            AndyAuth.sanitizeSessionId(call.caller.session)?.let { put("X-Mindcraft-Session-Id", it) }
            if (config.dataLogAllowed) put("X-Mindcraft-Data-Log", "allowed")
        }
    }

    override fun refreshAuthOnUnauthorized(failedRequest: HttpRequest): Boolean {
        if (!isAndy || config.apiKey.isNotBlank()) return false
        val failedToken = failedRequest.headers().firstValue("Authorization").orElse("")
            .removePrefix("Bearer ").trim().takeIf { it.isNotEmpty() } ?: return false
        return AndyAuth.validAccessToken(baseUrl, forceRefresh = true, failedToken = failedToken) != null
    }

    override fun buildRequestBody(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>?,
        temperature: Double?,
        maxTokens: Int?,
        stream: Boolean
    ): JsonObject = buildJsonObject {
        put("model", config.model)
        put("temperature", temperature ?: config.temperature)
        put("max_tokens", maxTokens ?: config.maxTokens)
        config.reasoningEffort?.takeIf { it.isNotBlank() }?.let { put("reasoning_effort", it) }
        if (stream) {
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
        }
        // openrouter omits cost and cache tokens unless requested
        if (isOpenRouter) putJsonObject("usage") { put("include", true) }
        if (acceptsCacheKey) tuning.promptCacheKey?.let { put("prompt_cache_key", it) }
        val marked = if (isOpenRouter) PromptCache.openRouterBreakpoints(messages) else emptySet()
        putJsonArray("messages") { messages.forEachIndexed { i, m -> add(encodeMessage(m, cached = i in marked)) } }
        if (!tools.isNullOrEmpty()) {
            putJsonArray("tools") {
                for (tool in tools) addJsonObject {
                    put("type", tool.type)
                    putJsonObject("function") {
                        put("name", tool.function.name)
                        put("description", tool.function.description)
                        put("parameters", tool.function.parameters)
                    }
                }
            }
        }
    }

    private fun encodeMessage(msg: ChatMessage, cached: Boolean = false) = buildJsonObject {
        put("role", msg.role)
        fun JsonObjectBuilder.mark() { if (cached) put("cache_control", buildJsonObject { put("type", "ephemeral") }) }
        if (!msg.images.isNullOrEmpty()) {
            // use content arrays only for images/cache marks since some servers reject them on non-vision models
            putJsonArray("content") {
                msg.content?.let { text ->
                    addJsonObject {
                        put("type", "text")
                        put("text", text)
                    }
                }
                msg.images.forEachIndexed { i, image -> addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") { put("url", "data:${image.mimeType};base64,${image.base64}") }
                    if (i == msg.images.lastIndex) mark()
                } }
            }
        } else if (cached && !msg.content.isNullOrEmpty()) {
            putJsonArray("content") {
                addJsonObject {
                    put("type", "text")
                    put("text", msg.content)
                    mark()
                }
            }
        } else {
            msg.content?.let { put("content", it) }
        }
        msg.name?.let { put("name", it) }
        msg.toolCallId?.let { put("tool_call_id", it) }
        msg.toolCalls?.let { calls ->
            putJsonArray("tool_calls") {
                for (call in calls) addJsonObject {
                    put("id", call.id)
                    put("type", call.type)
                    putJsonObject("function") {
                        put("name", call.function.name)
                        put("arguments", call.function.arguments)
                    }
                }
            }
        }
    }

    override fun parseStreamResponse(reader: BufferedReader, onToken: ((String) -> Unit)?): LlmResponse {
        val content = StringBuilder()
        val reasoning = StringBuilder()
        val toolCalls = sortedMapOf<Int, ToolCallBuilder>()
        var finishReason: String? = null
        var usage: Usage? = null

        reader.useLines { lines ->
            for (line in lines) {
                if (!line.startsWith("data: ")) continue
                val data = line.substring(6).trim()
                if (data == "[DONE]") continue
                val json = try {
                    LenientJson.parseToJsonElement(data).jsonObject
                } catch (e: SerializationException) {
                    logger.debug("Stream chunk parse error: {}", e.message)
                    continue
                } catch (e: IllegalArgumentException) {
                    logger.debug("Stream chunk parse error: {}", e.message)
                    continue
                }
                json.obj("usage")?.let { usage = parseUsage(it) }
                val choice = json.arr("choices")?.firstOrNull() as? JsonObject ?: continue
                val delta = choice.obj("delta") ?: continue
                (delta.str("reasoning_content") ?: delta.str("reasoning"))?.let {
                    reasoning.append(it)
                    onToken?.invoke(it)
                }
                delta.str("content")?.let {
                    content.append(it)
                    onToken?.invoke(it)
                }
                delta.arr("tool_calls")?.forEach { tc ->
                    val obj = tc as? JsonObject ?: return@forEach
                    val builder = toolCalls.getOrPut(obj.int("index") ?: 0) { ToolCallBuilder() }
                    obj.str("id")?.let { builder.id = it }
                    obj.obj("function")?.let { fn ->
                        fn.str("name")?.let { builder.name = it }
                        fn.str("arguments")?.let { builder.arguments.append(it) }
                    }
                }
                choice.str("finish_reason")?.let { finishReason = it }
            }
        }

        return LlmResponse(
            content = content.toString().ifBlank { null },
            toolCalls = toolCalls.values.map { ToolCall(it.id, function = FunctionCall(it.name, it.arguments.toString())) }.ifEmpty { null },
            finishReason = finishReason,
            usage = usage,
            reasoning = reasoning.toString().ifBlank { null }
        )
    }

    override fun parseResponse(responseText: String): LlmResponse {
        val json = LenientJson.parseToJsonElement(responseText).jsonObject
        val choice = json.arr("choices")?.firstOrNull() as? JsonObject ?: return LlmResponse.EMPTY
        val message = choice.obj("message") ?: return LlmResponse.EMPTY
        val toolCalls = message.arr("tool_calls")?.map { tc ->
            val obj = tc.jsonObject
            val fn = obj.getValue("function").jsonObject
            ToolCall(obj.str("id")!!, obj.str("type") ?: "function", FunctionCall(fn.str("name")!!, fn.str("arguments")!!))
        }
        return LlmResponse(
            content = message.str("content"),
            toolCalls = toolCalls,
            finishReason = choice.str("finish_reason"),
            usage = json.obj("usage")?.let(::parseUsage),
            reasoning = (message.str("reasoning_content") ?: message.str("reasoning"))?.ifBlank { null }
        )
    }

    private fun parseUsage(u: JsonObject): Usage {
        val prompt = u.obj("prompt_tokens_details")
        return Usage(
            promptTokens = u.int("prompt_tokens") ?: 0,
            completionTokens = u.int("completion_tokens") ?: 0,
            cachedTokens = prompt?.int("cached_tokens") ?: 0,
            cacheWriteTokens = prompt?.int("cache_write_tokens") ?: 0,
            reasoningTokens = u.obj("completion_tokens_details")?.int("reasoning_tokens") ?: 0,
            costUsd = u.double("cost")
        )
    }

    private class ToolCallBuilder {
        var id = ""
        var name = ""
        val arguments = StringBuilder()
    }
}
