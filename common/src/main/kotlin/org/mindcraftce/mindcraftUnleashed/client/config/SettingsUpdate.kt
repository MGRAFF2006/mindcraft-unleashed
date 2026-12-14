package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelCriterionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.defaultModelCriteria
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystylePreference
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness
import org.mindcraftce.mindcraftUnleashed.core.config.SegmenterConfig
import org.mindcraftce.mindcraftUnleashed.core.config.SpeechEndpoint
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionProvider
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import java.net.URI

object SettingsUpdate {
    const val MASK = "***"

    val ROLES = linkedMapOf("brain" to "llm", "task" to "taskLlm", "rp" to "rpLlm")

    val MAX_TOKENS = 256..200_000
    val TEMPERATURE = 0.0..2.0
    val DECISION_TIMEOUT_MS = 500L..60_000L
    val REASONING_EFFORTS = setOf("none", "minimal", "low", "medium", "high", "xhigh")
    val VOICE_LISTEN = setOf("all", "allow", "off")
    val VOICE_REPLY = setOf("nearby", "mirror", "voice", "chat", "both")
    val SPEECH_PROVIDERS = setOf("openai-compatible")
    val VOICE_DISTANCE = 1.0..512.0
    val SPEECH_TIMEOUT_SECONDS = 5..600

    class Invalid(message: String) : IllegalArgumentException(message)

    class Result(val config: MindcraftConfig, val refs: ConfigRefs, val changed: Set<String>)

    private val LLM_KEYS = setOf("provider", "baseUrl", "model", "apiKey", "clearApiKey", "maxTokens", "temperature", "reasoningEffort", "dataLogAllowed", "nativeToolCalls", "supportsVision")
    private val DECISION_KEYS = setOf(
        "enabled", "provider", "model", "url", "apiKey", "clearApiKey", "timeoutMs", "minConfidence", "minProbability",
        "chatTriage", "taskStatus", "goalCheck", "social", "attachVision", "voiceCheck", "dataLogAllowed"
    )
    private val VOICE_KEYS = setOf(
        "enabled", "transport", "listen", "allow", "ignore", "maxDistance", "listenToOther", "reply", "replyDistance",
        "bargeIn", "batchWindowMs", "stt", "tts", "segmenter"
    )
    private val SPEECH_KEYS = setOf("provider", "baseUrl", "model", "apiKey", "clearApiKey", "voice", "language", "timeoutSeconds")
    private val SEGMENTER_KEYS = setOf("endSilenceMs", "minUtteranceMs", "maxUtteranceMs", "silenceRms", "voicedRms", "minVoicedMs")
    private val BEHAVIOR_KEYS = setOf("agentMode", "proactiveness", "playstyle", "fastMacros", "socialFrontEnd", "autonomousDrives", "reflectorEnabled", "rpRewrite", "autoEscalateTaskModel")
    private val LANGUAGE = Regex("""[a-z]{2,3}(-[A-Za-z]{2,4})?""")
    // only read from `llm` so a role that stops inheriting doesn't copy them
    private val LLM_ONLY = setOf("budget", "record", "replay")

