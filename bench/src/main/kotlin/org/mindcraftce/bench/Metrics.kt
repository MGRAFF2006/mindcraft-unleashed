package org.mindcraftce.bench

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class Usage(
    val calls: Int = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val cachedTokens: Long = 0,
    val costUsd: Double = 0.0,
    val unpricedCalls: Int = 0,
    val cacheWriteTokens: Long = 0,
    val latenciesMs: List<Long> = emptyList(),
) {
    val tokens: Long get() = promptTokens + completionTokens

    operator fun plus(o: Usage) = Usage(
        calls + o.calls, promptTokens + o.promptTokens, completionTokens + o.completionTokens,
        cachedTokens + o.cachedTokens, costUsd + o.costUsd, unpricedCalls + o.unpricedCalls,
        cacheWriteTokens + o.cacheWriteTokens, latenciesMs + o.latenciesMs,
    )

    val cacheHitPct: Double? get() = if (promptTokens > 0) cachedTokens * 100.0 / promptTokens else null

    fun latencyPercentile(p: Int): Long? {
        if (latenciesMs.isEmpty()) return null
        val sorted = latenciesMs.sorted()
        return sorted[(Math.ceil(p / 100.0 * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
    }

    companion object {
        private val usageTypes = setOf("llm_response", "brain_turn_end", "llm_summary", "rp_transform", "rp_suppressed", "decision")

        fun of(e: BotEvent): Usage? {
            if (e.type !in usageTypes) return null
            val d = e.data
            val calls = if (e.type == "brain_turn_end") d["llm_calls"]?.toIntOrNull() ?: 0 else 1
            val cost = d["cost_usd"]?.toDoubleOrNull()
            return Usage(
                calls = calls,
                promptTokens = d["prompt_tokens"]?.toLongOrNull() ?: 0,
                completionTokens = d["completion_tokens"]?.toLongOrNull() ?: 0,
                cachedTokens = d["cached_tokens"]?.toLongOrNull() ?: 0,
                costUsd = cost ?: 0.0,
                unpricedCalls = if (cost == null && calls > 0) calls else 0,
                cacheWriteTokens = d["cache_write_tokens"]?.toLongOrNull() ?: 0,
                latenciesMs = (d["latencies_ms"]?.split(',')?.mapNotNull { it.trim().toLongOrNull() }
                    ?: listOfNotNull(d["latency_ms"]?.toLongOrNull())).filter { it > 0 },
            )
        }
    }
}

@Serializable
data class Metrics(
    val task: Usage = Usage(),
    val brain: Usage = Usage(),
    val rp: Usage = Usage(),
    val decisions: Usage = Usage(),
    val summary: Usage = Usage(),
    val toolCalls: Map<String, Int> = emptyMap(),
    val toolErrors: Map<String, Int> = emptyMap(),
    val toolErrorCodes: Map<String, Int> = emptyMap(),
    val taskBlocked: Int = 0,
    val brainWakes: Map<String, Int> = emptyMap(),
    val deaths: List<String> = emptyList(),
    val chatSent: Int = 0,
    val timeToFirstToolMs: Long? = null,
    val gatedWakes: Int = 0,
) {
    val total: Usage get() = task + brain + rp + decisions + summary

    companion object {
        private val errorResult = Regex("""^\s*(error|failed|unknown tool|cannot|could not|can't)\b""", RegexOption.IGNORE_CASE)
        private val errorStatuses = setOf("failed", "blocked")

        // older builds don't send status on tool_result so fall back to text
        private fun isToolError(e: BotEvent): Boolean = when (val status = e.data["status"]) {
            null -> errorResult.containsMatchIn(e.data["result"].orEmpty())
            // action timeout is already counted by its action_error
            else -> status in errorStatuses && e.data["code"] != "action_timeout"
        }

        fun of(events: List<BotEvent>, startMs: Long): Metrics {
            var task = Usage()
            var brain = Usage()
            var rp = Usage()
            var decisions = Usage()
            var summary = Usage()
            var gated = 0
            val calls = sortedMapOf<String, Int>()
            val errors = sortedMapOf<String, Int>()
            val errorCodes = sortedMapOf<String, Int>()
            val wakes = sortedMapOf<String, Int>()
            val deaths = mutableListOf<String>()
            var chat = 0
            var blocked = 0
            var firstTool: Long? = null
            for (e in events) {
                Usage.of(e)?.let { u ->
                    when (e.type) {
                        "llm_response" -> task += u
                        "brain_turn_end" -> brain += u
                        "decision" -> decisions += u
                        "llm_summary" -> summary += u
                        else -> rp += u
                    }
                }
                when (e.type) {
                    "tool_call", "brain_tool_call" -> {
                        val name = e.data["tool_name"] ?: "?"
                        calls.merge(name, 1, Int::plus)
                        if (name == "taskBlocked") blocked++
                        if (name == "say" && e.type == "brain_tool_call") chat++
                        if (e.type == "tool_call" && firstTool == null && e.timestamp >= startMs) firstTool = e.timestamp - startMs
                    }
                    "tool_result" -> if (isToolError(e)) {
                        val name = e.data["tool_name"] ?: "?"
                        errors.merge(name, 1, Int::plus)
                        e.data["code"]?.takeIf { it.isNotEmpty() }?.let { errorCodes.merge("$name: $it", 1, Int::plus) }
                    }
                    "action_error" -> errors.merge(e.data["action_name"] ?: "?", 1, Int::plus)
                    "brain_turn_start" -> wakes.merge(e.data["reason"] ?: "?", 1, Int::plus)
                    "death" -> deaths += e.data["cause"] ?: "unknown"
                    "chat_sent" -> chat++
                    "brain_gated" -> if (e.data["brain_call"] == "false") gated++
                }
            }
            return Metrics(task, brain, rp, decisions, summary, calls, errors, errorCodes, blocked, wakes, deaths, chat, firstTool, gated)
        }
    }
}

object SessionTotals {
    private val nonAdditive = Regex("latency|pct|p50|p95")

    fun delta(after: JsonObject?, before: JsonObject?): JsonObject? {
        if (after == null) return null
        return diff(after, before ?: JsonObject(emptyMap()))
    }

    private fun diff(after: JsonObject, before: JsonObject): JsonObject =
        JsonObject(after.mapNotNull { (key, value) ->
            if (nonAdditive.containsMatchIn(key)) return@mapNotNull null
            val old = before[key]
            key to when (value) {
                is JsonObject -> diff(value, old as? JsonObject ?: JsonObject(emptyMap()))
                is JsonPrimitive -> {
                    val now = value.content.toDoubleOrNull()
                    if (value.isString || now == null) value
                    else {
                        val d = now - ((old as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0)
                        if (value.content.contains('.') || value.content.contains('E')) JsonPrimitive(d)
                        else JsonPrimitive(d.toLong())
                    }
                }
                else -> value
            }
        }.toMap())
}
