package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.config.TrainingConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionRequest
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionResult
import org.mindcraftce.mindcraftUnleashed.core.decision.Question
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityLabel
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameComposer
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameParts
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

class TraceBundleTest {
    @TempDir lateinit var root: Path

    private class Echo : LlmClient {
        override val providerName = "echo"
        override suspend fun chatCompletion(
            messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
        ) = LlmResponse("ok Steve", listOf(ToolCall("t9", function = FunctionCall("mine", """{"block":"stone"}"""))), "tool_calls",
            Usage(100, 5, cachedTokens = 80, costUsd = 0.0001), reasoning = "Steve asked")
    }

    private fun frame(color: Int): ByteArray {
        val img = BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 64) for (y in 0 until 32) img.setRGB(x, y, color)
        return FrameComposer.encodeJpeg(img, 90)
    }

    private val raycastJpeg = frame(0x336699)
    private val screenshotJpeg = frame(0x996633)
    private val parts = mapOf(
        raycastJpeg.toList() to FrameParts("raycast", frame(0x335599), listOf(EntityLabel("Steve", 32, 12, 0xFFFFFF))),
        screenshotJpeg.toList() to FrameParts("screenshot", null, emptyList()),
    )

    private fun record(capture: Boolean = true): TraceRecorder {
        val rec = TraceRecorder(root, { TrainingConfig(capture = capture) }, { parts[it.toList()] })
        rec.start { copy(botName = "MyBot") }
        rec.notePlayers(listOf("Steve", "MyBot"))
        val client = rec.wrap(Echo(), "task") { LlmConfig(provider = "openrouter", model = "qwen/qwen3", apiKey = "sk-or-v1-secretsecretsecret") }
        val history = listOf(
            ChatMessage("system", "You are MyBot. Key sk-or-v1-secretsecretsecret."),
            ChatMessage("user", "Steve: (voice) meet me at my house", images = listOf(
                ImageAttachment(Base64.getEncoder().encodeToString(raycastJpeg)),
                ImageAttachment(Base64.getEncoder().encodeToString(screenshotJpeg)),
            )),
            ChatMessage("assistant", null, toolCalls = listOf(ToolCall("w1", function = FunctionCall("webSearch", """{"q":"x"}""")))),
            ChatMessage("tool", "page text from /home/alice/secret.txt", toolCallId = "w1"),
        )
        runBlocking {
            client.chatCompletion(history, listOf(ToolSchema(function = ToolFunction("mine", "mine blocks", JsonObject(emptyMap())))), 0.5, 100)
            client.chatCompletion(history)
        }
        rec.recordDecision("openrouter", "~typesafe/jev-latest", "chat_triage", DecisionRequest(
            JsonPrimitive("Steve said: MyBot, come here"),
            mapOf("addressed" to Question.YesNo("Is the message for MyBot?"), "intent" to Question.Choice("What does Steve want?", mapOf("help" to "help", "chat" to "chat"))),
            ImageAttachment(Base64.getEncoder().encodeToString(raycastJpeg)),
        ), DecisionResult(mapOf("addressed" to Answer.YesNo(0.97), "intent" to Answer.Choice("help", mapOf("help" to 0.8, "chat" to 0.2), 0.8)), "jev-1.14"), 340)
        BrainEventBus.emit("voice_transcript", mapOf("speaker" to "Steve", "text" to "meet me at my house"))
        BrainEventBus.emit("message_received", mapOf("sender" to "Gone_Player", "content" to "bye MyBot"))
        BrainEventBus.emit("message_received", mapOf("sender" to "api", "content" to "from the dashboard"))
        BrainEventBus.emit("tool_result", mapOf("tool_name" to "webSearch", "result" to "results for MyBot"))
        rec.close()
        return rec
    }

    private fun bundle(rec: TraceRecorder, options: ShareOptions): Map<String, ByteArray> {
        val b = Bundle(rec.dir!!, options) { names -> Scrubber(listOf("sk-or-v1-secretsecretsecret"), listOf("/home/alice"), names = names) }
        val out = ByteArrayOutputStream()
        b.write(out, "contrib", Consent(adult = true, providerTerms = true, othersAgreed = options.othersAgreed, at = "now"))
        val files = linkedMapOf<String, ByteArray>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                files[e.name] = zip.readBytes()
            }
        }
        return files
    }

    @Test
    fun recordsCallsDecisionsEvents() {
        val rec = record()
        val dir = rec.dir!!
        val calls = Files.readAllLines(dir.resolve("calls.jsonl")).map { TraceJson.decodeFromString(TraceCall.serializer(), it) }
        assertEquals(2, calls.size)
        val c = calls[0]
        assertEquals("task", c.role)
        assertEquals("qwen/qwen3", c.model)
        assertEquals("Steve asked", c.reply.reasoning)
        assertEquals(80, c.usage!!.cachedTokens)
        assertEquals(3, c.messages.size)
        assertEquals(calls[0].system, calls[1].system)
        assertNotNull(c.tools)
        assertNull(calls[1].tools)
        assertTrue(c.eventsAfter >= c.eventsBefore)
        val blobs = dir.resolve("blobs").listDirectoryEntries().map { it.fileName.toString() }
        assertEquals(1, blobs.count { it.endsWith(".txt") })
        assertEquals(3, blobs.count { it.endsWith(".jpg") })
        assertEquals(2, blobs.count { it.endsWith(".frame.json") })
        val manifest = TraceJson.decodeFromString(TraceManifest.serializer(), dir.resolve(TraceRecorder.MANIFEST).readText())
        assertEquals(listOf("Steve", "MyBot", "Gone_Player"), manifest.players)
        assertEquals(2, manifest.calls)
        assertEquals(1, manifest.decisions)
        assertNotNull(manifest.endedAt)
        assertTrue(Files.readString(dir.resolve("events.jsonl")).contains("voice_transcript"))
    }

    @Test
    fun skipsWritingWhenCaptureIsDisabled() {
        val rec = record(capture = false)
        assertFalse(Files.exists(rec.dir!!.resolve("calls.jsonl")))
    }

    @Test
    fun stopsRecordingOnceSessionIsBlocked() {
        val rec = TraceRecorder(root, { TrainingConfig(capture = true) })
        rec.start()
        rec.block("ACP agents can't be shared")
        val client = rec.wrap(Echo(), "brain") { LlmConfig() }
        runBlocking { client.chatCompletion(listOf(ChatMessage("user", "hi"))) }
        assertFalse(Files.exists(rec.dir!!.resolve("calls.jsonl")))
        assertFalse(rec.active)
    }

    @Test
    fun scrubsNames() {
        val files = bundle(record(), ShareOptions(othersAgreed = false))
        val all = files.filterKeys { !it.endsWith(".jpg") }.values.joinToString("\n") { String(it) }
        assertFalse("Steve" in all, all)
        assertFalse("MyBot" in all, all)
        assertFalse("Gone_Player" in all, all)
        assertFalse("secretsecret" in all)
        assertFalse("/home/alice" in all)
        assertTrue(Bundle.TOOL_OUTPUT_LEFT_OUT !in all)
        assertTrue("(voice) ${Bundle.VOICE_LEFT_OUT}" in all)
        assertTrue(files.keys.none { it.endsWith(".frame.json") })
        assertEquals(1, files.keys.count { it.endsWith(".jpg") })
        assertTrue(""""players"""" !in String(files.getValue("manifest.json")))
        assertTrue(""""contributor":"contrib"""" in String(files.getValue("manifest.json")))
        assertEquals(setOf("sharegpt/tools/task.qwen_qwen3.jsonl", "sharegpt/plain/task.qwen_qwen3.jsonl",
            "sharegpt/tools/decisions._typesafe_jev-latest.jsonl", "sharegpt/plain/decisions._typesafe_jev-latest.jsonl"),
            files.keys.filter { it.startsWith("sharegpt/") }.toSet())
        val decisions = String(files.getValue("sharegpt/tools/decisions._typesafe_jev-latest.jsonl")) +
            String(files.getValue("sharegpt/plain/decisions._typesafe_jev-latest.jsonl")) + String(files.getValue("decisions.jsonl"))
        assertTrue("Steve" !in decisions && "MyBot" !in decisions, decisions)
        assertTrue("""\"name\":\"answer\"""" in decisions)
        assertTrue("0.97" in decisions, decisions)
        assertTrue(""""images":["blobs/""" in decisions, decisions)
        val tools = String(files.getValue("sharegpt/tools/task.qwen_qwen3.jsonl")).lines().filter { it.isNotBlank() }
        val plain = String(files.getValue("sharegpt/plain/task.qwen_qwen3.jsonl")).lines().filter { it.isNotBlank() }
        assertEquals(2, tools.size)
        assertTrue(tools.all { """"from":"human"""" in it && """"from":"function_call"""" in it })
        assertTrue(plain.all { """"from":"function_call"""" !in it && """"from":"observation"""" !in it && "<tool_call>" in it })
        assertTrue((tools + plain).all { """"images":["blobs/""" in it })
        assertTrue((tools + plain).all { "Steve" !in it && "secretsecret" !in it })
    }

    @Test
    fun keepsNames() {
        val files = bundle(record(), ShareOptions(othersAgreed = true, includeToolOutput = false, includeVoice = true))
        val calls = String(files.getValue("calls.jsonl"))
        assertTrue("Steve" in calls)
        assertTrue(Bundle.TOOL_OUTPUT_LEFT_OUT in calls)
        assertTrue("meet me at my house" in calls)
        assertTrue(Bundle.TOOL_OUTPUT_LEFT_OUT in String(files.getValue("events.jsonl")))
        assertEquals(2, files.keys.count { it.endsWith(".jpg") })
        assertFalse("secretsecret" in calls)
    }

    @Test
    fun imagesCanBeLeftOutEntirely() {
        val files = bundle(record(), ShareOptions(othersAgreed = true, includeImages = false))
        assertEquals(0, files.keys.count { it.endsWith(".jpg") })
        assertFalse(""""images"""" in String(files.getValue("calls.jsonl")))
    }

    @Test
    fun testProviderTermsFlagKnownRestrictiveEndpoints() {
        val openai = ProviderTerms.of("brain", LlmConfig(provider = "openai", model = "gpt-6"))
        assertTrue(openai.restricted)
        assertEquals("api.openai.com", openai.host)
        val routed = ProviderTerms.of("task", LlmConfig(provider = "openrouter", model = "anthropic/claude-x"))
        assertTrue(routed.restricted)
        assertEquals("Anthropic", routed.vendor)
        val local = ProviderTerms.of("rp", LlmConfig(provider = "openai", baseUrl = "http://192.168.1.5:8000/v1", model = "qwen"))
        assertFalse(local.restricted)
        assertEquals("local", local.host)
        assertEquals("custom", ProviderTerms.of("rp", LlmConfig(provider = "x", baseUrl = "https://my-proxy.example.com/v1")).host)
    }
}