    fun view(config: MindcraftConfig, refs: ConfigRefs, env: (String) -> String? = System::getenv): JsonObject = buildJsonObject {
        putJsonObject("roles") {
            for ((role, key) in ROLES) {
                val own = when (key) {
                    "taskLlm" -> config.taskLlm
                    "rpLlm" -> config.rpLlm
                    else -> config.llm
                }
                putJsonObject(role) {
                    put("path", key)
                    put("inherit", own == null)
                    putLlm(own ?: config.llm)
                }
            }
        }
        putSelection("modelSelection", config.modelSelection)
        putSelection("brainModelSelection", config.brainModelSelection)
        putSelection("rpModelSelection", config.rpModelSelection)
        val d = config.decisions
        val provider = DecisionProvider.find(d.provider)
        putJsonObject("decisions") {
            put("enabled", d.enabled)
            put("provider", d.provider)
            put("model", d.model)
            put("defaultModel", provider?.defaultModel ?: "")
            put("url", d.url)
            put("defaultUrl", provider?.url ?: "")
            put("apiKey", if (d.apiKey.isNotBlank()) MASK else "")
            provider?.let { put("apiKeyEnv", it.apiKeyEnv) }
            put("apiKeyFromEnv", d.apiKey.isBlank() && provider != null && !env(provider.apiKeyEnv).isNullOrBlank())
            put("timeoutMs", d.timeoutMs)
            put("minConfidence", d.minConfidence)
            put("minProbability", d.minProbability)
            put("chatTriage", d.chatTriage)
            put("taskStatus", d.taskStatus)
            put("goalCheck", d.goalCheck)
            put("social", d.social)
            put("attachVision", d.attachVision)
            put("voiceCheck", d.voiceCheck)
            put("dataLogAllowed", d.dataLogAllowed)
        }
        val v = config.voice
        putJsonObject("voice") {
            put("enabled", v.enabled)
            put("transport", v.transport)
            put("listen", v.listen)
            putJsonArray("allow") { v.allow.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("ignore") { v.ignore.forEach { add(JsonPrimitive(it)) } }
            put("maxDistance", v.maxDistance)
            put("listenToOther", v.listenToOther)
            put("reply", v.reply)
            put("replyDistance", v.replyDistance)
            put("bargeIn", v.bargeIn)
            put("batchWindowMs", v.batchWindowMs)
            putJsonObject("stt") { putSpeech(v.stt) }
            putJsonObject("tts") { putSpeech(v.tts) }
            putJsonObject("segmenter") {
                put("endSilenceMs", v.segmenter.endSilenceMs)
                put("minUtteranceMs", v.segmenter.minUtteranceMs)
                put("maxUtteranceMs", v.segmenter.maxUtteranceMs)
                put("silenceRms", v.segmenter.silenceRms)
                put("voicedRms", v.segmenter.voicedRms)
                put("minVoicedMs", v.segmenter.minVoicedMs)
            }
        }
        val b = config.behavior
        putJsonObject("behavior") {
            put("agentMode", b.agentMode.wire)
            put("proactiveness", b.proactiveness.wire)
            put("playstyle", b.playstyle.wire)
            put("fastMacros", b.fastMacros)
            put("socialFrontEnd", b.socialFrontEnd)
            put("autonomousDrives", b.autonomousDrives)
            put("reflectorEnabled", b.reflectorEnabled)
            put("rpRewrite", b.rpRewrite)
            put("autoEscalateTaskModel", b.autoEscalateTaskModel)
        }
        putJsonArray("providers") {
            for (p in LlmProviders.all()) addJsonObject {
                put("id", p.id)
                put("label", p.label)
                put("kind", p.kind.name.lowercase())
                put("baseUrl", p.defaultBaseUrl)
                put("requiresApiKey", p.requiresApiKey)
                put("local", p.local)
            }
        }
        putJsonArray("decisionProviders") {
            for (p in DecisionProvider.entries) addJsonObject {
                put("id", p.id)
                put("url", p.url)
                put("defaultModel", p.defaultModel)
                put("apiKeyEnv", p.apiKeyEnv)
            }
        }
        putJsonObject("refs") {
            for (path in refs.entries.keys) refs.raw(path)?.let { put(path, if (ConfigRefs.isSecret(path)) ConfigRefs.sourceOf(it) else it) }
        }
    }

    private fun JsonObjectBuilder.putSpeech(c: SpeechEndpoint) {
        put("provider", c.provider)
        put("baseUrl", c.baseUrl)
        put("model", c.model)
        put("apiKey", if (c.apiKey.isNotBlank()) MASK else "")
        put("voice", c.voice)
        put("language", c.language ?: "")
        put("timeoutSeconds", c.timeoutSeconds)
    }

    private fun JsonObjectBuilder.putSelection(key: String, ms: ModelSelectionConfig) {
        putJsonObject(key) {
            put("enabled", ms.enabled)
            put("defaultTaskModel", ms.defaultTaskModel)
            putJsonArray("models") {
                for (m in ms.models) addJsonObject {
                    put("id", m.id)
                    put("enabled", m.enabled)
                    put("notes", m.notes)
                    putJsonObject("scores") { m.scores.forEach { (k, v) -> put(k, v) } }
                    putJsonObject("llm") { putLlm(m.llm) }
                }
            }
        }
    }

    private fun JsonObjectBuilder.putLlm(c: LlmConfig) {
        put("provider", c.provider)
        put("kind", LlmProviders.kindOf(c.provider).name.lowercase())
        put("baseUrl", c.baseUrl)
        put("resolvedBaseUrl", LlmProviders.resolveBaseUrl(c))
        put("model", c.model)
        put("apiKey", if (c.apiKey.isNotBlank()) MASK else "")
        put("maxTokens", c.maxTokens)
        put("temperature", c.temperature)
        put("reasoningEffort", c.reasoningEffort ?: "")
        put("dataLogAllowed", c.dataLogAllowed)
        put("nativeToolCalls", c.nativeToolCalls)
        put("supportsVision", c.supportsVision)
    }

    fun apply(
        config: MindcraftConfig,
        refs: ConfigRefs,
        body: JsonObject,
        env: (String) -> String? = System::getenv,
        readFile: (String) -> String? = ConfigRefs.readFileOrNull
    ): Result = Editor(refs, env, readFile).run(config, body)

    private class Editor(refs: ConfigRefs, val env: (String) -> String?, val readFile: (String) -> String?) {
        val refs = LinkedHashMap(refs.entries)
        val changed = linkedSetOf<String>()

        fun run(config: MindcraftConfig, body: JsonObject): Result {
            for (key in body.keys) when (key) {
                "roles", "modelSelection", "brainModelSelection", "rpModelSelection", "decisions", "voice", "behavior" -> {}
                "api", "authKey" -> throw Invalid("the API server and its auth key can't be changed from the dashboard; edit config/mindcraft.json")
                else -> throw Invalid("unknown setting '$key' (expected roles, modelSelection, brainModelSelection, rpModelSelection, decisions, voice or behavior)")
            }
            var llm = config.llm
            var taskLlm = config.taskLlm
            var rpLlm = config.rpLlm
            body["roles"]?.let { rolesEl ->
                val roles = rolesEl.asObject("roles")
                roles.keys.firstOrNull { it !in ROLES }?.let { throw Invalid("unknown role '$it' (expected brain, task or rp)") }
                roles["brain"]?.asObject("roles.brain")?.let { patch ->
                    if ("inherit" in patch) throw Invalid("roles.brain: the Brain endpoint is the one the others inherit")
                    llm = role("brain", "llm", config.llm, patch)
                }
                roles["task"]?.let { taskLlm = inheriting("task", "taskLlm", config.taskLlm, llm, it.asObject("roles.task")) }
                roles["rp"]?.let { rpLlm = inheriting("rp", "rpLlm", config.rpLlm, llm, it.asObject("roles.rp")) }
            }
            val roster = body["modelSelection"]?.let { modelSelection("modelSelection", config.modelSelection, it.asObject("modelSelection")) } ?: config.modelSelection
            val brainRoster = body["brainModelSelection"]?.let { modelSelection("brainModelSelection", config.brainModelSelection, it.asObject("brainModelSelection")) } ?: config.brainModelSelection
            val rpRoster = body["rpModelSelection"]?.let { modelSelection("rpModelSelection", config.rpModelSelection, it.asObject("rpModelSelection")) } ?: config.rpModelSelection
            val decisions = body["decisions"]?.let { decisions(config.decisions, it.asObject("decisions")) } ?: config.decisions
            val voice = body["voice"]?.let { voice(config.voice, it.asObject("voice")) } ?: config.voice
            val behavior = body["behavior"]?.let { behavior(config.behavior, it.asObject("behavior")) } ?: config.behavior
            if (taskLlm != config.taskLlm) changed += "task"
            if (rpLlm != config.rpLlm) changed += "rp"
            val out = config.copy(
                llm = llm,
                taskLlm = taskLlm,
                rpLlm = rpLlm,
                modelSelection = roster,
                brainModelSelection = brainRoster,
                rpModelSelection = rpRoster,
                decisions = decisions,
                voice = voice,
                behavior = behavior
            )
            return Result(out, ConfigRefs(refs), changed)
        }

        fun inheriting(role: String, key: String, own: LlmConfig?, brain: LlmConfig, patch: JsonObject): LlmConfig? {
            val inherit = patch["inherit"]?.let { bool("roles.$role.inherit", it) }
            if (inherit == true) {
                refs.keys.removeAll { it.startsWith("$key.") }
                return null
            }
            val fields = JsonObject(patch - "inherit")
            if (own == null && inherit != false && fields.isEmpty()) return null
            val base = own ?: derive(brain, key)
            return role(role, key, base, fields)
        }

        // copies the brain endpoint and its refs so secrets stay env:/file: on disk
        fun derive(brain: LlmConfig, key: String): LlmConfig {
            for ((path, ref) in refs.entries.toList()) {
                if (!path.startsWith("llm.") || ref.path.getOrNull(1) in LLM_ONLY) continue
                refs[key + path.removePrefix("llm")] = ref.copy(path = listOf(key) + ref.path.drop(1))
            }
            return brain.copy(budget = null, record = "", replay = "")
        }

        fun role(role: String, key: String, base: LlmConfig, patch: JsonObject): LlmConfig {
            val out = llm(listOf(key), "roles.$role", base, patch)
            if (out == base) return base
            changed += role
            return out
        }

        fun llm(path: List<String>, label: String, base: LlmConfig, patch: JsonObject): LlmConfig {
            patch.keys.firstOrNull { it !in LLM_KEYS }?.let { throw Invalid("$label: unknown field '$it'") }
            val clearKey = patch["clearApiKey"]?.let { bool("$label.clearApiKey", it) } == true
            val apiKey = if (clearKey) "".also { refs.remove(render(path + "apiKey")) }
                else text(path + "apiKey", label, base.apiKey, patch["apiKey"], secret = true)
            val effort = text(path + "reasoningEffort", label, base.reasoningEffort ?: "", patch["reasoningEffort"])
            if (effort.isNotEmpty() && effort.lowercase() !in REASONING_EFFORTS) {
                throw Invalid("$label.reasoningEffort: '$effort' is not one of ${REASONING_EFFORTS.joinToString()} (or blank)")
            }
            val out = base.copy(
                provider = text(path + "provider", label, base.provider, patch["provider"]),
                baseUrl = text(path + "baseUrl", label, base.baseUrl, patch["baseUrl"]),
                model = text(path + "model", label, base.model, patch["model"]),
                apiKey = apiKey,
                maxTokens = int(path + "maxTokens", label, base.maxTokens, patch["maxTokens"], MAX_TOKENS),
                temperature = double(path + "temperature", label, base.temperature, patch["temperature"], TEMPERATURE),
                reasoningEffort = effort.ifEmpty { null },
                dataLogAllowed = patch["dataLogAllowed"]?.let { bool("$label.dataLogAllowed", it) } ?: base.dataLogAllowed,
                nativeToolCalls = patch["nativeToolCalls"]?.let { bool("$label.nativeToolCalls", it) } ?: base.nativeToolCalls,
                supportsVision = patch["supportsVision"]?.let { bool("$label.supportsVision", it) } ?: base.supportsVision,
            )
            if (out != base) checkEndpoint(label, out)
            return out
        }

        fun checkEndpoint(label: String, c: LlmConfig) {
            if (c.provider.isBlank()) throw Invalid("$label.provider is required")
            val known = LlmProviders.find(c.provider)
            if (known == null && c.baseUrl.isBlank()) {
                throw Invalid("$label.provider: unknown provider '${c.provider}'; pick a listed one, or set a base URL for a custom OpenAI-compatible endpoint")
            }
            checkUrl("$label.baseUrl", c.baseUrl)
            val kind = LlmProviders.kindOf(c.provider)
            if (kind == LlmProviders.Kind.MINDCRAFT && c.baseUrl.isBlank()) throw Invalid("$label.baseUrl: the Mindcraft protocol has no default server; set your endpoint's root URL")
            if (c.model.isBlank() && kind !in setOf(LlmProviders.Kind.ACP, LlmProviders.Kind.REPLAY, LlmProviders.Kind.MINDCRAFT)) throw Invalid("$label.model is required")
        }

        fun modelSelection(sectionKey: String, base: ModelSelectionConfig, patch: JsonObject): ModelSelectionConfig {
            val allowedTop = setOf("enabled", "defaultTaskModel", "defaultModel", "models", "criteria", "replace")
            patch.keys.firstOrNull { it !in allowedTop }
                ?.let { throw Invalid("$sectionKey: unknown field '$it'") }
            val replace = patch["replace"]?.let { bool("$sectionKey.replace", it) } == true
            val models = if (replace && "models" in patch) mutableListOf() else base.models.toMutableList()
            val seen = mutableSetOf<String>()
            if (replace && "models" in patch) {
                refs.keys.removeAll { it.startsWith("$sectionKey.models.") }
            }
            patch["models"]?.let { el ->
                val list = el as? JsonArray ?: throw Invalid("$sectionKey.models must be a list")
                for ((idx, item) in list.withIndex()) {
                    val m = item.asObject("$sectionKey.models[]")
                    val id = (m["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: throw Invalid("$sectionKey.models[]: each entry needs its 'id'")
                    if (!seen.add(id)) throw Invalid("$sectionKey.models: '$id' is listed twice")
                    val allowedItem = setOf("id", "enabled", "llm", "scores", "notes")
                    m.keys.firstOrNull { it !in allowedItem }?.let { throw Invalid("$sectionKey.models['$id']: unknown field '$it'") }
                    val existingIdx = if (replace) -1 else models.indexOfFirst { it.id.trim() == id }
                    if (!replace && existingIdx < 0) {
                        throw Invalid("$sectionKey.models: no roster model '$id' (models are added in config/mindcraft.json)")
                    }
                    val targetIdx = if (existingIdx >= 0) existingIdx else idx
                    val current = if (existingIdx >= 0) models[existingIdx] else ModelChoiceConfig(id = id)
                    val at = listOf(sectionKey, "models", targetIdx.toString())
                    val label = "$sectionKey.models['$id']"
                    val scores = m["scores"]?.let { parseScores("$label.scores", it) } ?: current.scores
                    val notes = m["notes"]?.let { text(at + "notes", label, current.notes, it) } ?: current.notes
                    val llmVal = m["llm"]?.let { llm(at + "llm", "$label.llm", current.llm, it.asObject("$label.llm")) } ?: current.llm
                    val updated = current.copy(
                        id = id,
                        enabled = flag(at + "enabled", label, current.enabled, m["enabled"]),
                        scores = scores,
                        notes = notes,
                        llm = llmVal
                    )
                    if (existingIdx >= 0) models[existingIdx] = updated else models.add(updated)
                }
            }
            val criteria = patch["criteria"]?.let { parseCriteria("$sectionKey.criteria", it) }
                ?: base.criteria.ifEmpty { defaultModelCriteria() }
            val defaultSent = patch["defaultTaskModel"] ?: patch["defaultModel"]
            val default = if (defaultSent != null) {
                text(listOf(sectionKey, "defaultTaskModel"), sectionKey, base.defaultTaskModel, defaultSent)
            } else if (replace && base.defaultTaskModel.isNotBlank() && models.none { it.id.trim() == base.defaultTaskModel.trim() }) {
                ""
            } else {
                base.defaultTaskModel
            }
            if (default.isNotBlank() && models.none { it.id.trim() == default.trim() }) {
                throw Invalid("$sectionKey.defaultTaskModel: '$default' is not a roster model id")
            }
            val out = base.copy(
                enabled = flag(listOf(sectionKey, "enabled"), sectionKey, base.enabled, patch["enabled"]),
                defaultTaskModel = default,
                criteria = criteria,
                models = models
            )
            if (out == base) return base
            changed += sectionKey
            return out
        }

        fun parseScores(label: String, el: JsonElement): Map<String, Int> {
            val obj = el.asObject(label)
            val out = LinkedHashMap<String, Int>()
            for ((k, v) in obj) {
                val key = k.trim()
                if (key.isEmpty()) throw Invalid("$label: blank score criterion name")
                val n = (v as? JsonPrimitive)?.takeIf { !it.isString && it.booleanOrNull == null }?.longOrNull
                    ?: throw Invalid("$label.$key must be a whole number")
                if (n !in 0L..100L) throw Invalid("$label.$key: $n is outside 0..100")
                out[key] = n.toInt()
            }
            return out
        }

        fun parseCriteria(label: String, el: JsonElement): List<ModelCriterionConfig> {
            if (el is JsonNull) return defaultModelCriteria()
            val arr = el as? JsonArray ?: throw Invalid("$label must be a list")
            return arr.map { item ->
                val o = item.asObject("$label[]")
                val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val desc = (o["description"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val prio = (o["whenToPrioritize"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                ModelCriterionConfig(name = name, description = desc, whenToPrioritize = prio)
            }.filter { it.name.isNotBlank() }.ifEmpty { defaultModelCriteria() }
        }

        fun decisions(base: DecisionConfig, patch: JsonObject): DecisionConfig {
            patch.keys.firstOrNull { it !in DECISION_KEYS }?.let { throw Invalid("decisions: unknown field '$it'") }
            val p = listOf("decisions")
            fun f(name: String, current: Boolean) = flag(p + name, "decisions", current, patch[name])
            val clearKey = patch["clearApiKey"]?.let { bool("decisions.clearApiKey", it) } == true
            val provider = text(p + "provider", "decisions", base.provider, patch["provider"])
            if (DecisionProvider.find(provider) == null) {
                throw Invalid("decisions.provider: unknown provider '$provider' (use ${DecisionProvider.entries.joinToString { it.id }})")
            }
            val out = base.copy(
                enabled = f("enabled", base.enabled),
                provider = provider,
                model = text(p + "model", "decisions", base.model, patch["model"]),
                url = text(p + "url", "decisions", base.url, patch["url"]).also { checkUrl("decisions.url", it) },
                apiKey = if (clearKey) "".also { refs.remove("decisions.apiKey") }
                    else text(p + "apiKey", "decisions", base.apiKey, patch["apiKey"], secret = true),
                timeoutMs = long(p + "timeoutMs", "decisions", base.timeoutMs, patch["timeoutMs"], DECISION_TIMEOUT_MS),
                minConfidence = double(p + "minConfidence", "decisions", base.minConfidence, patch["minConfidence"], 0.0..1.0),
                minProbability = double(p + "minProbability", "decisions", base.minProbability, patch["minProbability"], 0.5..1.0),
                chatTriage = f("chatTriage", base.chatTriage),
                taskStatus = f("taskStatus", base.taskStatus),
                goalCheck = f("goalCheck", base.goalCheck),
                social = f("social", base.social),
                attachVision = f("attachVision", base.attachVision),
                voiceCheck = f("voiceCheck", base.voiceCheck),
                dataLogAllowed = f("dataLogAllowed", base.dataLogAllowed),
            )
            if (out == base) return base
            if (out.enabled && DecisionProvider.find(out.provider) == DecisionProvider.MINDCRAFT && out.url.isBlank()) {
                throw Invalid("decisions.url: the Mindcraft protocol has no default server; set your endpoint's root URL")
            }
            changed += "decisions"
            return out
        }

        fun voice(base: VoiceConfig, patch: JsonObject): VoiceConfig {
            patch.keys.firstOrNull { it !in VOICE_KEYS }?.let { throw Invalid("voice: unknown field '$it'") }
            val p = listOf("voice")
            fun f(name: String, current: Boolean) = flag(p + name, "voice", current, patch[name])
            val out = base.copy(
                enabled = f("enabled", base.enabled),
                transport = text(p + "transport", "voice", base.transport, patch["transport"]).ifBlank { "auto" },
                listen = choice(p + "listen", "voice", base.listen, patch["listen"], VOICE_LISTEN),
                allow = names(p + "allow", "voice", base.allow, patch["allow"]),
                ignore = names(p + "ignore", "voice", base.ignore, patch["ignore"]),
                maxDistance = double(p + "maxDistance", "voice", base.maxDistance, patch["maxDistance"], VOICE_DISTANCE),
                listenToOther = f("listenToOther", base.listenToOther),
                reply = choice(p + "reply", "voice", base.reply, patch["reply"], VOICE_REPLY),
                replyDistance = double(p + "replyDistance", "voice", base.replyDistance, patch["replyDistance"], VOICE_DISTANCE),
                bargeIn = f("bargeIn", base.bargeIn),
                batchWindowMs = long(p + "batchWindowMs", "voice", base.batchWindowMs, patch["batchWindowMs"], 0L..10_000L),
                stt = patch["stt"]?.let { speech(p + "stt", "voice.stt", base.stt, it.asObject("voice.stt"), tts = false) } ?: base.stt,
                tts = patch["tts"]?.let { speech(p + "tts", "voice.tts", base.tts, it.asObject("voice.tts"), tts = true) } ?: base.tts,
                segmenter = patch["segmenter"]?.let { segmenter(base.segmenter, it.asObject("voice.segmenter")) } ?: base.segmenter,
            )
            if (out == base) return base
            changed += "voice"
            return out
        }

        fun speech(path: List<String>, label: String, base: SpeechEndpoint, patch: JsonObject, tts: Boolean): SpeechEndpoint {
            patch.keys.firstOrNull { it !in SPEECH_KEYS || (it == "voice" && !tts) }?.let { throw Invalid("$label: unknown field '$it'") }
            val clearKey = patch["clearApiKey"]?.let { bool("$label.clearApiKey", it) } == true
            val language = text(path + "language", label, base.language ?: "", patch["language"]).lowercase()
            if (language.isNotEmpty() && !LANGUAGE.matches(language)) {
                throw Invalid("$label.language: '$language' is not a language code like en or tr (or blank to detect it)")
            }
            return base.copy(
                provider = choice(path + "provider", label, base.provider, patch["provider"], SPEECH_PROVIDERS),
                baseUrl = text(path + "baseUrl", label, base.baseUrl, patch["baseUrl"]).ifBlank { SpeechEndpoint().baseUrl }
                    .also { checkUrl("$label.baseUrl", it) },
                model = text(path + "model", label, base.model, patch["model"]),
                apiKey = if (clearKey) "".also { refs.remove(render(path + "apiKey")) }
                    else text(path + "apiKey", label, base.apiKey, patch["apiKey"], secret = true),
                voice = if (tts) text(path + "voice", label, base.voice, patch["voice"]) else base.voice,
                language = language.ifEmpty { null },
                timeoutSeconds = int(path + "timeoutSeconds", label, base.timeoutSeconds, patch["timeoutSeconds"], SPEECH_TIMEOUT_SECONDS),
            )
        }

        fun segmenter(base: SegmenterConfig, patch: JsonObject): SegmenterConfig {
            patch.keys.firstOrNull { it !in SEGMENTER_KEYS }?.let { throw Invalid("voice.segmenter: unknown field '$it'") }
            val p = listOf("voice", "segmenter")
            val l = "voice.segmenter"
            val out = base.copy(
                endSilenceMs = long(p + "endSilenceMs", l, base.endSilenceMs, patch["endSilenceMs"], 100L..5_000L),
                minUtteranceMs = long(p + "minUtteranceMs", l, base.minUtteranceMs, patch["minUtteranceMs"], 0L..5_000L),
                maxUtteranceMs = long(p + "maxUtteranceMs", l, base.maxUtteranceMs, patch["maxUtteranceMs"], 1_000L..60_000L),
                silenceRms = double(p + "silenceRms", l, base.silenceRms, patch["silenceRms"], 0.0..10_000.0),
                voicedRms = double(p + "voicedRms", l, base.voicedRms, patch["voicedRms"], 0.0..20_000.0),
                minVoicedMs = long(p + "minVoicedMs", l, base.minVoicedMs, patch["minVoicedMs"], 0L..5_000L),
            )
            if (out.minUtteranceMs >= out.maxUtteranceMs) throw Invalid("$l: minUtteranceMs must be below maxUtteranceMs")
            return out
        }

        fun behavior(base: BehaviorConfig, patch: JsonObject): BehaviorConfig {
            patch.keys.firstOrNull { it !in BEHAVIOR_KEYS }?.let { throw Invalid("behavior: unknown field '$it'") }
            val p = listOf("behavior")
            fun f(name: String, current: Boolean) = flag(p + name, "behavior", current, patch[name])
            val mode = patch["agentMode"]?.takeUnless { it is JsonNull }?.let { sent ->
                val rawStr = (sent as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                val normalized = if (rawStr != null && !ConfigRefs.isReference(rawStr)) {
                    JsonPrimitive(AgentMode.parse(rawStr)?.wire ?: rawStr)
                } else sent
                val raw = text(p + "agentMode", "behavior", base.agentMode.wire, normalized)
                val parsed = AgentMode.parse(raw)
                    ?: throw Invalid("behavior.agentMode: '$raw' is not one of ${AgentMode.entries.joinToString { it.wire }}")
                // keep ConfigRefs in line with the lowercase wire names so env: refs survive save()
                refs["behavior.agentMode"]?.let { ref ->
                    refs["behavior.agentMode"] = ref.copy(value = JsonPrimitive(parsed.wire))
                }
                parsed
            } ?: base.agentMode
            val proactiveness = patch["proactiveness"]?.takeUnless { it is JsonNull }?.let { sent ->
                val rawStr = (sent as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                val normalized = if (rawStr != null && !ConfigRefs.isReference(rawStr)) {
                    JsonPrimitive(Proactiveness.parse(rawStr)?.wire ?: rawStr)
                } else sent
                val raw = text(p + "proactiveness", "behavior", base.proactiveness.wire, normalized)
                val parsed = Proactiveness.parse(raw)
                    ?: throw Invalid("behavior.proactiveness: '$raw' is not one of ${Proactiveness.entries.joinToString { it.wire }}")
                refs["behavior.proactiveness"]?.let { ref ->
                    refs["behavior.proactiveness"] = ref.copy(value = JsonPrimitive(parsed.wire))
                }
                parsed
            } ?: base.proactiveness
            val playstyle = patch["playstyle"]?.takeUnless { it is JsonNull }?.let { sent ->
                val rawStr = (sent as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                val normalized = if (rawStr != null && !ConfigRefs.isReference(rawStr)) {
                    JsonPrimitive(PlaystylePreference.parse(rawStr)?.wire ?: rawStr)
                } else sent
                val raw = text(p + "playstyle", "behavior", base.playstyle.wire, normalized)
                val parsed = PlaystylePreference.parse(raw)
                    ?: throw Invalid("behavior.playstyle: '$raw' is not one of ${PlaystylePreference.entries.joinToString { it.wire }}")
                refs["behavior.playstyle"]?.let { ref ->
                    refs["behavior.playstyle"] = ref.copy(value = JsonPrimitive(parsed.wire))
                }
                parsed
            } ?: base.playstyle
            val out = base.copy(
                agentMode = mode,
                proactiveness = proactiveness,
                playstyle = playstyle,
                fastMacros = f("fastMacros", base.fastMacros),
                socialFrontEnd = f("socialFrontEnd", base.socialFrontEnd),
                autonomousDrives = f("autonomousDrives", base.autonomousDrives),
                reflectorEnabled = f("reflectorEnabled", base.reflectorEnabled),
                rpRewrite = f("rpRewrite", base.rpRewrite),
                autoEscalateTaskModel = f("autoEscalateTaskModel", base.autoEscalateTaskModel),
            )
            if (out == base) return base
            changed += "behavior"
            return out
        }

        fun choice(path: List<String>, label: String, current: String, sent: JsonElement?, allowed: Set<String>): String {
            val v = text(path, label, current, sent)
            if (v !in allowed) throw Invalid("$label.${path.last()}: '$v' is not one of ${allowed.joinToString()}")
            return v
        }

        fun names(path: List<String>, label: String, current: List<String>, sent: JsonElement?): List<String> {
            if (sent == null || sent is JsonNull) return current
            val list = sent as? JsonArray ?: throw Invalid("$label.${path.last()} must be a list of names")
            val out = list.map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() ?: throw Invalid("$label.${path.last()}: names must be text")
            }.filter { it.isNotEmpty() }.distinct()
            out.firstOrNull { !Regex("[A-Za-z0-9_]{1,16}").matches(it) }?.let { throw Invalid("$label.${path.last()}: '$it' is not a player name") }
            if (out != current) refs.remove(render(path))
            return out
        }

        fun text(path: List<String>, label: String, current: String, sent: JsonElement?, secret: Boolean = false): String {
            val key = render(path)
            if (sent == null || sent is JsonNull) return current
            val s = (sent as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?: throw Invalid("$label.${path.last()} must be text")
            if (s.length > 4096 || s.any { it < ' ' }) throw Invalid("$label.${path.last()}: not a single line of text")
            if (secret && (s == MASK || s.isEmpty())) return current
            if (s == current || s == refs[key]?.raw) return current
            if (!ConfigRefs.isReference(s)) {
                refs.remove(key)
                return s
            }
            val resolved = ConfigRefs.resolve(JsonPrimitive(s), String.serializer().descriptor, env, readFile)
            val ref = resolved.refs.entries[""] ?: throw Invalid("$label.${path.last()}: could not read '$s'")
            ref.missing?.let { throw Invalid("$label.${path.last()}: $it") }
            refs[key] = ConfigRefs.Ref(path, s, ref.value)
            return (ref.value as JsonPrimitive).content
        }

        fun int(path: List<String>, label: String, current: Int, sent: JsonElement?, range: IntRange): Int =
            long(path, label, current.toLong(), sent, range.first.toLong()..range.last.toLong()).toInt()

        fun long(path: List<String>, label: String, current: Long, sent: JsonElement?, range: LongRange): Long {
            val n = number(label, path, sent) ?: return current
            val v = n.longOrNull ?: throw Invalid("$label.${path.last()} must be a whole number")
            if (v !in range) throw Invalid("$label.${path.last()}: $v is outside ${range.first}..${range.last}")
            if (v != current) refs.remove(render(path))
            return v
        }

        fun double(path: List<String>, label: String, current: Double, sent: JsonElement?, range: ClosedFloatingPointRange<Double>): Double {
            val n = number(label, path, sent) ?: return current
            val v = n.doubleOrNull?.takeIf { it.isFinite() } ?: throw Invalid("$label.${path.last()} must be a number")
            if (v !in range) throw Invalid("$label.${path.last()}: $v is outside ${range.start}..${range.endInclusive}")
            if (v != current) refs.remove(render(path))
            return v
        }

        fun number(label: String, path: List<String>, sent: JsonElement?): JsonPrimitive? {
            if (sent == null || sent is JsonNull) return null
            return (sent as? JsonPrimitive)?.takeIf { !it.isString && it.booleanOrNull == null }
                ?: throw Invalid("$label.${path.last()} must be a number")
        }

        fun flag(path: List<String>, label: String, current: Boolean, sent: JsonElement?): Boolean {
            if (sent == null || sent is JsonNull) return current
            val v = bool("$label.${path.last()}", sent)
            if (v != current) refs.remove(render(path))
            return v
        }

        fun bool(label: String, el: JsonElement): Boolean =
            (el as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw Invalid("$label must be true or false")

        fun checkUrl(label: String, url: String) {
            if (url.isBlank()) return
            val uri = runCatching { URI(url) }.getOrNull()
            if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
                throw Invalid("$label: '$url' is not an http(s) URL")
            }
        }

        fun render(path: List<String>) = ConfigRefs.render(path)
    }

    private fun JsonElement.asObject(label: String): JsonObject = this as? JsonObject ?: throw Invalid("$label must be an object")
}
