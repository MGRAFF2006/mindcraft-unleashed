package org.mindcraftce.mindcraftUnleashed.core.llm

import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig

object LlmProviders {

    enum class Kind { OPENAI, CLAUDE, GEMINI, ACP, REPLAY, MINDCRAFT }

    data class Provider(
        val id: String,
        val label: String,
        val kind: Kind,
        val defaultBaseUrl: String = "",
        val requiresApiKey: Boolean = true,
        val nativeTools: Boolean = true,
        val local: Boolean = false,
        val aliases: Set<String> = emptySet(),
        val defaultAcpCommand: String = "",
        val apiKeyEnvVar: String = "",
    )

    // order here is the dashboard display order
    private val providers: List<Provider> = listOf(
        Provider("ollama", "Ollama", Kind.OPENAI, "http://localhost:11434/v1",
            requiresApiKey = false, local = true),
        Provider("lmstudio", "LM Studio", Kind.OPENAI, "http://localhost:1234/v1",
            requiresApiKey = false, local = true, aliases = setOf("lm-studio", "lm_studio", "lm studio")),
        Provider("llamacpp", "llama.cpp server", Kind.OPENAI, "http://localhost:8080/v1",
            requiresApiKey = false, local = true, aliases = setOf("llama-cpp", "llama.cpp", "llamafile")),
        Provider("vllm", "vLLM", Kind.OPENAI, "http://localhost:8000/v1",
            requiresApiKey = false, local = true),
        Provider("koboldcpp", "KoboldCpp", Kind.OPENAI, "http://localhost:5001/v1",
            requiresApiKey = false, local = true, aliases = setOf("kobold")),
        Provider("textgen", "Text Gen WebUI (oobabooga)", Kind.OPENAI, "http://localhost:5000/v1",
            requiresApiKey = false, local = true, aliases = setOf("oobabooga", "text-generation-webui")),
        Provider("jan", "Jan", Kind.OPENAI, "http://localhost:1337/v1",
            requiresApiKey = false, local = true),
        Provider("localai", "LocalAI", Kind.OPENAI, "http://localhost:8080/v1",
            requiresApiKey = false, local = true),
        Provider("gpt4all", "GPT4All", Kind.OPENAI, "http://localhost:4891/v1",
            requiresApiKey = false, local = true),

        Provider("andy", "Andy API", Kind.OPENAI, AndyAuth.DEFAULT_BASE_URL,
            requiresApiKey = false, aliases = setOf("andy-api", "andy_api", "andyapi", "mce-andy"),
            apiKeyEnvVar = "ANDY_API_KEY"),
        Provider("openai", "OpenAI", Kind.OPENAI, "https://api.openai.com/v1"),
        Provider("openrouter", "OpenRouter", Kind.OPENAI, "https://openrouter.ai/api/v1"),
        Provider("ollama-cloud", "Ollama Cloud", Kind.OPENAI, "https://ollama.com/v1",
            aliases = setOf("ollama_cloud", "ollamacloud")),
        Provider("groq", "Groq", Kind.OPENAI, "https://api.groq.com/openai/v1"),
        Provider("mistral", "Mistral", Kind.OPENAI, "https://api.mistral.ai/v1"),
        Provider("deepseek", "DeepSeek", Kind.OPENAI, "https://api.deepseek.com/v1"),
        Provider("together", "Together AI", Kind.OPENAI, "https://api.together.xyz/v1",
            aliases = setOf("togetherai")),
        Provider("fireworks", "Fireworks AI", Kind.OPENAI, "https://api.fireworks.ai/inference/v1"),
        Provider("xai", "xAI (Grok)", Kind.OPENAI, "https://api.x.ai/v1", aliases = setOf("grok")),
        Provider("perplexity", "Perplexity", Kind.OPENAI, "https://api.perplexity.ai",
            aliases = setOf("pplx")),
        Provider("cerebras", "Cerebras", Kind.OPENAI, "https://api.cerebras.ai/v1"),
        Provider("nvidia", "NVIDIA NIM", Kind.OPENAI, "https://integrate.api.nvidia.com/v1"),
        Provider("hyperbolic", "Hyperbolic", Kind.OPENAI, "https://api.hyperbolic.xyz/v1"),
        Provider("novita", "Novita AI", Kind.OPENAI, "https://api.novita.ai/v3/openai"),
        Provider("moonshot", "Moonshot (Kimi)", Kind.OPENAI, "https://api.moonshot.ai/v1",
            aliases = setOf("kimi")),

        Provider("claude", "Anthropic Claude", Kind.CLAUDE, "https://api.anthropic.com",
            aliases = setOf("anthropic")),
        Provider("gemini", "Google Gemini", Kind.GEMINI, "https://generativelanguage.googleapis.com/v1beta",
            aliases = setOf("google", "googleai", "google-ai")),

        Provider("mindcraft", "Mindcraft endpoint (custom protocol)", Kind.MINDCRAFT, requiresApiKey = false,
            aliases = setOf("mindcraft-unleashed", "mindcraft-protocol")),

        Provider("claude-code", "Claude Code (ACP)", Kind.ACP,
            requiresApiKey = false, nativeTools = false, local = true,
            aliases = setOf("claudecode", "claude_code", "claude code"),
            defaultAcpCommand = "claude-agent-acp", apiKeyEnvVar = "ANTHROPIC_API_KEY"),
        Provider("codex", "OpenAI Codex CLI (ACP)", Kind.ACP,
            requiresApiKey = false, nativeTools = false, local = true,
            aliases = setOf("codex-cli", "codexcli"),
            defaultAcpCommand = "codex-acp", apiKeyEnvVar = "OPENAI_API_KEY"),
        Provider("antigravity", "Google Antigravity (ACP)", Kind.ACP,
            requiresApiKey = false, nativeTools = false, local = true,
            aliases = setOf("agy", "antigravity-acp", "google-antigravity"),
            defaultAcpCommand = "agy_acp_server", apiKeyEnvVar = "GEMINI_API_KEY"),
        Provider("acp", "Custom ACP agent", Kind.ACP,
            requiresApiKey = false, nativeTools = false, local = true,
            aliases = setOf("agent-client-protocol")),

        Provider("replay", "Replay a recorded transcript", Kind.REPLAY, requiresApiKey = false, local = true),
    )

    private val byKey: Map<String, Provider> = buildMap {
        for (p in providers) {
            put(p.id.lowercase(), p)
            for (alias in p.aliases) put(alias.lowercase(), p)
        }
    }

    fun find(provider: String): Provider? = byKey[provider.trim().lowercase()]

    fun kindOf(provider: String): Kind = find(provider)?.kind ?: Kind.OPENAI

    fun resolveBaseUrl(config: LlmConfig): String {
        val explicit = config.baseUrl.trim().trimEnd('/')
        if (explicit.isNotEmpty()) return explicit
        return find(config.provider)?.defaultBaseUrl?.trimEnd('/') ?: ""
    }

    fun resolveAcpCommand(config: LlmConfig): String {
        val explicit = config.acpCommand.trim()
        if (explicit.isNotEmpty()) return explicit
        return find(config.provider)?.defaultAcpCommand ?: ""
    }

    fun all(): List<Provider> = providers
}
