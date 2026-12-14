package org.mindcraftce.mindcraftUnleashed.core.llm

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
import java.net.URI
import java.net.http.HttpRequest
import java.time.Duration

class MindcraftClient(config: LlmConfig, tuning: LlmTuning = LlmTuning.NONE) : HttpLlmClient(config, tuning) {
    override val providerName = "mindcraft"

    private val baseUrl: String = LlmProviders.resolveBaseUrl(config)

    init {
        logEndpoint("${baseUrl.ifBlank { "<unset!>" }}/mindcraft/v1/{role}", "model" to config.model, "dataLog" to if (config.dataLogAllowed) "allowed" else "denied")
    }

    internal fun urlFor(role: String) = "$baseUrl/mindcraft/v1/${ROUTE_SAFE.replace(role, "_").ifEmpty { "unknown" }}"

    override fun requestUrl() = urlFor(tuning.loop ?: "unknown")

    override fun buildRequest(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, stream: Boolean, call: LlmCall
    ): HttpRequest = HttpRequest.newBuilder(URI.create(urlFor(call.caller.role)))
        .protocolHeaders(call, config.dataLogAllowed, config.apiKey)
        .header("Accept", if (stream) "text/event-stream" else "application/json")
        .timeout(Duration.ofSeconds(config.timeoutSeconds.toLong()))
        .POST(HttpRequest.BodyPublishers.ofString(body(messages, tools, temperature, maxTokens, stream, call).toString()))
        .build()

    override fun buildRequestBody(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, stream: Boolean
    ): JsonObject = body(messages, tools, temperature, maxTokens, stream, LlmCall(LlmCaller(tuning.loop ?: "unknown"), ""))

    internal fun body(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, stream: Boolean, call: LlmCall
    ): JsonObject = buildJsonObject {
        envelope(call, PURPOSES[call.caller.role] ?: "", config.dataLogAllowed)
        val shots = MindcraftScreenshots(call.caller.frameSource)
        val encoded = messages.mapIndexed { i, m -> encodeMessage(m) { image -> shots.add(image, i) } }
        putJsonObject("contains") {
            put("messages", messages.size)
            put("systemMessages", messages.count { it.role == "system" })
            put("toolResults", messages.count { it.role == "tool" })
            put("screenshots", shots.size)
            put("tools", tools?.size ?: 0)
        }
        put("model", config.model)
        putJsonObject("params") {
            put("temperature", temperature ?: config.temperature)
            put("maxTokens", maxTokens ?: config.maxTokens)
            config.reasoningEffort?.takeIf { it.isNotBlank() }?.let { put("reasoningEffort", it) }
            put("stream", stream)
        }
        putJsonObject("input") {
            putJsonArray("messages") { encoded.forEach { add(it) } }
            putJsonArray("tools") {
                tools?.forEach { t -> addJsonObject {
                    put("name", t.function.name)
                    put("description", t.function.description)
                    put("parameters", t.function.parameters)
                } }
            }
        }
        put("screenshots", shots.toJson())
    }

    private fun encodeMessage(m: ChatMessage, screenshot: (ImageAttachment) -> String) = buildJsonObject {
        put("role", m.role)
        m.content?.let { put("content", it) }
        m.name?.let { put("name", it) }
        m.toolCallId?.let { put("toolCallId", it) }
        m.toolCalls?.let { calls -> putJsonArray("toolCalls") { calls.forEach { c -> addJsonObject {
            put("id", c.id)
            put("name", c.function.name)
            put("arguments", c.function.arguments)
        } } } }
        m.images?.takeIf { it.isNotEmpty() }?.let { images -> putJsonArray("screenshots") { images.forEach { add(screenshot(it)) } } }
    }

    override fun parseResponse(responseText: String): LlmResponse =
        decode(LenientJson.parseToJsonElement(responseText).jsonObject)

