package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

// mindcraft.json schema for the web ui (ConfigSchemaTest verifies it against the mod)
object ConfigSchema {
    enum class Type { BOOL, INT, NUMBER, TEXT, CHOICE, SECRET, NAMES, JSON }

    data class Field(
        val path: String,
        val type: Type,
        val label: String,
        val help: String = "",
        val default: JsonElement = JsonNull,
        val choices: List<String> = emptyList(),
        val min: Double? = null,
        val max: Double? = null,
        // allow values outside choices
        val open: Boolean = false,
    )

    data class Section(val id: String, val title: String, val help: String, val fields: List<Field>)

    data class Provider(
        val id: String,
        val label: String,
        val kind: String,
        val baseUrl: String = "",
        val keyEnv: String = "",
        val local: Boolean = false,
        val acpCommand: String = "",
        val install: String = "",
        val auth: String = "",
        val nodeMin: Int = 0,
        // auth methods offered on initialize, default first
        val authMethods: List<String> = emptyList(),
    )

    val PROVIDERS = listOf(
        Provider("ollama", "Ollama", "openai", "http://localhost:11434/v1", local = true, install = "https://ollama.com/download"),
        Provider("lmstudio", "LM Studio", "openai", "http://localhost:1234/v1", local = true, install = "https://lmstudio.ai"),
        Provider("llamacpp", "llama.cpp server", "openai", "http://localhost:8080/v1", local = true),
        Provider("vllm", "vLLM", "openai", "http://localhost:8000/v1", local = true),
        Provider("koboldcpp", "KoboldCpp", "openai", "http://localhost:5001/v1", local = true),
        Provider("textgen", "Text Gen WebUI (oobabooga)", "openai", "http://localhost:5000/v1", local = true),
        Provider("jan", "Jan", "openai", "http://localhost:1337/v1", local = true),
        Provider("localai", "LocalAI", "openai", "http://localhost:8080/v1", local = true),
        Provider("gpt4all", "GPT4All", "openai", "http://localhost:4891/v1", local = true),
        Provider("andy", "Andy API", "openai", AndyOAuth.DEFAULT_BASE_URL, "ANDY_API_KEY",
            auth = "sign in with Mindcraft CE (OAuth), or set ANDY_API_KEY; anonymous works with lower limits"),
        Provider("openai", "OpenAI", "openai", "https://api.openai.com/v1", "OPENAI_API_KEY"),
        Provider("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1", "OPENROUTER_API_KEY"),
        Provider("ollama-cloud", "Ollama Cloud", "openai", "https://ollama.com/v1", "OLLAMA_API_KEY"),
        Provider("groq", "Groq", "openai", "https://api.groq.com/openai/v1", "GROQ_API_KEY"),
        Provider("mistral", "Mistral", "openai", "https://api.mistral.ai/v1", "MISTRAL_API_KEY"),
        Provider("deepseek", "DeepSeek", "openai", "https://api.deepseek.com/v1", "DEEPSEEK_API_KEY"),
        Provider("together", "Together AI", "openai", "https://api.together.xyz/v1", "TOGETHER_API_KEY"),
        Provider("fireworks", "Fireworks AI", "openai", "https://api.fireworks.ai/inference/v1", "FIREWORKS_API_KEY"),
        Provider("xai", "xAI (Grok)", "openai", "https://api.x.ai/v1", "XAI_API_KEY"),
        Provider("perplexity", "Perplexity", "openai", "https://api.perplexity.ai", "PERPLEXITY_API_KEY"),
        Provider("cerebras", "Cerebras", "openai", "https://api.cerebras.ai/v1", "CEREBRAS_API_KEY"),
        Provider("nvidia", "NVIDIA NIM", "openai", "https://integrate.api.nvidia.com/v1", "NVIDIA_API_KEY"),
        Provider("hyperbolic", "Hyperbolic", "openai", "https://api.hyperbolic.xyz/v1", "HYPERBOLIC_API_KEY"),
        Provider("novita", "Novita AI", "openai", "https://api.novita.ai/v3/openai", "NOVITA_API_KEY"),
        Provider("moonshot", "Moonshot (Kimi)", "openai", "https://api.moonshot.ai/v1", "MOONSHOT_API_KEY"),
        Provider("claude", "Anthropic Claude", "claude", "https://api.anthropic.com", "ANTHROPIC_API_KEY"),
        Provider("gemini", "Google Gemini", "gemini", "https://generativelanguage.googleapis.com/v1beta", "GEMINI_API_KEY"),
        Provider("mindcraft", "Mindcraft endpoint (custom protocol)", "mindcraft"),
        // @zed-industries packages are deprecated, use @agentclientprotocol
        Provider("claude-code", "Claude Code (ACP)", "acp", keyEnv = "ANTHROPIC_API_KEY", local = true, acpCommand = "claude-agent-acp",
            install = "npm i -g @agentclientprotocol/claude-agent-acp", nodeMin = 22,
            auth = "sign in once with Claude Code (`claude`, then /login), or set an Anthropic API key"),
        Provider("codex", "OpenAI Codex CLI (ACP)", "acp", keyEnv = "OPENAI_API_KEY", local = true, acpCommand = "codex-acp",
            install = "npm i -g @agentclientprotocol/codex-acp",
            auth = "sign in once with ChatGPT (`codex login`), or set an OpenAI API key (CODEX_API_KEY or OPENAI_API_KEY)",
            authMethods = listOf("chat-gpt", "api-key")),
        Provider("antigravity", "Google Antigravity (ACP)", "acp", keyEnv = "GEMINI_API_KEY", local = true, acpCommand = "agy_acp_server",
            install = "registry:antigravity-acp",
            auth = "sign in with Google (acpAuthMethod oauth-personal opens your browser once), or set a Gemini API key",
            authMethods = listOf("oauth-personal", "gemini-api-key", "oauth-business", "agent-platform")),
        Provider("acp", "Custom ACP agent", "acp", local = true),
        Provider("replay", "Replay a recorded transcript", "replay", local = true),
    )

