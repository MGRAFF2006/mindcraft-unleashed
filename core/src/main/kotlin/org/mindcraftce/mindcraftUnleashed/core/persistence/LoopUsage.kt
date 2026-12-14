package org.mindcraftce.mindcraftUnleashed.core.persistence

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.fixed
import java.util.Locale
import kotlin.math.ceil

class LoopUsage {
    @get:Synchronized
    var calls = 0
        private set
    private var promptTokens = 0L
    private var completionTokens = 0L
    private var cachedTokens = 0L
    private var cacheWriteTokens = 0L
    private var reasoningTokens = 0L
    private var costUsd = 0.0
    private var pricedCalls = 0
    private val latencies = mutableListOf<Long>()

    @Synchronized
    fun record(d: Map<String, String>, calls: Int = 1) {
        this.calls += calls
        promptTokens += d.long("prompt_tokens")
        completionTokens += d.long("completion_tokens")
        cachedTokens += d.long("cached_tokens")
        cacheWriteTokens += d.long("cache_write_tokens")
        reasoningTokens += d.long("reasoning_tokens")
        d["cost_usd"]?.toDoubleOrNull()?.let {
            costUsd += it
            pricedCalls += calls
        }
        val perCall = d["latencies_ms"]?.split(',')?.mapNotNull { it.trim().toLongOrNull() }
            ?: listOfNotNull(d["latency_ms"]?.toLongOrNull())
        latencies += perCall.filter { it > 0 }
    }

    @Synchronized
    fun summary(): String = buildString {
        append("$calls llm calls ↑$promptTokens (cached $cachedTokens")
        cacheHitPct()?.let { append(", ${it.fixed(1)}% hit") }
        if (cacheWriteTokens > 0) append(", wrote $cacheWriteTokens")
        append(") ↓$completionTokens")
        if (reasoningTokens > 0) append(" (reasoning $reasoningTokens)")
        append(" tokens, ")
        append(knownCostUsd()?.let { UsageFormat.cost(it, 5) } ?: "no price")
        percentile(50)?.let { append(", latency p50 ${it}ms p95 ${percentile(95)}ms") }
    }

    @Synchronized
    fun toJson(): JsonObject = buildJsonObject {
        put("calls", calls)
        put("prompt_tokens", promptTokens)
        put("completion_tokens", completionTokens)
        put("cached_tokens", cachedTokens)
        put("cache_write_tokens", cacheWriteTokens)
        put("reasoning_tokens", reasoningTokens)
        put("cache_hit_pct", cacheHitPct())
        put("cost_usd", knownCostUsd())
        put("priced_calls", pricedCalls)
        put("latency_p50_ms", percentile(50))
        put("latency_p95_ms", percentile(95))
    }

    @Synchronized
    fun knownCostUsd(): Double? = costUsd.takeIf { pricedCalls > 0 }

    private fun cacheHitPct(): Double? = if (promptTokens > 0) cachedTokens * 100.0 / promptTokens else null

    private fun percentile(p: Int): Long? {
        if (latencies.isEmpty()) return null
        val sorted = latencies.sorted()
        return sorted[(ceil(p / 100.0 * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
    }

    private fun Map<String, String>.long(key: String) = this[key]?.toLongOrNull() ?: 0L
}

object UsageFormat {
    fun cost(usd: Double, decimals: Int = 6): String = String.format(Locale.ROOT, "\$%.${decimals}f", usd)

    fun line(d: Map<String, String>): String = buildString {
        append("↑${d["prompt_tokens"] ?: "0"} (cached ${d["cached_tokens"] ?: "0"}")
        d["cache_write_tokens"]?.takeIf { (it.toLongOrNull() ?: 0) > 0 }?.let { append(", wrote $it") }
        append(") ↓${d["completion_tokens"] ?: "0"} ")
        append(d["cost_usd"]?.toDoubleOrNull()?.let { cost(it) } ?: "no price")
        d["latency_ms"]?.takeIf { (it.toLongOrNull() ?: 0) > 0 }?.let { append(" ${it}ms") }
        d["ttft_ms"]?.let { append(" (first token ${it}ms)") }
    }
}
