package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.config.BotProfile
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ConfigRefsTest {
    @TempDir
    lateinit var dir: Path

    private fun load(json: String, env: Map<String, String> = emptyMap(), files: Map<String, String> = emptyMap()) =
        ConfigRefs.decode(MindcraftConfig.serializer(), json, env::get, files::get)

    private fun file() = MindcraftConfig.configFile(dir).also { it.parent.createDirectories() }

    private fun interp(name: String) = "\${env:$name}"

    @Test
    fun wholeValueAndDefaults() {
        val json = """{"llm": {"apiKey": "env:KEY"}, "server": {"address": "env:HOST:-example.org"}}"""
        val (config, refs) = load(json, mapOf("KEY" to "sk-1"))
        assertEquals("sk-1", config.llm.apiKey)
        assertEquals("example.org", config.server.address)
        assertEquals("env:KEY", refs.raw("llm.apiKey"))
        assertEquals("example.org", load(json, mapOf("HOST" to "")).first.server.address)
        assertEquals("h", load(json, mapOf("HOST" to "h")).first.server.address)
    }

    @Test
    fun stringInterpolationWithDefault() {
        val url = "http://${interp("H")}:${interp("P:-11434")}/v1?u=${interp("U")}"
        val (config, refs) = load("""{"llm": {"baseUrl": "$url"}}""", mapOf("H" to "box", "U" to "me"))
        assertEquals("http://box:11434/v1?u=me", config.llm.baseUrl)
        assertEquals(url, refs.raw("llm.baseUrl"))
    }

    @Test
    fun backslashEscapesReference() {
        val (config, refs) = load("""{"llm": {"model": "\\env:literal", "acpCwd": "\\\\server\\share"}}""")
        assertEquals("env:literal", config.llm.model)
        assertEquals("\\\\server\\share", config.llm.acpCwd)
        assertEquals(listOf("llm.model"), refs.entries.keys.toList())
        assertNull(refs.raw("llm.model"))
        assertEquals("\\env:x", load("""{"llm": {"model": "\\\\env:x"}}""").first.llm.model)
    }

    @Test
    fun fileRefReadsTrimmedAndFallsBack() {
        val json = """{"llm": {"apiKey": "file:/run/secrets/key"}}"""
        assertEquals("sk-file", load(json, files = mapOf("/run/secrets/key" to "  sk-file\n")).first.llm.apiKey)
        val (config, refs) = load(json)
        assertEquals("", config.llm.apiKey)
        assertEquals(listOf("llm.apiKey: file /run/secrets/key is not readable (using the default: \"\")"), refs.warnings)
    }

    @Test
    fun typedFieldsParseThroughNestedStructures() {
        val json = """{
            "server": {"port": "env:PORT", "autoConnect": "env:AC:-false"},
            "behavior": {"actionTimeoutMs": "env:TIMEOUT"},
            "llm": {"temperature": "env:TEMP", "acpEnv": {"ANTHROPIC_API_KEY": "env:ANT"}},
            "modelSelection": {"models": [
                {"id": "a"},
                {"id": "b", "llm": {"apiKey": "env:B_KEY"}, "scores": {"cost": "env:COST"}}
            ]}
        }"""
        val env = mapOf("PORT" to "25566", "TEMP" to "0.25", "TIMEOUT" to "90000", "ANT" to "sk-ant", "B_KEY" to "sk-b", "COST" to "7")
        val (config, refs) = load(json, env)
        assertEquals(25566, config.server.port)
        assertFalse(config.server.autoConnect)
        assertEquals(90_000L, config.behavior.actionTimeoutMs)
        assertEquals(0.25, config.llm.temperature)
        assertEquals(mapOf("ANTHROPIC_API_KEY" to "sk-ant"), config.llm.acpEnv)
        assertEquals("sk-b", config.modelSelection.models[1].llm.apiKey)
        assertEquals(7, config.modelSelection.models[1].scores["cost"])
        assertEquals("env:B_KEY", refs.raw("modelSelection.models[1].llm.apiKey"))
        assertEquals("env:ANT", refs.raw("llm.acpEnv.ANTHROPIC_API_KEY"))
        assertEquals("env:COST", refs.raw("modelSelection.models[1].scores.cost"))
    }

    @Serializable
    private enum class Mode { FAST, SAFE }

    @Serializable
    private data class WithEnum(val mode: Mode = Mode.SAFE)

    @Test
    fun enumValuesValidated() {
        val json = """{"mode": "env:MODE"}"""
        assertEquals(Mode.FAST, ConfigRefs.decode(WithEnum.serializer(), json, mapOf("MODE" to "FAST")::get).first.mode)
        val e = assertThrows<ConfigRefs.RefError> {
            ConfigRefs.decode(WithEnum.serializer(), json, mapOf("MODE" to "slow")::get)
        }
        assertTrue("mode" in e.message!! && "FAST, SAFE" in e.message!!, e.message)
    }

    @Test
    fun badTypedValueReportsPathAndVar() {
        val e = assertThrows<ConfigRefs.RefError> {
            load("""{"server": {"port": "env:MC_PORT"}}""", mapOf("MC_PORT" to "abc"))
        }
        assertTrue(e.message!!.startsWith("server.port:") && "MC_PORT" in e.message!!, e.message)
        val nested = assertThrows<ConfigRefs.RefError> {
            load("""{"modelSelection": {"models": [{"scores": {"cost": "env:C"}}]}}""", mapOf("C" to "1.5"))
        }
        assertTrue(nested.message!!.startsWith("modelSelection.models[0].scores.cost:"), nested.message)
        assertThrows<ConfigRefs.RefError> {
            load("""{"server": {"autoConnect": "env:B"}}""", mapOf("B" to "yes"))
        }
    }

    @Test
    fun interpolationOnlyAllowedInStrings() {
        val e = assertThrows<ConfigRefs.RefError> {
            load("""{"server": {"port": "2556${interp("D")}"}}""", mapOf("D" to "5"))
        }
        assertTrue(e.message!!.startsWith("server.port:"), e.message)
    }

    @Test
    fun missingVarUsesDefaultAndWarns() {
        val (config, refs) = load("""{"llm": {"provider": "openrouter", "apiKey": "env:OPENROUTER_API_KEY", "temperature": "env:TEMP"}}""")
        assertEquals("", config.llm.apiKey)
        assertEquals(0.7, config.llm.temperature)
        val warnings = ConfigValidation.warningsFor(config, refs.warnings) { null }
        assertTrue("llm.apiKey: environment variable OPENROUTER_API_KEY is not set (using the default: \"\")" in warnings, warnings.toString())
        assertTrue("llm.temperature: environment variable TEMP is not set (using the default: 0.7)" in warnings, warnings.toString())
        assertTrue(warnings.any { "requires an apiKey" in it })
        val partial = load("""{"llm": {"baseUrl": "http://${interp("NOPE")}/v1"}}""")
        assertEquals("", partial.first.llm.baseUrl)
        assertEquals(1, partial.second.warnings.size)
    }

    @Test
    fun missingMapValueOmittedAndPreserved() {
        val (config, refs) = load("""{"llm": {"acpEnv": {"A": "x", "B": "env:NOPE"}}}""")
        assertEquals(mapOf("A" to "x"), config.llm.acpEnv)
        assertEquals(listOf("llm.acpEnv.B: environment variable NOPE is not set (entry left out)"), refs.warnings)
        val saved = ConfigRefs.encode(MindcraftConfig.serializer(), config, refs)
        assertTrue("\"B\": \"env:NOPE\"" in saved, saved)
    }

    @Test
    fun listItemRefRequiresDefault() {
        val e = assertThrows<ConfigRefs.RefError> {
            ConfigRefs.decode(BotProfile.serializer(), """{"examples": ["env:NOPE"]}""", { null })
        }
        assertTrue(e.message!!.startsWith("examples[0]:"), e.message)
        val ok = ConfigRefs.decode(BotProfile.serializer(), """{"examples": ["a", "env:EX:-b"]}""", { null }).first
        assertEquals(listOf("a", "b"), ok.examples)
    }

    @Test
    fun profilesResolveNullableFields() {
        val json = """{"name": "env:BOT_NAME", "temperatureOverride": "env:BOT_TEMP", "modelOverride": "env:BOT_MODEL"}"""
        val (profile, refs) = ConfigRefs.decode(BotProfile.serializer(), json, mapOf("BOT_NAME" to "Steve", "BOT_TEMP" to "0.4")::get)
        assertEquals("Steve", profile.name)
        assertEquals(0.4, profile.temperatureOverride)
        assertNull(profile.modelOverride)
        assertEquals(listOf("modelOverride: environment variable BOT_MODEL is not set (using the default: null)"), refs.warnings)
    }

    private val template: String = FileJson.encodeToString(
        MindcraftConfig.serializer(),
        MindcraftConfig(
            server = ServerConfig(port = 1111),
            llm = LlmConfig(provider = "openrouter", apiKey = "@KEY@", baseUrl = "@URL@", temperature = 0.33),
            api = ApiConfig(authKey = "@AUTH@")
        )
    )
        .replace("\"@KEY@\"", "\"env:OPENROUTER_API_KEY\"")
        .replace("\"@URL@\"", "\"https://${interp("LLM_HOST")}/api/v1\"")
        .replace("\"@AUTH@\"", "\"file:/run/secrets/auth\"")
        .replace("\"port\": 1111", "\"port\": \"env:MC_PORT:-25565\"")
        .replace("\"temperature\": 0.33", "\"temperature\": \"env:TEMP\"")

    private val secretEnv = mapOf("OPENROUTER_API_KEY" to "sk-or-secret", "LLM_HOST" to "openrouter.ai", "TEMP" to "0.5")
    private val secretFiles = mapOf("/run/secrets/auth" to "auth-secret\n")

    @Test
    fun roundTripPreservesRefsAndSecrets() {
        file().writeText(template)
        val (config, refs) = MindcraftConfig.load(dir, secretEnv::get, secretFiles::get)
        assertEquals("sk-or-secret", config.llm.apiKey)
        assertEquals("auth-secret", config.api.authKey)
        assertEquals(25565, config.server.port)

        config.save(dir, refs)
        assertEquals(template, file().readText())

        config.behavior.waterSafety = false
        config.save(dir, refs)
        val saved = file().readText()
        assertEquals(template.replace("\"waterSafety\": true", "\"waterSafety\": false"), saved)
        for (secret in listOf("sk-or-secret", "auth-secret", "openrouter.ai")) {
            assertFalse(secret in saved, secret)
        }
    }

    @Test
    fun editingRefFieldReplacesOnlyThatRef() {
        file().writeText(template)
        val (config, refs) = MindcraftConfig.load(dir, secretEnv::get, secretFiles::get)
        config.llm.temperature = 0.9
        val replaced = mutableListOf<String>()
        repeat(2) {
            ConfigRefs.encode(MindcraftConfig.serializer(), config, refs) { path, raw ->
                replaced += "$path=$raw"
            }
        }
        assertEquals(listOf("llm.temperature=env:TEMP"), replaced)

        config.save(dir, refs)
        assertEquals(template.replace("\"temperature\": \"env:TEMP\"", "\"temperature\": 0.9"), file().readText())
    }

    @Test
    fun escapedValuePreservedOnSave() {
        val json = FileJson.encodeToString(MindcraftConfig.serializer(), MindcraftConfig(llm = LlmConfig(model = "@M@")))
            .replace("\"@M@\"", "\"\\\\env:literal\"")
        file().writeText(json)
        val (config, refs) = MindcraftConfig.load(dir, { null }, { null })
        assertEquals("env:literal", config.llm.model)
        config.save(dir, refs)
        assertEquals(json, file().readText())
    }

    @Test
    fun defaultConfigRoundTripsByteIdentically() {
        val (created, createdRefs) = MindcraftConfig.load(dir, { error("no env lookups") }, { error("no file reads") })
        assertTrue(createdRefs.isEmpty())
        val written = file().readBytes()
        assertEquals(FileJson.encodeToString(MindcraftConfig.serializer(), MindcraftConfig()), String(written))

        val (config, refs) = MindcraftConfig.load(dir, { error("no env lookups") }, { error("no file reads") })
        assertEquals(created, config)
        config.save(dir, refs)
        assertTrue(written.contentEquals(file().readBytes()))

        val custom = FileJson.encodeToString(MindcraftConfig.serializer(), MindcraftConfig(
            llm = LlmConfig(provider = "claude", apiKey = "sk-literal", acpEnv = mapOf("X" to "1")),
            modelSelection = ModelSelectionConfig(models = listOf(ModelChoiceConfig(id = "m", scores = mapOf("cost" to 3))))
        ))
        file().writeText(custom)
        val (loadedCustom, customRefs) = MindcraftConfig.load(dir)
        loadedCustom.save(dir, customRefs)
        assertEquals(custom, file().readText())
    }
}
