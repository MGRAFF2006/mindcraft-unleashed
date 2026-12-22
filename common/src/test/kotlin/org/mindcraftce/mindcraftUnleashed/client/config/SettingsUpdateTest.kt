package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs

class SettingsUpdateTest {
    private val env = mapOf("KEY" to "sk-secret-123", "MODEL" to "big-model", "OTHER_KEY" to "sk-other-456")

    private val json = """{
        "llm": {"provider": "openrouter", "model": "env:MODEL", "apiKey": "env:KEY", "budget": {"usdPerDay": 2.0}},
        "taskLlm": {"provider": "openrouter", "model": "small-model", "apiKey": "env:KEY"},
        "modelSelection": {"enabled": true, "defaultTaskModel": "fast", "models": [
            {"id": "fast", "llm": {"provider": "groq", "model": "llama", "apiKey": "env:OTHER_KEY"}},
            {"id": "smart", "llm": {"provider": "openrouter", "model": "big"}}
        ]},
        "decisions": {"enabled": false, "provider": "openrouter", "apiKey": "env:KEY"},
        "voice": {"enabled": true, "stt": {"baseUrl": "https://speech.example/v1", "model": "whisper", "apiKey": "env:OTHER_KEY"},
            "tts": {"baseUrl": "https://speech.example/v1", "model": "tts-1", "voice": "alloy"}},
        "api": {"enabled": true, "authKey": "hunter2"}
    }"""

    private fun load() = ConfigRefs.decode(MindcraftConfig.serializer(), json, env::get) { null }

    private fun apply(body: String): SettingsUpdate.Result {
        val (config, refs) = load()
        return SettingsUpdate.apply(config, refs, FileJson.parseToJsonElement(body).jsonObject, env::get) { null }
    }

    private fun saved(r: SettingsUpdate.Result): JsonObject =
        FileJson.parseToJsonElement(ConfigRefs.encode(MindcraftConfig.serializer(), r.config, r.refs)).jsonObject

    private fun JsonObject.at(vararg path: String): String? =
        path.fold<String, JsonElement?>(this) { node, seg ->
            when (node) {
                is JsonObject -> node[seg]
                is JsonArray -> node.getOrNull(seg.toInt())
                else -> null
            }
        }?.jsonPrimitive?.content

    private fun invalid(body: String): String = assertThrows<SettingsUpdate.Invalid> { apply(body) }.message!!

    @Test
    fun changingOneRolePreservesOthersAndRefs() {
        val r = apply("""{"roles": {"task": {"model": "new-task-model", "apiKey": "***"}}}""")
        assertEquals(setOf("task"), r.changed)
        assertEquals("new-task-model", r.config.taskLlm!!.model)
        assertEquals("sk-secret-123", r.config.taskLlm!!.apiKey)
        val file = saved(r)
        assertEquals("new-task-model", file.at("taskLlm", "model"))
        assertEquals("env:KEY", file.at("taskLlm", "apiKey"))
        assertEquals("env:MODEL", file.at("llm", "model"))
        assertEquals("env:KEY", file.at("llm", "apiKey"))
        assertEquals("env:OTHER_KEY", file.at("modelSelection", "models", "0", "llm", "apiKey"))
        assertFalse(file.toString().contains("sk-secret-123"))
        assertFalse(file.toString().contains("sk-other-456"))
    }

    @Test
    fun unchangedResolvedOrRawRefPreserved() {
        for (model in listOf("big-model", "env:MODEL")) {
            val r = apply("""{"roles": {"brain": {"model": "$model", "provider": "openrouter", "temperature": 0.7}}}""")
            assertTrue(r.changed.isEmpty(), model)
            assertEquals("big-model", r.config.llm.model)
            assertEquals("env:MODEL", saved(r).at("llm", "model"))
        }
    }

    @Test
    fun typedValueReplacesRefAndNewRefResolves() {
        val typed = apply("""{"roles": {"brain": {"model": "typed-model"}}}""")
        assertEquals("typed-model", saved(typed).at("llm", "model"))
        assertNull(typed.refs.raw("llm.model"))

        val ref = apply("""{"roles": {"brain": {"apiKey": "env:OTHER_KEY"}}}""")
        assertEquals("sk-other-456", ref.config.llm.apiKey)
        assertEquals("env:OTHER_KEY", saved(ref).at("llm", "apiKey"))
        assertTrue(invalid("""{"roles": {"brain": {"apiKey": "env:NOT_SET"}}}""").contains("NOT_SET is not set"))
    }

