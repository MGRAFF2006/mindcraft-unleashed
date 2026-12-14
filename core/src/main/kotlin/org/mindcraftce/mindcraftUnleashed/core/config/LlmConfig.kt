package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage

@Serializable
data class LlmConfig(
    // LlmProviders preset or any unknown name for generic openai http
    val provider: String = "ollama",
    // empty uses the provider's default endpoint
    val baseUrl: String = "",
    val model: String = "llama3",
    val apiKey: String = "",
    var maxTokens: Int = 8192,
    var temperature: Double = 0.7,
    val timeoutSeconds: Int = 120,
    val maxRetries: Int = 3,
    // false puts inline !tool() docs in the prompt instead of tool schemas
    val nativeToolCalls: Boolean = true,
    val supportsVision: Boolean = false,
    // none, minimal, low, medium or high (openai-style endpoints)
    val reasoningEffort: String? = null,
    // fallback usd/million rates when provider doesn't report cost
    val pricing: LlmPricing? = null,
    var budget: LlmBudget? = null,
    // jsonl path to append replies to (top-level llm config only)
    val record: String = "",
    // jsonl transcript replayed per role when provider is "replay"
    val replay: String = "",
    // mindcraft and andy providers
    val dataLogAllowed: Boolean = false,

    val acpCommand: String = "",
    val acpEnv: Map<String, String> = emptyMap(),
    // defaults to <gameDir>/mindcraft/acp-workspace
    val acpCwd: String = "",
    val acpAuthMethod: String = "",
    // 0 = no turn cap
    val acpMaxTurnSeconds: Int = 900,
    val acpReuseSession: Boolean = true,
    // for the agent's own tools, mcp game tools are always approved
    val acpAutoApprove: Boolean = false,
    // "jail" restricts file access to acpCwd and denies terminal/web even with acpAutoApprove
    val acpFilePolicy: String = "",
    // exposes game tools over mcp, requires api.enabled and nativeToolCalls
    val acpExposeTools: Boolean = false
)

// warns at 80%, pauses at 100%
@Serializable
data class LlmBudget(
    var usdPerDay: Double? = null,
    var usdPerSession: Double? = null,
    var tokensPerHour: Long? = null
)

@Serializable
data class LlmPricing(
    val inputPerMillion: Double? = null,
    // null bills cached input at inputPerMillion
    val cachedInputPerMillion: Double? = null,
    val outputPerMillion: Double? = null
) {
    fun costOf(usage: Usage): Double? {
        val cached = usage.cachedTokens.coerceIn(0, usage.promptTokens)
        val uncached = usage.promptTokens - cached
        val uncachedCost = partCost(uncached, inputPerMillion) ?: return null
        val cachedCost = partCost(cached, cachedInputPerMillion ?: inputPerMillion) ?: return null
        val outputCost = partCost(usage.completionTokens, outputPerMillion) ?: return null
        return uncachedCost + cachedCost + outputCost
    }

    private fun partCost(tokens: Int, rate: Double?): Double? =
        if (tokens <= 0) 0.0 else rate?.let { tokens * it / 1_000_000 }
}