    private val ALIASES = mapOf(
        "lm-studio" to "lmstudio", "lm_studio" to "lmstudio", "lm studio" to "lmstudio", "llama-cpp" to "llamacpp",
        "llama.cpp" to "llamacpp", "llamafile" to "llamacpp", "kobold" to "koboldcpp", "oobabooga" to "textgen",
        "text-generation-webui" to "textgen", "togetherai" to "together", "grok" to "xai", "pplx" to "perplexity",
        "kimi" to "moonshot", "anthropic" to "claude", "google" to "gemini", "googleai" to "gemini", "google-ai" to "gemini",
        "claudecode" to "claude-code", "claude_code" to "claude-code", "claude code" to "claude-code", "codex-cli" to "codex",
        "codexcli" to "codex", "agy" to "antigravity", "antigravity-acp" to "antigravity", "google-antigravity" to "antigravity",
        "agent-client-protocol" to "acp", "ollama_cloud" to "ollama-cloud", "ollamacloud" to "ollama-cloud",
        "andy-api" to "andy", "andy_api" to "andy", "andyapi" to "andy", "mce-andy" to "andy",
    )

    fun provider(id: String): Provider? {
        val k = id.trim().lowercase()
        return PROVIDERS.firstOrNull { it.id == (ALIASES[k] ?: k) }
    }

    data class DecisionProvider(val id: String, val keyEnv: String, val defaultModel: String)

    val DECISION_PROVIDERS = listOf(
        DecisionProvider("andy", "ANDY_API_KEY", "auto"),
        DecisionProvider("openrouter", "OPENROUTER_API_KEY", "~typesafe/jev-latest"),
        DecisionProvider("typesafe", "TYPESAFE_API_KEY", "jev-latest"),
        DecisionProvider("openai", "OPENAI_API_KEY", "gpt-6-luna"),
        DecisionProvider("mindcraft", "", ""),
    )