    @Test
    fun maskedOrBlankSecretsUnchangedUntilCleared() {
        for (key in listOf("***", "")) {
            val r = apply("""{"roles": {"brain": {"apiKey": "$key"}}}""")
            assertEquals("sk-secret-123", r.config.llm.apiKey)
            assertEquals("env:KEY", saved(r).at("llm", "apiKey"))
        }
        val cleared = apply("""{"roles": {"brain": {"clearApiKey": true}}}""")
        assertEquals("", cleared.config.llm.apiKey)
        assertEquals("", saved(cleared).at("llm", "apiKey"))
        val replaced = apply("""{"roles": {"brain": {"apiKey": "sk-typed"}}}""")
        assertEquals("sk-typed", replaced.config.llm.apiKey)
    }

    @Test
    fun viewMasksSecretsAndShowsRefSources() {
        val (config, refs) = load()
        val view = SettingsUpdate.view(config, refs, env::get).toString()
        for (secret in listOf("sk-secret-123", "sk-other-456", "hunter2")) {
            assertFalse(view.contains(secret), secret)
        }
        val v = SettingsUpdate.view(config, refs, env::get)
        assertEquals("***", v.at("roles", "brain", "apiKey"))
        assertEquals("env:KEY", v.at("refs", "llm.apiKey"))
        assertEquals("env:MODEL", v.at("refs", "llm.model"))
        assertEquals("false", v.at("roles", "task", "inherit"))
        assertEquals("true", v.at("roles", "rp", "inherit"))
        assertEquals("env:KEY", ConfigRefs.sourceOf("env:KEY:-sk-inline-default"))
    }

    @Test
    fun roleInheritanceToggle() {
        val back = apply("""{"roles": {"task": {"inherit": true}}}""")
        assertNull(back.config.taskLlm)
        assertEquals(setOf("task"), back.changed)
        assertTrue(back.refs.entries.keys.none { it.startsWith("taskLlm.") })

        val own = apply("""{"roles": {"rp": {"inherit": false, "model": "rp-model", "temperature": 1.1}}}""")
        val rp = own.config.rpLlm!!
        assertEquals("rp-model", rp.model)
        assertEquals(1.1, rp.temperature)
        assertEquals("sk-secret-123", rp.apiKey)
        assertNull(rp.budget)
        assertEquals(2.0, own.config.llm.budget?.usdPerDay)
        assertEquals("env:KEY", saved(own).at("rpLlm", "apiKey"))
        assertEquals(setOf("rp"), own.changed)
    }

    @Test
    fun rolesUpdateIndependently() {
        val (config, refs) = load()
        val body = FileJson.parseToJsonElement(
            """{"roles": {"brain": {"maxTokens": 4096}, "rp": {"inherit": false, "model": "voice"}}}""",
        ).jsonObject
        val r = SettingsUpdate.apply(config, refs, body, env::get) { null }
        assertEquals(setOf("brain", "rp"), r.changed)
        assertEquals(4096, r.config.llm.maxTokens)
        assertEquals(config.taskLlm, r.config.taskLlm)
        assertEquals(8192, r.config.taskLlm!!.maxTokens)
        assertEquals(4096, r.config.rpLlm!!.maxTokens)
        assertEquals(8192, config.llm.maxTokens)
    }

