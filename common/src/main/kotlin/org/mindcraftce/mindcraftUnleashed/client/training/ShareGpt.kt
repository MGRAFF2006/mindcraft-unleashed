package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall

// converts llm and decision traces to ShareGPT json (TOOLS: llama-factory function_call/observation, PLAIN: <tool_call> tags in human/gpt turns)
object ShareGpt {
    enum class Flavour(val dir: String) { TOOLS("tools"), PLAIN("plain") }

    private val INPUT = setOf("human", "observation")

    private data class Turn(val from: String, val value: String)

    fun record(
        call: TraceCall, system: String?, tools: String?,
        imagePath: (String) -> String? = { "blobs/$it.jpg" }, flavour: Flavour = Flavour.TOOLS,
    ): JsonObject? {
        val plain = flavour == Flavour.PLAIN
        if (call.reply.finishReason == "error") return null
        val images = mutableListOf<String>()
        val turns = mutableListOf<Turn>()
        for (m in call.messages) {
            when (m.role) {
                "user" -> {
                    val paths = m.images.orEmpty().mapNotNull(imagePath)
                    images += paths
                    val text = "<image>".repeat(paths.size) + m.content.orEmpty()
                    if (text.isNotBlank()) turns += Turn("human", text)
                }
                "assistant" -> output(m.content, m.toolCalls, null, plain)?.let(turns::add)
                "tool" -> turns += if (plain) Turn("human", "<tool_response>\n${m.content.orEmpty()}\n</tool_response>")
                    else Turn("observation", m.content.orEmpty())
            }
        }
        val reply = output(call.reply.content, call.reply.toolCalls, call.reply.reasoning, plain) ?: return null
        turns += reply
        val conversations = alternate(turns) ?: return null
        val functions = tools?.let(::functions)
        val systemText = if (plain && functions != null) listOfNotNull(system?.takeIf { it.isNotBlank() }, "# Tools\n<tools>\n$functions\n</tools>").joinToString("\n\n")
            else system
        return buildJsonObject {
            put("id", call.callId)
            put("role", call.role)
            put("model", call.model)
            put(
                "conversations",
                JsonArray(conversations.map { turn ->
                    buildJsonObject {
                        put("from", turn.from)
                        put("value", turn.value)
                    }
                }),
            )
            systemText?.takeIf { it.isNotBlank() }?.let { put("system", it) }
            if (!plain) functions?.let { put("tools", it) }
            if (images.isNotEmpty()) put("images", JsonArray(images.map(::JsonPrimitive)))
        }
    }

    private const val DECISION_SYSTEM = "You are a decision model for a Minecraft agent. Read the state and answer every " +
        "question. Yes/no questions get the probability of yes; choices the option, a probability per option and your " +
        "confidence; scores the level index (0 is the lowest level, fractions allowed) and your confidence."

    fun decision(d: TraceDecision, imagePath: (String) -> String? = { "blobs/$it.jpg" }, flavour: Flavour = Flavour.TOOLS): JsonObject? {
        if (d.answers.isEmpty()) return null
        val image = d.image?.let(imagePath)
        val prefix = if (image != null) "<image>" else ""
        val plain = flavour == Flavour.PLAIN
        val input = if (plain) prefix + decisionText(d) else prefix + buildJsonObject {
            put("purpose", d.purpose)
            put("state", d.state)
            put("questions", d.questions)
        }.toString()
        val output = if (plain) {
            Turn("gpt", d.answers.toString())
        } else {
            Turn(
                "function_call",
                buildJsonObject {
                    put("name", "answer")
                    put("arguments", d.answers)
                }.toString(),
            )
        }
        return buildJsonObject {
            put("id", d.callId)
            put("role", "decisions")
            put("purpose", d.purpose)
            put("model", d.model)
            put(
                "conversations",
                JsonArray(listOf(Turn("human", input), output).map { turn ->
                    buildJsonObject {
                        put("from", turn.from)
                        put("value", turn.value)
                    }
                }),
            )
            put("system", DECISION_SYSTEM)
            if (!plain) put("tools", JsonArray(listOf(DecisionJson.answerSchema(d.questions))).toString())
            if (image != null) put("images", JsonArray(listOf(JsonPrimitive(image))))
        }
    }

    private fun decisionText(d: TraceDecision): String = buildString {
        append("Purpose: ").append(d.purpose).append("\n\nState:\n")
        append((d.state as? JsonPrimitive)?.takeIf { it.isString }?.content ?: d.state.toString())
        append("\n\nQuestions:")
        for ((id, q) in d.questions) {
            val o = q as? JsonObject ?: continue
            fun str(k: String) = (o[k] as? JsonPrimitive)?.content
            append("\n- ").append(id).append(" (")
            when (str("type")) {
                "choice" -> append("choice: ").append((o["options"] as? JsonObject)?.entries?.joinToString("; ") { (k, v) -> "$k = ${(v as? JsonPrimitive)?.content}" })
                "score" -> append("score, lowest to highest: ").append((o["levels"] as? JsonArray)?.joinToString(", ") { (it as? JsonPrimitive)?.content.orEmpty() })
                else -> {
                    append("yes/no")
                    str("ifYes")?.let { append("; yes = ").append(it) }
                    str("ifNo")?.let { append("; no = ").append(it) }
                }
            }
            append("): ").append(str("instructions").orEmpty())
        }
    }

    private fun output(content: String?, toolCalls: List<ToolCall>?, reasoning: String?, plain: Boolean): Turn? {
        val calls = toolCalls.orEmpty().map { c ->
            buildJsonObject {
                put("name", c.function.name)
                put("arguments", runCatching { LenientJson.parseToJsonElement(c.function.arguments) }.getOrElse { JsonPrimitive(c.function.arguments) })
            }
        }
        val thought = reasoning?.trim()?.takeIf { it.isNotEmpty() }?.let { "<think>\n$it\n</think>" }
        val text = content?.trim().orEmpty()
        if (!plain && calls.isNotEmpty()) return Turn("function_call", (calls.singleOrNull() ?: JsonArray(calls)).toString())
        val parts = listOfNotNull(thought, text.ifEmpty { null }) + calls.map { "<tool_call>\n$it\n</tool_call>" }
        if (parts.isEmpty() || (thought != null && parts.size == 1)) return null
        return Turn("gpt", parts.joinToString("\n\n"))
    }

    // ShareGPT requires alternating input/output turns starting with input, so merge same-side neighbors
    private fun alternate(turns: List<Turn>): List<Turn>? {
        val out = mutableListOf<Turn>()
        for (t in turns.dropWhile { it.from !in INPUT }) {
            val last = out.lastOrNull()
            when {
                last == null || (last.from in INPUT) != (t.from in INPUT) -> out += t
                t.from in INPUT -> out[out.lastIndex] = Turn(last.from, last.value + "\n\n" + t.value)
                last.from == "gpt" && t.from == "gpt" -> out[out.lastIndex] = Turn("gpt", last.value + "\n\n" + t.value)
                else -> out[out.lastIndex] = t
            }
        }
        return out.takeIf { it.size >= 2 && it.last().from !in INPUT }
    }

    private fun functions(toolsJson: String): String? = runCatching {
        val list = LenientJson.parseToJsonElement(toolsJson) as JsonArray
        JsonArray(list.map { it.jsonObject["function"] ?: it }).toString()
    }.getOrNull()
}