    override fun parseStreamResponse(reader: BufferedReader, onToken: ((String) -> Unit)?): LlmResponse {
        val text = StringBuilder()
        val reasoning = StringBuilder()
        var event = "message"
        var result: LlmResponse? = null
        reader.useLines { lines ->
            for (line in lines) {
                when {
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") -> {
                        val json = runCatching { LenientJson.parseToJsonElement(line.substring(5).trim()).jsonObject }.getOrNull()
                        if (json == null) {
                            logger.debug("Mindcraft stream: bad data line in '{}' event", event)
                        } else when (event) {
                            "text" -> json.str("delta")?.let {
                                text.append(it)
                                onToken?.invoke(it)
                            }
                            "reasoning" -> json.str("delta")?.let {
                                reasoning.append(it)
                                onToken?.invoke(it)
                            }
                            "done" -> result = decode(json)
                            "error" -> result = LlmResponse.error(errorMessage(json))
                        }
                    }
                    line.isBlank() -> event = "message"
                }
                if (result != null) break
            }
        }
        // keep partial output if the stream ends before a done event
        return result ?: LlmResponse(text.toString().ifBlank { null }, null, "length", null, reasoning.toString().ifBlank { null })
    }

    private fun decode(json: JsonObject): LlmResponse {
        json["error"]?.let { return LlmResponse.error(errorMessage(json)) }
        val output = json.obj("output") ?: return LlmResponse.EMPTY
        val calls = output.arr("toolCalls")?.mapIndexedNotNull { i, el ->
            val c = el as? JsonObject ?: return@mapIndexedNotNull null
            val name = c.str("name") ?: return@mapIndexedNotNull null
            val args = when (val a = c["arguments"]) {
                null, JsonNull -> "{}"
                is JsonPrimitive -> if (a.isString) a.content else a.toString()
                else -> a.toString()
            }
            ToolCall(c.str("id") ?: "call_$i", function = FunctionCall(name, args))
        }?.ifEmpty { null }
        return LlmResponse(
            content = output.str("text")?.ifEmpty { null },
            toolCalls = calls,
            finishReason = json.str("finish") ?: if (calls != null) "tool_calls" else "stop",
            usage = json.obj("usage")?.let(::decodeUsage),
            reasoning = output.str("reasoning")?.ifBlank { null }
        )
    }

    private fun errorMessage(json: JsonObject): String = when (val e = json["error"]) {
        is JsonObject -> e.str("message") ?: e.toString()
        is JsonPrimitive -> e.content
        else -> json.str("message") ?: json.toString()
    }

    private fun decodeUsage(u: JsonObject) = Usage(
        promptTokens = u.int("promptTokens") ?: 0,
        completionTokens = u.int("completionTokens") ?: 0,
        cachedTokens = u.int("cachedTokens") ?: 0,
        cacheWriteTokens = u.int("cacheWriteTokens") ?: 0,
        reasoningTokens = u.int("reasoningTokens") ?: 0,
        costUsd = u.double("costUsd")
    )

    data class ClientInfo(val mod: String, val minecraft: String, val loader: String)

    companion object {
        internal fun JsonObjectBuilder.envelope(call: LlmCall, purpose: String, dataLogAllowed: Boolean) {
            put("protocol", PROTOCOL)
            put("requestId", call.requestId)
            putJsonObject("caller") {
                put("role", call.caller.role)
                put("purpose", purpose)
                put("agent", call.caller.agent)
                put("session", call.caller.session)
            }
            putJsonObject("client") {
                put("mod", clientInfo.mod)
                put("minecraft", clientInfo.minecraft)
                put("loader", clientInfo.loader)
            }
            putJsonObject("dataLog") { put("allowed", dataLogAllowed) }
        }

        internal fun HttpRequest.Builder.protocolHeaders(call: LlmCall, dataLogAllowed: Boolean, apiKey: String): HttpRequest.Builder = apply {
            header("Content-Type", "application/json")
            header("X-Mindcraft-Protocol", PROTOCOL)
            header("X-Mindcraft-Role", call.caller.role)
            header("X-Mindcraft-Request-Id", call.requestId)
            header("X-Mindcraft-Data-Log", if (dataLogAllowed) "allowed" else "denied")
            if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
        }

        const val PROTOCOL = "mindcraft-unleashed/1"
        private val ROUTE_SAFE = Regex("[^A-Za-z0-9_-]")

        val PURPOSES = mapOf(
            "brain" to "plan: decide goals and issue task directives",
            "task" to "act: carry out a directive with game tools",
            "rp" to "talk: in-character chat replies",
            "summary" to "summarize: compress older conversation history",
            "probe" to "test: dashboard connectivity check",
            "decision" to "classify: answer typed questions with probabilities",
        )

        // populated by the host at startup
        @Volatile var clientInfo = ClientInfo("", "", "")
    }
}