    private class Builder(private val prefix: String) {
        val fields = mutableListOf<Field>()
        private fun add(name: String, type: Type, label: String, help: String, default: JsonElement, choices: List<String> = emptyList(),
                        min: Double? = null, max: Double? = null, open: Boolean = false) {
            fields += Field(if (prefix.isEmpty()) name else "$prefix.$name", type, label, help, default, choices, min, max, open)
        }
        fun bool(name: String, label: String, default: Boolean, help: String = "") = add(name, Type.BOOL, label, help, JsonPrimitive(default))
        fun int(name: String, label: String, default: Number?, min: Number, max: Number, help: String = "") =
            add(name, Type.INT, label, help, default?.let(::JsonPrimitive) ?: JsonNull, min = min.toDouble(), max = max.toDouble())
        fun number(name: String, label: String, default: Double?, min: Double, max: Double, help: String = "") =
            add(name, Type.NUMBER, label, help, default?.let(::JsonPrimitive) ?: JsonNull, min = min, max = max)
        fun text(name: String, label: String, default: String?, help: String = "") = add(name, Type.TEXT, label, help, default?.let(::JsonPrimitive) ?: JsonNull)
        fun choice(name: String, label: String, default: String, choices: List<String>, help: String = "", open: Boolean = false) =
            add(name, Type.CHOICE, label, help, JsonPrimitive(default), choices, open = open)
        fun secret(name: String, label: String, help: String = "") = add(name, Type.SECRET, label, help, JsonPrimitive(""))
        fun names(name: String, label: String, help: String = "") = add(name, Type.NAMES, label, help, JsonArray(emptyList()))
        fun json(name: String, label: String, default: JsonElement, help: String = "") = add(name, Type.JSON, label, help, default)
    }

    private fun section(id: String, title: String, help: String, prefix: String = id, body: Builder.() -> Unit) =
        Section(id, title, help, Builder(prefix).apply(body).fields)

    private val EFFORTS = listOf("", "none", "minimal", "low", "medium", "high", "xhigh", "max")

    private fun Builder.llm(main: Boolean) {
        choice("provider", "Provider", "ollama", PROVIDERS.map { it.id }, "a known provider supplies the base URL; any other name is OpenAI-compatible", open = true)
        text("baseUrl", "Base URL", "", "blank uses the provider's default")
        text("model", "Model", "llama3", "for an ACP agent, one it offers (like sonnet); blank is its default")
        secret("apiKey", "API key", "kept in the bot's .env, never in mindcraft.json")
        int("maxTokens", "Max tokens", 8192, 256, 200_000)
        number("temperature", "Temperature", 0.7, 0.0, 2.0)
        choice("reasoningEffort", "Reasoning effort", "", EFFORTS, "blank sends nothing (provider default); an ACP agent offers its own levels", open = true)
        int("timeoutSeconds", "Timeout (s)", 120, 5, 900)
        int("maxRetries", "Retries", 3, 0, 10)
        bool("nativeToolCalls", "Native tool calls", true, "off for endpoints that only return text (ACP agents)")
        bool("supportsVision", "Accepts images", false, "needed before vision frames are sent to this endpoint")
        text("acpCommand", "Agent command", "", "ACP: the CLI that is spawned; blank uses the provider's default")
        json("acpEnv", "Agent environment", JsonObject(emptyMap()), "ACP: extra variables for the agent process, like ANTHROPIC_MODEL")
        text("acpCwd", "Agent working directory", "", "ACP: blank is the bot's own sandbox folder")
        int("acpMaxTurnSeconds", "Agent turn cap (s)", 900, 0, 7200, "ACP: a turn ends after this however busy; timeoutSeconds is how long it may go silent. 0 = no cap")
        bool("acpReuseSession", "Keep the agent's session", true, "ACP: send only what is new each turn; off resends the whole conversation every call")
        text("acpAuthMethod", "Agent sign-in method", "", "ACP: an id the agent offers (oauth-personal, chat-gpt, api-key, ...); blank uses its API-key method when a key is set, else its saved login")
        bool("acpAutoApprove", "Let the agent use its own tools", false, "ACP: files and terminal in its working directory; it then acts on this machine")
        bool("acpExposeTools", "Give the agent the bot's tools", false, "ACP: over MCP; needs the API on and native tool calls")
        choice("acpFilePolicy", "Agent file access", "", listOf("", "jail"), "ACP: jail = it reads and writes only in its working directory, through the bot; no terminal or web (the pack developer uses it)")
        bool("dataLogAllowed", "Endpoint may store calls", false, "andy and mindcraft providers: tells the endpoint whether it may keep requests (0.25x sharing bonus on Andy when signed in)")
        if (main) {
            number("pricing.inputPerMillion", "Input $/M tokens", null, 0.0, 1000.0, "only when the provider reports no cost")
            number("pricing.cachedInputPerMillion", "Cached input $/M", null, 0.0, 1000.0)
            number("pricing.outputPerMillion", "Output $/M tokens", null, 0.0, 1000.0)
            text("record", "Record replies to", "", "JSONL file per role, for bench replays")
            text("replay", "Replay transcript", "", "used with provider replay")
        }
    }