    @Test
    fun invalidValuesRejectedWithFieldPath() {
        assertTrue(invalid("""{"roles": {"brain": {"provider": "nope"}}}""").contains("unknown provider 'nope'"))
        assertTrue(invalid("""{"roles": {"brain": {"baseUrl": "localhost:1234"}}}""").contains("roles.brain.baseUrl"))
        assertTrue(invalid("""{"roles": {"brain": {"baseUrl": "ftp://x/v1"}}}""").contains("not an http(s) URL"))
        assertTrue(invalid("""{"roles": {"task": {"maxTokens": 10}}}""").contains("outside 256..200000"))
        assertTrue(invalid("""{"roles": {"task": {"maxTokens": "4096"}}}""").contains("must be a number"))
        assertTrue(invalid("""{"roles": {"rp": {"temperature": 3.5}}}""").contains("roles.rp.temperature"))
        assertTrue(invalid("""{"roles": {"brain": {"model": ""}}}""").contains("model is required"))
        assertTrue(invalid("""{"roles": {"brain": {"reasoningEffort": "extreme"}}}""").contains("reasoningEffort"))
        assertTrue(invalid("""{"roles": {"brain": {"inherit": true}}}""").contains("roles.brain"))
        assertTrue(invalid("""{"roles": {"boss": {}}}""").contains("unknown role 'boss'"))
        assertTrue(invalid("""{"roles": {"brain": {"modle": "x"}}}""").contains("unknown field 'modle'"))
        assertTrue(invalid("""{"api": {"authKey": "x"}}""").contains("auth key"))
        assertTrue(invalid("""{"decisions": {"provider": "acme"}}""").contains("decisions.provider"))
        assertTrue(invalid("""{"decisions": {"minProbability": 0.2}}""").contains("decisions.minProbability"))
        assertTrue(invalid("""{"modelSelection": {"defaultTaskModel": "ghost"}}""").contains("ghost"))
        assertTrue(invalid("""{"modelSelection": {"models": [{"id": "ghost", "enabled": false}]}}""").contains("no roster model 'ghost'"))
        assertEquals(
            "my-proxy",
            apply("""{"roles": {"brain": {"provider": "my-proxy", "baseUrl": "http://10.0.0.2:4000/v1"}}}""").config.llm.provider,
        )
    }

    @Test
    fun rosterAndDecisionEdits() {
        val r = apply("""{
            "modelSelection": {"defaultTaskModel": "smart", "models": [{"id": "fast", "enabled": false, "llm": {"model": "llama-2", "apiKey": "***"}}]},
            "decisions": {"enabled": true, "model": "jev-x", "timeoutMs": 3000, "apiKey": "***"}
        }""")
        assertEquals(setOf("modelSelection", "decisions"), r.changed)
        val fast = r.config.modelSelection.models[0]
        assertFalse(fast.enabled)
        assertEquals("llama-2", fast.llm.model)
        assertEquals("smart", r.config.modelSelection.defaultTaskModel)
        assertTrue(r.config.decisions.enabled)
        assertEquals(3000, r.config.decisions.timeoutMs)
        val file = saved(r)
        assertEquals("env:KEY", file.at("decisions", "apiKey"))
        assertFalse(file.toString().contains("sk-other-456"))
        assertEquals("hunter2", file.at("api", "authKey"))
    }

    @Test
    fun rejoiningWithEditedSettingsPreservesTheNewReference(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        val (config, refs) = load()
        config.references = refs
        config.applySettings(apply("""{"roles": {"brain": {"apiKey": "env:OTHER_KEY"}}}"""))
        // Another agent reuses the same client config and saves a behavior change.
        config.behavior = config.behavior.copy(brainEnabled = !config.behavior.brainEnabled)
        config.save(dir)
        val text = java.nio.file.Files.readString(MindcraftConfig.configFile(dir))
        assertEquals("env:OTHER_KEY", FileJson.parseToJsonElement(text).jsonObject.at("llm", "apiKey"))
        assertFalse(text.contains(env.getValue("OTHER_KEY")))
        assertFalse(text.contains(env.getValue("KEY")))
    }

    @Test
    fun savedConfigReloadsWithRefs() {
        val r = apply("""{"roles": {"task": {"model": "new-task-model"}, "rp": {"inherit": false, "maxTokens": 4096}}}""")
        val text = ConfigRefs.encode(MindcraftConfig.serializer(), r.config, r.refs)
        val (loaded, refs) = ConfigRefs.decode(MindcraftConfig.serializer(), text, env::get) { null }
        assertEquals("new-task-model", loaded.taskLlm!!.model)
        assertEquals(4096, loaded.rpLlm!!.maxTokens)
        assertEquals("sk-secret-123", loaded.rpLlm!!.apiKey)
        assertEquals("big-model", loaded.llm.model)
        assertEquals("env:KEY", refs.raw("rpLlm.apiKey"))
        assertEquals("env:MODEL", refs.raw("llm.model"))
        assertEquals("hunter2", loaded.api.authKey)
    }

    @Test
    fun emptyEditChangesNothing() {
        val (config, refs) = load()
        val r = SettingsUpdate.apply(config, refs, JsonObject(mapOf("roles" to JsonObject(emptyMap()))), env::get) { null }
        assertTrue(r.changed.isEmpty())
        assertSame(config.llm, r.config.llm)
        assertSame(config.decisions, r.config.decisions)
        assertEquals("env:KEY", saved(r).at("llm", "apiKey"))
    }

