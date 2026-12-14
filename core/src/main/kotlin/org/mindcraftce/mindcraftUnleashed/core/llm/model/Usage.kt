package org.mindcraftce.mindcraftUnleashed.core.llm.model

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.config.LlmPricing

// promptTokens includes cached and cache-write tokens, completionTokens includes reasoning
@Serializable
data class Usage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val costUsd: Double? = null,
    val latencyMs: Long = 0,
    val timeToFirstTokenMs: Long? = null
) {
    fun priced(pricing: LlmPricing?): Usage =
        if (costUsd != null || pricing == null) this else copy(costUsd = pricing.costOf(this))

    operator fun plus(other: Usage) = Usage(
        promptTokens + other.promptTokens,
        completionTokens + other.completionTokens,
        cachedTokens + other.cachedTokens,
        cacheWriteTokens + other.cacheWriteTokens,
        reasoningTokens + other.reasoningTokens,
        if (costUsd != null && other.costUsd != null) costUsd + other.costUsd else null,
        latencyMs + other.latencyMs,
        timeToFirstTokenMs ?: other.timeToFirstTokenMs
    )

    fun eventFields(): Map<String, String> = buildMap {
        put("prompt_tokens", promptTokens.toString())
        put("completion_tokens", completionTokens.toString())
        put("cached_tokens", cachedTokens.toString())
        put("cache_write_tokens", cacheWriteTokens.toString())
        put("reasoning_tokens", reasoningTokens.toString())
        costUsd?.let { put("cost_usd", it.toString()) }
        put("latency_ms", latencyMs.toString())
        timeToFirstTokenMs?.let { put("ttft_ms", it.toString()) }
    }
}