    val SECTIONS: List<Section> = listOf(
        section("server", "Minecraft server", "where the bot joins") {
            text("address", "Address", "localhost")
            int("port", "Port", 25565, 1, 65535)
            bool("autoConnect", "Join on start", true)
            bool("autoReconnect", "Rejoin after a disconnect", true)
            int("reconnectDelaySeconds", "Rejoin delay (s)", 5, 1, 600)
            bool("agentWithoutAutoConnect", "Run the agent in any world", false, "with join on start off: still act in a world joined by hand")
            bool("persistAgentState", "Save agent memory per world", true, "turn off to start fresh without reading or overwriting saved goals and memory")
        },
        section("llm", "Brain model", "the main endpoint; the Task and RP agents use it unless they have their own") { llm(main = true) },
        section("taskLlm", "Task model", "the agent that carries out directives; blank inherits the Brain") { llm(main = false) },
        section("rpLlm", "Chat (RP) model", "the voice that turns notes into chat lines; blank inherits the Brain") { llm(main = false) },
        section("budget", "Spending limits", "the bot stops calling models at a limit until it is raised or resets", prefix = "llm.budget") {
            number("usdPerDay", "USD per day", null, 0.0, 10_000.0)
            number("usdPerSession", "USD per session", null, 0.0, 10_000.0)
            int("tokensPerHour", "Tokens per hour", null, 0, 1_000_000_000)
        },
        section("modelSelection", "Task model roster", "models the Brain may pick per directive") {
            bool("enabled", "Let the Brain pick", false)
            text("defaultTaskModel", "Default roster model", "")
            json("models", "Models", JsonArray(emptyList()), "[{id, llm: {...}, scores: {cost, intelligence, ...}, notes, enabled}]")
            json("criteria", "Criteria", JsonNull, "blank uses the built-in cost / intelligence / speed / creativity / knowledge")
        },
        section("brainModelSelection", "Brain model roster", "models used automatically across light check-ins, balanced turns, and full-power planning") {
            bool("enabled", "Enable Brain multi-model", false)
            text("defaultTaskModel", "Default Brain roster model", "")
            json("models", "Models", JsonArray(emptyList()), "[{id, llm: {...}, scores: {cost, intelligence, ...}, notes, enabled}]")
            json("criteria", "Criteria", JsonNull, "blank uses the built-in cost / intelligence / speed / creativity / knowledge")
        },
        section("rpModelSelection", "Chat (RP) model roster", "models used across fast social banter, in-character replies, and reflection") {
            bool("enabled", "Enable RP multi-model", false)
            text("defaultTaskModel", "Default RP roster model", "")
            json("models", "Models", JsonArray(emptyList()), "[{id, llm: {...}, scores: {cost, intelligence, ...}, notes, enabled}]")
            json("criteria", "Criteria", JsonNull, "blank uses the built-in cost / intelligence / speed / creativity / knowledge")
        },
        section("decisions", "Decision models", "fast typed yes/no and choice answers for routing and checks") {
            bool("enabled", "Enabled", false)
            choice("provider", "Provider", "openrouter", DECISION_PROVIDERS.map { it.id })
            text("model", "Model", "", "blank is the provider's default")
            secret("apiKey", "API key", "blank uses the provider's usual variable (OPENROUTER_API_KEY, ...)")
            text("url", "Endpoint URL", "")
            int("timeoutMs", "Timeout (ms)", 4000, 500, 60_000)
            number("minConfidence", "Min confidence", 0.6, 0.0, 1.0)
            number("minProbability", "Min probability", 0.85, 0.5, 1.0)
            bool("chatTriage", "Triage player chat", true)
            bool("taskStatus", "Task status checks", true)
            bool("goalCheck", "Goal checks", true)
            bool("social", "Social / worth saying", true)
            bool("voiceCheck", "Voice clarity check", true)
            bool("attachVision", "Attach vision frame", false)
            bool("dataLogAllowed", "Endpoint may store calls", false, "andy and mindcraft providers")
        },
        section("packDev", "Pack developer", "a background lane that writes mods' packs from the gap log; gaps are logged even when it is off") {
            choice("host", "Runs on", "off", listOf("off", "acp", "research"), "acp: a coding agent writes the code; research: the research bot's own model")
            json("llm", "Its model", JsonNull, "an endpoint like llm (an ACP agent is jailed to its draft); blank uses the Brain's")
            bool("bootstrap", "Starter packs for new mods", true)
            number("dailyUsd", "USD per day", 2.0, 0.0, 1000.0)
            number("perGapUsd", "USD per gap", 0.5, 0.0, 100.0)
            number("bootstrapUsd", "USD per starter pack", 1.0, 0.0, 100.0)
            int("perGapMinutes", "Minutes per gap", 30, 1, 600, "the limit for agents that report no cost")
            bool("liveWithoutStaging", "Promote without a research world", true, "then a change goes live at once and rolls back on its own if it keeps failing")
            text("owner", "Whisper to", "", "the player told about things that wait for a decision; blank: dashboard only")
            bool("whisper", "Whisper the owner", true)
        },
        section("knowledge", "Mod knowledge", "cards for every installed mod's items and blocks, searched with the knowledge tool") {
            bool("enabled", "Enabled", true)
            bool("quickResearch", "Build cards on join", true, "from the jar and the registries, no model calls")
            int("maxPromptChars", "Pack notes in the prompt (chars)", 6000, 0, 100_000, "past this, each pack's summary only; the rest through knowledge()")
            int("maxContextChars", "Answer size (chars)", 6000, 500, 50_000)
            bool("mentions", "Card notes on named items", true, "a player naming a mod's item gets its card summary attached for the Brain")
        },
        section("research", "Research bot", "set by `mindcraft research add`: its own world, in-world tests, block experiments") {
            bool("enabled", "This bot is the research bot", false, "it then joins no server")
            text("world", "World folder", "mindcraft-research")
            bool("runner", "Try every block", true)
            names("mods", "Only these mods", "blank: every mod that adds items or blocks")
            int("itemDelayMs", "Pause between blocks (ms)", 250, 0, 60_000)
            bool("freshWorld", "New world every start", true, "the last session's world is deleted, so every block is tried in untouched ground")
            bool("exitWhenDone", "Quit when everything is researched", true, "a clean exit the supervisor does not restart; start it again for new mods")
            bool("design", "Design each mod after researching it", true, "the pack developer writes knowledge, machines and tools (with tests) from what was observed; needs packDev.host")
            number("deep.budgetUsd", "Deep research budget per mod (USD)", 1.0, 0.0, 100.0, "what one deep research of a mod may spend; the daily cap still applies")
            text("deep.model", "Deep research model", "", "blank: the pack developer's model")
            bool("deep.crossMod", "Study mods together", true, "also how the mod works with installed mods that are already deep-researched")
            number("deep.roundUsd", "Budget per round (USD)", 0.25, 0.0, 10.0, "one round works one group of the coverage list")
            int("deep.roundMinutes", "Time per round (min)", 20, 1, 240)
            int("deep.stuckRounds", "Park a group after rounds without progress", 2, 1, 10)
            int("deep.maxExperimentTicks", "Longest wait in an experiment (ticks)", 1200, 0, 24_000, "20 ticks a second")
        },
        section("voice", "Voice", "hear players and talk back through Simple Voice Chat or Plasmo Voice") {
            bool("enabled", "Enabled", false, "transcribing players is something they should agree to")
            text("transport", "Voice mod", "auto", "auto, svc or plasmo")
            choice("listen", "Listen to", "all", listOf("all", "allow", "off"))
            names("allow", "Allow list", "with listen = allow")
            names("ignore", "Never transcribe")
            number("maxDistance", "Hear within (blocks)", 32.0, 1.0, 512.0)
            bool("listenToOther", "Transcribe non-player audio", false)
            choice("reply", "Answer by", "nearby", listOf("nearby", "mirror", "voice", "chat", "both"))
            number("replyDistance", "Talk within (blocks)", 24.0, 1.0, 512.0)
            bool("bargeIn", "Stop talking when someone speaks", true)
            int("maxConcurrentStt", "Parallel transcriptions", 3, 1, 16)
            int("maxQueuedPerSpeaker", "Queued per speaker", 3, 1, 20)
            int("batchWindowMs", "Batch window (ms)", 1200, 0, 10_000)
            for ((k, label) in listOf("stt" to "Speech to text", "tts" to "Text to speech")) {
                choice("$k.provider", "$label provider", "openai-compatible", listOf("openai-compatible"))
                text("$k.baseUrl", "$label URL", "https://api.openai.com/v1")
                text("$k.model", "$label model", "")
                secret("$k.apiKey", "$label API key")
                if (k == "tts") text("$k.voice", "Voice", "", "blank is alloy")
                text("$k.language", "$label language", null, "a code like en or tr; blank lets the model decide")
                int("$k.timeoutSeconds", "$label timeout (s)", 60, 5, 600)
            }
            int("segmenter.endSilenceMs", "End of speech after (ms)", 700, 100, 5000)
            int("segmenter.minUtteranceMs", "Shortest utterance (ms)", 300, 0, 5000)
            int("segmenter.maxUtteranceMs", "Longest utterance (ms)", 15_000, 1000, 60_000)
            number("segmenter.silenceRms", "Silence level", 250.0, 0.0, 10_000.0)
            number("segmenter.voicedRms", "Speech level", 700.0, 0.0, 20_000.0, "20 ms frames this loud count as speech")
            int("segmenter.minVoicedMs", "Shortest speech (ms)", 200, 0, 5000, "less speech than this is never transcribed; stops sentences made up from noise")
        },
        section("vision", "Vision", "first-person frames for the dashboard and vision models") {
            bool("enabled", "Enabled", false)
            choice("resolution", "Resolution", "480p", listOf("360p", "480p", "720p"))
            int("captureIntervalMs", "Capture every (ms)", 1000, 0, 60_000, "0 renders only on request")
            int("idlePauseMs", "Pause when unwatched after (ms)", 30_000, 1000, 600_000)
            choice("source", "Renderer", "auto", listOf("auto", "raycast", "screenshot"), "raycast under HeadlessMc")
            int("jpegQuality", "JPEG quality", 70, 10, 100)
            int("maxDistance", "View distance", 64, 8, 256)
            int("threads", "Render threads", 2, 1, 16)
            number("fovDegrees", "Field of view", 70.0, 30.0, 120.0)
            choice("renderMode", "Raycast quality", "eco", listOf("eco", "standard", "heavy"), "standard draws mob shapes, heavy adds textures and animation")
            choice("llmAttach", "Send frames to the model", "off", listOf("off", "tool", "auto"), "needs an endpoint that accepts images")
        },
        section("behavior", "Behavior", "what the bot does on its own") {
            bool("brainEnabled", "Brain supervises", true, "off runs the older single-loop agent")
            bool("rpAgent", "Chat agent", true)
            bool("greetOnJoin", "Greet on join", true)
            bool("autoEat", "Eat when hungry", true)
            bool("selfDefense", "Defend itself", true)
            bool("dangerAvoidance", "Avoid danger", true)
            bool("waterSafety", "Water safety", true)
            bool("nightSafety", "Night safety", true, "sleep or shelter at dusk")
            bool("equipGear", "Wear the best gear", true)
            bool("torchPlace", "Place torches", false)
            bool("autoCollect", "Pick up drops", false)
            bool("idleLook", "Look around when idle", true, "watches players who are close or look at it")
            bool("autoRespawn", "Respawn after death", true)
            bool("selfPrompter", "Self-prompter", false, "keeps working on its default goal")
            text("defaultGoal", "Default goal", "")
            int("brainCheckInSeconds", "Brain check-in (s)", 60, 0, 3600, "0 disables periodic check-ins")
            int("maxCommandsPerTurn", "Commands per turn", 10, 1, 200)
            int("maxCommandsPerGoal", "Commands per goal", 20, 1, 500)
            int("maxCommandsHardCap", "Commands hard cap", 80, 1, 1000)
            int("maxCommandsPerResponse", "Commands per response", 12, 1, 100)
            int("maxSelfContinues", "Self-continues", 2, 0, 20)
            int("actionTimeoutMs", "Action timeout (ms)", 60_000, 1000, 3_600_000)
            int("maxTravelBlocks", "Max travel (blocks)", 256, 0, 100_000, "0 is no limit")
            int("scriptTimeoutMs", "Script timeout (ms)", 30_000, 1000, 600_000)
            int("modeCheckIntervalTicks", "Mode check every (ticks)", 5, 1, 200)
            int("modeCooldownMs", "Mode cooldown (ms)", 6000, 0, 600_000)
            int("historyWindowSize", "History window", 20, 4, 200)
            bool("baritoneAllowSprint", "Pathing: sprint", true)
            bool("baritoneAllowParkour", "Pathing: parkour", true)
            bool("baritoneAllowBreak", "Pathing: break blocks", true)
            bool("baritoneAllowPlace", "Pathing: place blocks", true)
            int("maxRepeatedToolFailures", "Max repeated tool failures", 3, 0, 50, "0 = off")
            int("maxConsecutiveFailedActions", "Max consecutive failed actions", 5, 0, 50, "0 = off")
            choice("agentMode", "Agent mode", "rp", listOf("rp", "helper"))
            choice("proactiveness", "Proactiveness", "balanced", listOf("passive", "balanced", "proactive", "autonomous"))
            choice("playstyle", "Playstyle", "auto", listOf("auto", "chill", "expedition", "aggressive"))
            bool("fastMacros", "Fast macros", true, "lets brain run simple one-step actions directly")
            bool("socialFrontEnd", "Social front-end", true)
            bool("autonomousDrives", "Autonomous drives", true)
            bool("reflectorEnabled", "Reflector", true)
            bool("rpRewrite", "Legacy RP rewrite", false, "legacy RpAgent rewrite of brain say()")
            bool("autoEscalateTaskModel", "Auto-escalate task model", false)
        },
        section("api", "Dashboard API", "the bot's own dashboard and HTTP API") {
            bool("enabled", "Enabled", false)
            int("port", "Port", 8081, 1, 65535)
            text("bindAddress", "Bind address", "127.0.0.1", "beyond 127.0.0.1 only with an auth key")
            secret("authKey", "Auth key")
        },
        section("unsafe", "UNSAFE: web and files", "abilities beyond the game; each is off until you turn it on, and the bot decides on its own what to fetch, search or write") {
            bool("http.enabled", "HTTP requests", false, "the bot fetches URLs (pages, APIs) on its own")
            names("http.methods", "Allowed methods", "GET unless you add POST, PUT, PATCH, DELETE, HEAD")
            names("http.allowHosts", "Allowed hosts", "empty: any public host; example.org also covers its subdomains")
            bool("http.allowPrivateNetwork", "Allow this computer and the local network", false, "routers and local services stay blocked unless on")
            int("http.maxResponseKb", "Max response (KB)", 256, 1, 10_240)
            int("http.timeoutSeconds", "HTTP timeout (s)", 20, 1, 120)
            bool("webSearch.enabled", "Web search", false, "the bot searches the web on its own")
            choice("webSearch.provider", "Search provider", "searxng", listOf("searxng", "brave", "openrouter"), "openrouter: OpenRouter's web search with the OpenRouter key, about \$0.02 a search")
            text("webSearch.url", "SearXNG URL", "", "your instance, with json under search.formats in its settings.yml")
            secret("webSearch.apiKey", "Search API key", "Brave Search needs one; openrouter uses OPENROUTER_API_KEY when blank")
            text("webSearch.language", "Result language", "", "a code like en or tr; blank is the engine's default")
            int("webSearch.maxResults", "Results per search", 6, 1, 10)
            int("webSearch.timeoutSeconds", "Search timeout (s)", 15, 1, 120)
            text("webSearch.model", "Search model (openrouter)", "", "blank: the bot's own model")
            bool("workspace.enabled", "Workspace folder", false, "a folder of its own that persists: global plus one per server, with memory.md")
            text("workspace.dir", "Workspace folder path", "", "blank: <bot>/mindcraft/workspace")
            int("workspace.maxFileKb", "Max file size (KB)", 512, 1, 10_240)
            int("workspace.maxTotalMb", "Max folder size (MB)", 100, 1, 10_000)
            bool("workspace.allowRun", "Run its saved scripts", true, "runScript(file=...) runs .js files from the workspace")
        },
        section("general", "General", "which personality file in config/profiles the bot uses", prefix = "") {
            text("profile", "Profile", "default")
        },
    )

