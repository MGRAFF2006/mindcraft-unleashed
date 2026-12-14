package org.mindcraftce.mindcraftUnleashed.client.training

import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionProvider
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import java.net.URI

// flags endpoints whose provider terms forbid training on their outputs
object ProviderTerms {
    // bump when WARNING text changes (stored with consent records)
    const val WARNING_VERSION = 1

    const val WARNING = "You are responsible for this. Many AI providers forbid using their outputs to train other " +
        "models. Before you share, check your provider's terms and make sure that what you used in this session " +
        "allows it. If you are not sure, do not share."

    private data class Vendor(val name: String, val termsUrl: String)

    private val OPENAI = Vendor("OpenAI", "https://openai.com/policies/terms-of-use/")
    private val ANTHROPIC = Vendor("Anthropic", "https://www.anthropic.com/legal/commercial-terms")
    private val GOOGLE = Vendor("Google", "https://ai.google.dev/gemini-api/terms")

    private val RESTRICTED_HOSTS = mapOf(
        "api.openai.com" to OPENAI,
        "api.anthropic.com" to ANTHROPIC,
        "generativelanguage.googleapis.com" to GOOGLE,
    )

    // routers like openrouter name the upstream model "<vendor>/<model>"
    private val RESTRICTED_PREFIXES = mapOf("openai/" to OPENAI, "anthropic/" to ANTHROPIC, "google/" to GOOGLE)

    private val KNOWN_HOSTS: Set<String> by lazy {
        LlmProviders.all().mapNotNull { p -> p.defaultBaseUrl.takeIf { it.isNotBlank() }?.let(::hostOf) }.toSet() +
            DecisionProvider.entries.mapNotNull { hostOf(it.url) } + RESTRICTED_HOSTS.keys
    }

    data class RoleTerms(
        val role: String,
        val provider: String,
        val model: String,
        val host: String,
        val restricted: Boolean,
        val vendor: String?,
        val termsUrl: String?,
    )

    fun of(role: String, cfg: LlmConfig): RoleTerms = of(role, cfg.provider, cfg.model, LlmProviders.resolveBaseUrl(cfg))

    fun of(role: String, provider: String, model: String, url: String): RoleTerms {
        val rawHost = hostOf(url)
        val vendor = rawHost?.let(RESTRICTED_HOSTS::get)
            ?: RESTRICTED_PREFIXES.entries.firstOrNull { model.trim().lowercase().startsWith(it.key) }?.value
        return RoleTerms(role, provider, model, hostLabel(rawHost), vendor != null, vendor?.name, vendor?.termsUrl)
    }

    // maps raw host to a safe label (preset, "local" or "custom") so private addresses don't leak
    fun hostLabel(host: String?): String = when {
        host.isNullOrBlank() -> "custom"
        host in KNOWN_HOSTS -> host
        isLocal(host) -> "local"
        else -> "custom"
    }

    private fun isLocal(host: String): Boolean =
        host == "localhost" || host.endsWith(".local") || host.endsWith(".localhost") || host == "::1" ||
            host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("""172\.(1[6-9]|2\d|3[01])\..*""").matches(host)

    private fun hostOf(url: String): String? =
        runCatching { URI(url.trim()).host?.lowercase()?.removeSurrounding("[", "]") }.getOrNull()
}
