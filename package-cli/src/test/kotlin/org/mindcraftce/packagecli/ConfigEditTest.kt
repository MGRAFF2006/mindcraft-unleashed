package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.packagecli.BotConfig.at
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ConfigSchemaTest {
    private val root = Path.of(System.getProperty("repo.root"))
    private val cfgDirs = listOf("common/src/main/kotlin/org/mindcraftce/mindcraftUnleashed/client/config",
        "core/src/main/kotlin/org/mindcraftce/mindcraftUnleashed/core/config").map(root::resolve)

    private fun fieldsOf(file: String, cls: String): Set<String> {
        val text = cfgDirs.map { it.resolve(file) }.first { it.toFile().exists() }.readText()
        val body = text.substring(text.indexOf("data class $cls(")).substringBefore("\n)")
        return Regex("""\b(?:val|var) (\w+)\s*:""").findAll(body).map { it.groupValues[1] }.toSet()
    }

    private fun schema(prefix: String): Set<String> = ConfigSchema.FIELDS.keys
        .filter { it.startsWith("$prefix.") }.map { it.removePrefix("$prefix.") }.filter { '.' !in it }.toSet()

    private fun same(expected: Set<String>, prefix: String) = assertEquals(expected.sorted(), schema(prefix).sorted(), prefix)

    @Test
    fun schemaMatchesModConfigFields() {
        same(fieldsOf("ServerConfig.kt", "ServerConfig"), "server")
        same(fieldsOf("LlmConfig.kt", "LlmConfig") - setOf("budget", "pricing"), "llm")
        same(fieldsOf("LlmConfig.kt", "LlmConfig") - setOf("budget", "pricing", "record", "replay"), "taskLlm")
        same(fieldsOf("LlmConfig.kt", "LlmBudget"), "llm.budget")
        same(fieldsOf("LlmConfig.kt", "LlmPricing"), "llm.pricing")
        same(fieldsOf("DecisionConfig.kt", "DecisionConfig"), "decisions")
        same(fieldsOf("VoiceConfig.kt", "VoiceConfig") - setOf("stt", "tts", "segmenter"), "voice")
        same(fieldsOf("VoiceConfig.kt", "SpeechEndpoint"), "voice.tts")
        same(fieldsOf("VoiceConfig.kt", "SpeechEndpoint") - "voice", "voice.stt")
        same(fieldsOf("VoiceConfig.kt", "SegmenterConfig"), "voice.segmenter")
        same(fieldsOf("VisionConfig.kt", "VisionConfig"), "vision")
        same(fieldsOf("BehaviorConfig.kt", "BehaviorConfig"), "behavior")
        same(fieldsOf("ApiConfig.kt", "ApiConfig"), "api")
        same(fieldsOf("ModelSelectionConfig.kt", "ModelSelectionConfig"), "modelSelection")
        same(fieldsOf("UnsafeConfig.kt", "HttpAccessConfig"), "unsafe.http")
        same(fieldsOf("UnsafeConfig.kt", "WebSearchConfig"), "unsafe.webSearch")
        same(fieldsOf("UnsafeConfig.kt", "WorkspaceConfig"), "unsafe.workspace")
        same(fieldsOf("PackDevConfig.kt", "PackDevConfig"), "packDev")
        same(fieldsOf("KnowledgeConfig.kt", "KnowledgeConfig"), "knowledge")
        same(fieldsOf("ResearchConfig.kt", "ResearchConfig") - "deep", "research")
        same(fieldsOf("ResearchConfig.kt", "DeepResearchConfig"), "research.deep")
    }

    @Test
    fun acpAgentsUseCurrentPackages() {
        assertEquals("npm i -g @agentclientprotocol/claude-agent-acp", ConfigSchema.provider("claude-code")!!.install)
        assertEquals("npm i -g @agentclientprotocol/codex-acp", ConfigSchema.provider("codex")!!.install)
        assertEquals("registry:antigravity-acp", ConfigSchema.provider("antigravity")!!.install)
        assertEquals(null, ConfigSchema.provider("gemini-cli"))
        assertTrue(ConfigSchema.PROVIDERS.none { "@zed-industries" in it.install })
    }

    @Test
    fun providersMatchCoreCatalog() {
        val text = root.resolve("core/src/main/kotlin/org/mindcraftce/mindcraftUnleashed/core/llm/LlmProviders.kt").readText()
        val ids = Regex("""Provider\("([\w-]+)"""").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(ids, ConfigSchema.PROVIDERS.map { it.id })
        for (m in Regex("""Provider\("([\w-]+)".*?defaultAcpCommand = "([^"]+)"""", RegexOption.DOT_MATCHES_ALL).findAll(text)) {
            assertEquals(m.groupValues[2], ConfigSchema.provider(m.groupValues[1])!!.acpCommand.takeIf { it.isNotEmpty() } ?: m.groupValues[2])
        }
        assertEquals("claude-code", ConfigSchema.provider("Claude Code")!!.id)
    }

    @Test
    fun validatesTypesRangesAndReferences() {
        val port = ConfigSchema.FIELDS["server.port"]!!
        assertNull(ConfigSchema.problem(port, JsonPrimitive(25570)))
        assertNull(ConfigSchema.problem(port, JsonPrimitive("env:MC_SERVER_PORT:-25565")))
        assertTrue(ConfigSchema.problem(port, JsonPrimitive(70000))!!.contains("outside"))
        assertTrue(ConfigSchema.problem(port, JsonPrimitive("25570"))!!.contains("whole number"))
        assertTrue(ConfigSchema.problem(ConfigSchema.FIELDS["voice.reply"]!!, JsonPrimitive("shout"))!!.contains("not one of"))
        assertNull(ConfigSchema.problem(ConfigSchema.FIELDS["llm.provider"]!!, JsonPrimitive("my-own-endpoint")))
        assertTrue(ConfigSchema.problem(ConfigSchema.FIELDS["behavior.autoEat"]!!, JsonPrimitive("yes"))!!.contains("true or false"))
    }
}

class ConfigEditTest {
    @TempDir lateinit var tmp: Path

    private fun bot(config: String = DEFAULT): Pair<Layout, BotDir> {
        val layout = Layout(tmp.resolve("pkg"))
        layout.defaults.resolve("profiles").createDirectories()
        layout.defaults.resolve("profiles/default.json").writeText("""{"name": "Bot", "chattiness": "normal"}""")
        val b = layout.bot("bob")
        b.config.parent.createDirectories()
        b.config.writeText(config)
        b.meta.writeText(PkgJson.encodeToString(BotMeta.serializer(), BotMeta("bob", "fabric", "3G")))
        return layout to b
    }

    private fun edit(layout: Layout, b: BotDir, body: String) = ConfigEdit(layout, b).apply(PkgJson.parseToJsonElement(body).jsonObject)

    private fun config(b: BotDir) = PkgJson.parseToJsonElement(b.config.readText()).jsonObject

    @Test
    fun updatesEnvBackedSettingsInBotEnv() {
        val (layout, b) = bot()
        edit(layout, b, """{"set": {"llm.model": "anthropic/claude-x", "server.port": 25570, "behavior.autoEat": false}}""")
        assertEquals("env:LLM_MODEL:-openai/gpt-6-luna", config(b).at("llm.model")!!.jsonPrimitive.content)
        assertEquals("anthropic/claude-x", DotEnv.read(b.env)["LLM_MODEL"])
        assertEquals("25570", DotEnv.read(b.env)["MC_SERVER_PORT"])
        assertEquals("false", config(b).at("behavior.autoEat")!!.jsonPrimitive.content)
        val view = ConfigEdit(layout, b).view()["fields"]!!.jsonObject
        assertEquals("anthropic/claude-x", view["llm.model"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("bot", view["llm.model"]!!.jsonObject["from"]!!.jsonPrimitive.content)
        assertEquals("default", view["vision.resolution"]!!.jsonObject["source"]!!.jsonPrimitive.content)

        edit(layout, b, """{"set": {"llm.model": null, "behavior.autoEat": null}}""")
        assertNull(DotEnv.read(b.env)["LLM_MODEL"])
        assertNull(config(b).at("behavior.autoEat"))
    }

    @Test
    fun writesSecretsToDotEnvAndMasksReads() {
        val (layout, b) = bot()
        edit(layout, b, """{"set": {"voice.enabled": true, "voice.tts.model": "tts-1"}, "secrets": {"voice.tts.apiKey": "sk-voice-1234567890abcdef"}}""")
        assertEquals("env:VOICE_TTS_API_KEY", config(b).at("voice.tts.apiKey")!!.jsonPrimitive.content)
        assertEquals("sk-voice-1234567890abcdef", DotEnv.read(b.env)["VOICE_TTS_API_KEY"])
        if (!Platform.current().windows) assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(b.env)))

        edit(layout, b, """{"set": {"rpLlm": {"provider": "groq", "model": "llama"}}, "secrets": {"rpLlm.apiKey": "gsk-123456789"}, "secretScope": "package"}""")
        assertEquals("env:GROQ_API_KEY", config(b).at("rpLlm.apiKey")!!.jsonPrimitive.content)
        assertEquals("gsk-123456789", DotEnv.read(layout.envFile)["GROQ_API_KEY"])

        val view = ConfigEdit(layout, b).view().toString()
        assertFalse(view.contains("sk-voice-1234567890abcdef"))
        assertFalse(view.contains("gsk-123456789"))
        assertTrue(ConfigEdit(layout, b).view()["fields"]!!.jsonObject["voice.tts.apiKey"]!!.jsonObject["set"]!!.jsonPrimitive.content.toBoolean())

        edit(layout, b, """{"secrets": {"voice.tts.apiKey": null}}""")
        assertNull(DotEnv.read(b.env)["VOICE_TTS_API_KEY"])
        assertThrows<UsageException> { edit(layout, b, """{"set": {"voice.tts.apiKey": "sk-plain"}}""") }
    }

    @Test
    fun detachesAndReinheritsRoleFromBrain() {
        val (layout, b) = bot()
        edit(layout, b, """{"set": {"taskLlm.model": "small"}}""")
        val task = config(b)["taskLlm"]!!.jsonObject
        assertEquals("openrouter", task["provider"]!!.jsonPrimitive.content)
        assertEquals("env:OPENROUTER_API_KEY", task["apiKey"]!!.jsonPrimitive.content)
        assertEquals("small", task["model"]!!.jsonPrimitive.content)
        assertNull(task["budget"])
        assertNull(DotEnv.read(b.env)["LLM_MODEL"])
        edit(layout, b, """{"secrets": {"taskLlm.apiKey": "sk-or-task-123"}}""")
        assertEquals("env:TASKLLM_API_KEY", config(b).at("taskLlm.apiKey")!!.jsonPrimitive.content)
        assertEquals("env:OPENROUTER_API_KEY", config(b).at("llm.apiKey")!!.jsonPrimitive.content)
        edit(layout, b, """{"set": {"taskLlm": null}}""")
        assertNull(config(b)["taskLlm"])
    }

    @Test
    fun detachKeepsEnvVarForOtherSettings() {
        val (layout, b) = bot()
        b.env.writeText("OPENROUTER_API_KEY=sk-or-v1-123\n")
        edit(layout, b, """{"set": {"llm.provider": "codex"}, "detach": ["llm.apiKey"]}""")
        assertNull(config(b).at("llm.apiKey"))
        assertEquals("sk-or-v1-123", DotEnv.read(b.env)["OPENROUTER_API_KEY"])
        assertThrows<UsageException> { edit(layout, b, """{"detach": ["llm.model"]}""") }
    }

    @Test
    fun rawEditPreservesMaskedSecretsAndValidates() {
        val (layout, b) = bot(DEFAULT.replace("\"authKey\": \"env:MINDCRAFT_API_KEY\"", "\"authKey\": \"hunter2-literal\""))
        val raw = ConfigEdit(layout, b).view()["raw"]!!.jsonObject
        assertEquals("***", raw.at("api.authKey")!!.jsonPrimitive.content)
        val edited = with(BotConfig) { raw.set("vision.enabled", JsonPrimitive(true)) }
        edit(layout, b, """{"raw": $edited}""")
        assertEquals("hunter2-literal", config(b).at("api.authKey")!!.jsonPrimitive.content)
        assertEquals("true", config(b).at("vision.enabled")!!.jsonPrimitive.content)
        val bad = with(BotConfig) { raw.set("vision.resolution", JsonPrimitive("4k")) }
        assertThrows<UsageException> { edit(layout, b, """{"raw": $bad}""") }
        assertThrows<PackageException> { edit(layout, b, """{"set": {"api.bindAddress": "0.0.0.0"}, "secrets": {"api.authKey": null}}""") }
    }

    @Test
    fun listsAndValidatesProfiles() {
        val (layout, b) = bot()
        val e = ConfigEdit(layout, b)
        assertEquals(listOf("default"), e.profiles())
        e.saveProfile("pirate", PkgJson.parseToJsonElement("""{"name": "Bob", "personality": "Arr.", "chattiness": "chatty", "examples": ["Ahoy"]}""").jsonObject)
        assertEquals(listOf("default", "pirate"), e.profiles())
        assertEquals("Arr.", e.profile("pirate")["personality"]!!.jsonPrimitive.content)
        assertEquals(1, e.profile("pirate")["examples"]!!.jsonArray.size)
        assertThrows<UsageException> { e.saveProfile("pirate", JsonObject(mapOf("chattiness" to JsonPrimitive("loud")))) }
        assertThrows<UsageException> { e.saveProfile("../x", JsonObject(emptyMap())) }
    }

    companion object {
        val DEFAULT = Path.of(System.getProperty("repo.root"), "package-cli/src/package/defaults/mindcraft.json").readText()
    }
}

class ChecksTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun reportsMissingAcpAgentKeyAndUnreachableServer() {
        val layout = Layout(tmp.resolve("pkg"))
        writeAtomically(layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(),
            Manifest.build(layout.pack.also { it.createDirectories() }, "1.0", "26.3", "26.3", mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods")))))
        layout.saveState(PackageState(javaHome = tmp.toString(), installed = mapOf("fabric" to "fabric 26.3")))
        val b = layout.bot("bob")
        b.config.parent.createDirectories()
        b.meta.writeText(PkgJson.encodeToString(BotMeta.serializer(), BotMeta("bob", "fabric", "3G", account = "Steve")))
        val bin = tmp.resolve("bin").createDirectories()
        b.env.writeText("PATH=$bin\n")
        b.config.writeText("""{"llm": {"provider": "claude-code"}, "taskLlm": {"provider": "openrouter", "model": "x", "apiKey": "env:OPENROUTER_API_KEY"},
            "server": {"address": "example.invalid", "port": 25565}, "api": {"enabled": false}}""")
        var tcp = false
        var node: Int? = 20
        val checks = Checks(layout, probeHttp = { false }, probeTcp = { _, _ -> tcp }, nodeVersion = { node }, signedIn = { _, _ -> false })
        fun find(id: String) = checks.bot(b).first { it.id == id }

        assertEquals(Checks.Level.ERROR, find("llm:acp").level)
        assertEquals("install:claude-code", find("llm:acp").action)
        assertEquals(Checks.Level.WARN, find("llm:native").level)
        assertEquals(Checks.Level.ERROR, find("taskLlm:key").level)
        b.config.writeText("""{"llm": {"provider": "codex", "nativeToolCalls": false, "apiKey": "env:OPENROUTER_API_KEY"},
            "server": {"address": "example.invalid", "port": 25565}, "api": {"enabled": false}}""")
        assertEquals("Brain: the API key comes from OPENROUTER_API_KEY, another provider's key", find("llm:foreignkey").title)
        b.config.writeText("""{"llm": {"provider": "claude-code"}, "taskLlm": {"provider": "openrouter", "model": "x", "apiKey": "env:OPENROUTER_API_KEY"},
            "server": {"address": "example.invalid", "port": 25565}, "api": {"enabled": false}}""")
        assertEquals(Checks.Level.WARN, find("server").level)

        if (!Platform.current().windows) {
            val exe = bin.resolve("claude-agent-acp")
            exe.writeText("#!/bin/sh\n")
            exe.toFile().setExecutable(true)
        }
        b.env.writeText("PATH=$bin\nOPENROUTER_API_KEY=sk-or-1\n")
        tcp = true
        if (!Platform.current().windows) {
            val nodeExe = bin.resolve("node")
            nodeExe.writeText("#!/bin/sh\n")
            nodeExe.toFile().setExecutable(true)
            assertEquals("Brain: Claude Code (ACP) needs Node.js 22+", find("llm:acp").title)
            node = 22
            assertEquals(Checks.Level.OK, find("llm:acp").level)
        }
        assertEquals(Checks.Level.OK, find("taskLlm:key").level)
        assertEquals(Checks.Level.OK, find("server").level)
    }
}