    // roles that can be their own endpoint object or omitted to inherit llm
    val CONTAINERS = setOf("taskLlm", "rpLlm")

    val FIELDS: Map<String, Field> = SECTIONS.flatMap { it.fields }.associateBy { it.path }

    fun json(): JsonObject = buildJsonObject {
        putJsonArray("sections") {
            for (s in SECTIONS) addJsonObject {
                put("id", s.id)
                put("title", s.title)
                put("help", s.help)
                putJsonArray("fields") {
                    for (f in s.fields) addJsonObject {
                        put("path", f.path)
                        put("type", f.type.name.lowercase())
                        put("label", f.label)
                        if (f.help.isNotEmpty()) put("help", f.help)
                        put("default", f.default)
                        if (f.choices.isNotEmpty()) putJsonArray("choices") { f.choices.forEach { add(JsonPrimitive(it)) } }
                        f.min?.let { put("min", it) }
                        f.max?.let { put("max", it) }
                        if (f.open) put("open", true)
                    }
                }
            }
        }
        putJsonArray("providers") {
            for (p in PROVIDERS) addJsonObject {
                put("id", p.id)
                put("label", p.label)
                put("kind", p.kind)
                put("baseUrl", p.baseUrl)
                put("keyEnv", p.keyEnv)
                put("local", p.local)
                put("acpCommand", p.acpCommand)
                put("install", p.install)
                put("auth", p.auth)
                if (p.nodeMin > 0) put("nodeMin", p.nodeMin)
                if (p.authMethods.isNotEmpty()) putJsonArray("authMethods") { p.authMethods.forEach { add(JsonPrimitive(it)) } }
            }
        }
        putJsonArray("decisionProviders") {
            for (p in DECISION_PROVIDERS) addJsonObject {
                put("id", p.id)
                put("keyEnv", p.keyEnv)
                put("defaultModel", p.defaultModel)
            }
        }
    }

