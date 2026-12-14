package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import kotlin.random.Random

class ScrubberTest {
    private val scrubber = Scrubber(
        secrets = listOf("my-local-key-123", "1"),
        homeDirs = listOf("/home/alice"),
        serverHosts = listOf("mc.example.net"),
    )

    @Test
    fun secretsAndKeyShapesAreRemoved() {
        val out = scrubber.text("key my-local-key-123 then sk-ant-api03-abcdefghijklmnopqrstuv and AIza" + "x".repeat(35) +
            " and Authorization: Bearer abcdefghijklmnop1234 and ghp_" + "a".repeat(30))
        assertFalse("my-local-key" in out)
        assertFalse("sk-ant" in out)
        assertFalse("AIza" in out)
        assertFalse("abcdefghijklmnop1234" in out)
        assertFalse("ghp_" in out)
        assertEquals(5, Regex(Regex.escape(Scrubber.SECRET)).findAll(out).count())
    }

    @Test
    fun shortSecretsNeverMatchOrdinaryText() {
        assertEquals("count 1, depth 11", scrubber.text("count 1, depth 11"))
    }

    @Test
    fun testMachineDetailsAreRemoved() {
        val out = scrubber.text("read /home/alice/.minecraft/x.txt on mc.example.net:25565 from 192.168.1.20, " +
            "mail bob@example.org, call +49 151 2345 6789, walk to -120 64 3381, version 26.3.1")
        assertEquals("read ~/.minecraft/x.txt on [server]:25565 from [ip], mail [email], call [phone], walk to -120 64 3381, version 26.3.1", out)
    }

    @Test
    fun scrubsNestedJsonStrings() {
        val tree = buildJsonObject {
            put("args", """{"path":"/home/alice/notes"}""")
            put("count", 3)
            put("nested", buildJsonObject { put("k", "my-local-key-123") })
        }
        val out = scrubber.json(tree).jsonObject
        assertEquals("""{"path":"~/notes"}""", out["args"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(3), out["count"])
        assertEquals(Scrubber.SECRET, out["nested"]!!.jsonObject["k"]!!.jsonPrimitive.content)
    }

    @Test
    fun replacesWholeWordNamesCaseInsensitively() {
        val names = NameMap.build(listOf("Steve", "Alex_99", "Bot"), Random(1), pool = listOf("MossyFox", "Steve", "TidalOwl", "QuietWren"))
        val s = Scrubber(emptyList(), names = names)
        val out = s.text("Steve: hi alex_99, come here. Steven and SteveX stay. STEVE again.")
        val steve = names.mapping.getValue("Steve")
        val alex = names.mapping.getValue("Alex_99")
        assertNotEquals("Steve", steve)
        assertEquals("$steve: hi $alex, come here. Steven and SteveX stay. $steve again.", out)
        assertEquals(3, names.mapping.values.toSet().size)
    }

    @Test
    fun fallsBackToNumberedNamesWhenPool() {
        val names = NameMap.build(listOf("Aaa", "Bbb"), Random(1), pool = listOf("OnlyOne"))
        assertEquals(setOf("OnlyOne", "Player2"), names.mapping.values.toSet())
    }

    @Test
    fun baseNameSetHas() {
        val set = NameMap.BASE_SET
        assertTrue(set.size >= 200)
        assertTrue(set.all { Regex("[A-Za-z0-9_]{3,16}").matches(it) })
    }

    @Test
    fun everySecretFieldOfConfigIsCollected() {
        val config = MindcraftConfig(
            llm = LlmConfig(provider = "openai", apiKey = "sk-brain-key-000"),
            rpLlm = LlmConfig(apiKey = "rp-key-000000", acpEnv = mapOf("ANTHROPIC_API_KEY" to "acp-env-secret")),
            modelSelection = ModelSelectionConfig(models = listOf(ModelChoiceConfig("fast", LlmConfig(apiKey = "roster-key-0")))),
        )
        val secrets = TrainingService.secretsOf(config)
        assertTrue(listOf("sk-brain-key-000", "rp-key-000000", "acp-env-secret", "roster-key-0").all { it in secrets }, secrets.toString())
    }

    @Test
    fun acpAndReplayRolesBlockCapture() {
        assertEquals(null, TrainingService.blockedReason(listOf(LlmConfig(provider = "openrouter"), LlmConfig(provider = "ollama"))))
        assertTrue(TrainingService.blockedReason(listOf(LlmConfig(provider = "openrouter"), LlmConfig(provider = "claude-code")))!!.contains("ACP"))
        assertTrue(TrainingService.blockedReason(listOf(LlmConfig(provider = "replay"))) != null)
    }
}