    @Test
    fun voiceEditsPreserveKeyRefAndValidate() {
        val r = apply("""{"voice": {"reply": "voice", "replyDistance": 12, "allow": ["Alice", " Bob ", ""], "listen": "allow",
            "stt": {"model": "turbo", "language": "EN", "apiKey": "***"}, "tts": {"voice": "nova", "clearApiKey": true},
            "segmenter": {"endSilenceMs": 900}}, "decisions": {"voiceCheck": false}}""")
        assertEquals(setOf("voice", "decisions"), r.changed)
        val v = r.config.voice
        assertEquals("voice", v.reply)
        assertEquals(12.0, v.replyDistance)
        assertEquals(listOf("Alice", "Bob"), v.allow)
        assertEquals("turbo", v.stt.model)
        assertEquals("en", v.stt.language)
        assertEquals("sk-other-456", v.stt.apiKey)
        assertEquals("nova", v.tts.voice)
        assertEquals(900L, v.segmenter.endSilenceMs)
        assertFalse(r.config.decisions.voiceCheck)
        assertEquals("env:OTHER_KEY", saved(r).at("voice", "stt", "apiKey"))
        val (config, refs) = load()
        val view = SettingsUpdate.view(config, refs, env::get)
        assertEquals("***", view["voice"]!!.jsonObject.at("stt", "apiKey"))
        assertFalse(view.toString().contains("sk-other-456"))

        assertTrue(invalid("""{"voice": {"reply": "shout"}}""").contains("voice.reply"))
        assertTrue(invalid("""{"voice": {"stt": {"voice": "nova"}}}""").contains("voice.stt: unknown field 'voice'"))
        assertTrue(invalid("""{"voice": {"tts": {"language": "english please"}}}""").contains("voice.tts.language"))
        assertTrue(invalid("""{"voice": {"allow": ["not a name!"]}}""").contains("voice.allow"))
        assertTrue(invalid("""{"voice": {"segmenter": {"minUtteranceMs": 5000, "maxUtteranceMs": 2000}}}""").contains("minUtteranceMs"))
    }

    @Test
    fun replaceModeUpdatesBrainTaskAndRpRostersLive() {
        val r = apply("""{
            "brainModelSelection": {
                "enabled": true,
                "replace": true,
                "defaultTaskModel": "lite",
                "models": [
                    {"id": "lite", "enabled": true, "notes": "Routine check-ins", "scores": {"cost": 9, "speed": 9, "intelligence": 5},
                     "llm": {"provider": "openai", "baseUrl": "http://127.0.0.1:41234/v1", "model": "andy-brain:lite", "apiKey": "seat-tok", "nativeToolCalls": true}},
                    {"id": "pro", "enabled": true, "notes": "Hard planning", "scores": {"cost": 2, "speed": 5, "intelligence": 10, "knowledge": 10},
                     "llm": {"provider": "openai", "baseUrl": "http://127.0.0.1:41234/v1", "model": "andy-brain:pro", "apiKey": "seat-tok", "supportsVision": true}}
                ]
            },
            "rpModelSelection": {
                "enabled": true,
                "replace": true,
                "defaultModel": "quick",
                "models": [
                    {"id": "quick", "scores": {"cost": 9, "speed": 9, "creativity": 7}, "llm": {"provider": "openai", "baseUrl": "http://127.0.0.1:41234/v1", "model": "andy-rp:quick"}},
                    {"id": "deep", "scores": {"cost": 4, "speed": 5, "intelligence": 9, "creativity": 9}, "llm": {"provider": "openai", "baseUrl": "http://127.0.0.1:41234/v1", "model": "andy-rp:deep"}}
                ]
            }
        }""")
        assertEquals(setOf("brainModelSelection", "rpModelSelection"), r.changed)
        assertTrue(r.config.brainModelSelection.enabled)
        assertEquals("lite", r.config.brainModelSelection.defaultTaskModel)
        assertEquals(2, r.config.brainModelSelection.models.size)
        assertEquals(9, r.config.brainModelSelection.models[0].scores["cost"])
        assertTrue(r.config.brainModelSelection.models[1].llm.supportsVision)
        assertEquals("quick", r.config.rpModelSelection.defaultTaskModel)
        assertEquals(2, r.config.rpModelSelection.models.size)
    }
}