    fun problem(f: Field, value: JsonElement): String? {
        if (value is JsonNull) return null
        val p = value as? JsonPrimitive
        if (p != null && p.isString && EnvRefs.isReference(p.content)) return null
        fun range(n: Double): String? =
            if ((f.min != null && n < f.min) || (f.max != null && n > f.max)) "${f.path}: $n is outside ${fmt(f.min)}..${fmt(f.max)}" else null
        return when (f.type) {
            Type.BOOL -> if (p == null || p.isString || p.content !in setOf("true", "false")) "${f.path} must be true or false" else null
            Type.INT -> {
                val n = p?.takeIf { !it.isString }?.content?.toLongOrNull() ?: return "${f.path} must be a whole number"
                range(n.toDouble())
            }
            Type.NUMBER -> {
                val n = p?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return "${f.path} must be a number"
                range(n)
            }
            Type.TEXT, Type.SECRET -> if (p == null || !p.isString) "${f.path} must be text" else if (p.content.length > 4096) "${f.path} is too long" else null
            Type.CHOICE -> when {
                p == null || !p.isString -> "${f.path} must be text"
                !f.open && p.content !in f.choices -> "${f.path}: '${p.content}' is not one of ${f.choices.filter { it.isNotEmpty() }.joinToString()}"
                else -> null
            }
            Type.NAMES -> if (value !is JsonArray || value.any { it !is JsonPrimitive || !it.isString }) "${f.path} must be a list of names" else null
            Type.JSON -> when {
                f.path.endsWith("acpEnv") && (value !is JsonObject || value.values.any { it !is JsonPrimitive || !it.isString }) ->
                    "${f.path} must map variable names to text"
                (f.path == "modelSelection.models" || f.path == "brainModelSelection.models" || f.path == "rpModelSelection.models") &&
                    (value !is JsonArray || value.any { (it as? JsonObject)?.get("id") !is JsonPrimitive }) ->
                    "${f.path} must be a list of models, each with an id"
                (f.path == "modelSelection.criteria" || f.path == "brainModelSelection.criteria" || f.path == "rpModelSelection.criteria") &&
                    value !is JsonArray -> "${f.path} must be a list"
                else -> null
            }
        }
    }

    private fun fmt(d: Double?) = d?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() } ?: ""
}
