package org.mindcraftce.mindcraftUnleashed.core.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.atomic.AtomicInteger

class RuntimeTest {
    private class Bot(val seat: AgentRegistry.Seat)

    @Test
    fun registryIsolatesAgents() {
        val registry = AgentRegistry<Bot>(maxAgents = 2)
        val scout = registry.spawn("Scout", ::Bot)
        val miner = registry.spawn("Miner", ::Bot)
        assertSame(scout, registry["scout"])
        assertNotSame(scout.seat.events, miner.seat.events)
        assertThrows<IllegalArgumentException> { registry.spawn("SCOUT", ::Bot) }
        assertThrows<IllegalArgumentException> { registry.spawn("Third", ::Bot) }

        scout.seat.events.emit("chat_sent")
        assertTrue(miner.seat.events.getRecentEvents().isEmpty())
        registry.close()
    }

    @Test
    fun despawnCancelsScope() = runBlocking {
        val registry = AgentRegistry<Bot>(maxAgents = 1)
        val bot = registry.spawn("Scout", ::Bot)
        val started = CompletableDeferred<Unit>()
        val job = bot.seat.scope.async {
            started.complete(Unit)
            delay(60_000)
        }
        started.await()
        assertSame(bot, registry.despawn("SCOUT"))
        withTimeout(5_000) { job.join() }
        assertTrue(job.isCancelled)
        assertFalse(bot.seat.scope.isActive)
        assertNull(registry["Scout"])
        registry.spawn("Miner", ::Bot)
        registry.close()
    }

    @Test
    fun renameKeepsSeat() {
        val registry = AgentRegistry<Bot>(maxAgents = 2)
        val bot = registry.spawn("Scout", ::Bot)
        registry.rename("scout", "Ranger")
        assertSame(bot, registry["ranger"])
        assertSame(bot.seat, registry.seat("Ranger"))
        assertNull(registry["Scout"])

        var seat: AgentRegistry.Seat? = null
        assertThrows<IllegalStateException> {
            registry.spawn("Broken") {
                seat = it
                error("join failed")
            }
        }
        assertFalse(seat!!.scope.isActive)
        assertEquals(1, registry.size)

        val closed = mutableListOf<Bot>()
        registry.close { closed += it }
        assertEquals(listOf(bot), closed)
        assertThrows<IllegalStateException> { registry.spawn("Late", ::Bot) }
    }

    private class FakeLlm : LlmClient {
        override val providerName = "fake"
        val seen = mutableListOf<List<ChatMessage>>()
        val running = AtomicInteger()
        val peak = AtomicInteger()
        var hold: CompletableDeferred<Unit>? = null
        override suspend fun chatCompletion(
            messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
        ): LlmResponse {
            val now = running.incrementAndGet()
            peak.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            synchronized(seen) { seen += messages }
            hold?.await()
            running.decrementAndGet()
            return LlmResponse("ok", null, "stop", Usage(promptTokens = 10, completionTokens = 5, costUsd = 0.01))
        }
    }

    private fun entry(id: String, vision: Boolean = false, key: String = "") =
        ModelEntry(id, id, "test-model", "http://127.0.0.1:1/v1", apiKey = key, supportsVision = vision)

    private val image = listOf(ChatMessage("user", "look", images = listOf(ImageAttachment("abc"))))

    @Test
    fun testStripsImagesForNonVisionModels() = runBlocking {
        val llms = mutableMapOf<String, FakeLlm>()
        val pool = ModelPool(listOf(entry("plain"), entry("eyes", vision = true)), 4) { cfg -> FakeLlm().also { llms[cfg.model + llms.size] = it } }
        pool.model("plain").second.chatCompletion(image)
        pool.model("eyes").second.chatCompletion(image)
        val (plain, eyes) = llms.values.toList()
        assertNull(plain.seen.single().single().images)
        assertEquals(1, eyes.seen.single().single().images?.size)
    }

    @Test
    fun concurrencyCapSpansAllModels() = runBlocking {
        val shared = FakeLlm().apply { hold = CompletableDeferred() }
        val pool = ModelPool(listOf(entry("a"), entry("b")), maxConcurrentRequests = 2) { shared }
        val calls = (0 until 6).map { i -> async(Dispatchers.Default) { pool.model(if (i % 2 == 0) "a" else "b").second.chatCompletion(image) } }
        withTimeout(5_000) { while (shared.running.get() < 2) delay(10) }
        delay(100)
        assertEquals(2, shared.running.get())
        shared.hold!!.complete(Unit)
        withTimeout(5_000) { calls.awaitAll() }
        assertEquals(2, shared.peak.get())
    }

    @Test
    fun pausedSpendMeterSkipsEndpointCalls() = runBlocking {
        val meter = object : SpendMeter {
            var spent = 0.0
            override val paused get() = spent >= 0.01
            override fun record(costUsd: Double?, tokens: Int) { spent += costUsd ?: 0.0 }
        }
        val llm = FakeLlm()
        val pool = ModelPool(listOf(entry("a")), 1, meter) { llm }
        assertEquals("ok", pool.model("a").second.chatCompletion(image).content)
        assertEquals(BudgetedLlmClient.PAUSED, pool.model("a").second.chatCompletion(image).finishReason)
        assertEquals(1, llm.seen.size)
    }

    @Test
    fun rosterSaveValidatesURLs() {
        val saved = mutableListOf<List<ModelEntry>>()
        val pool = ModelPool(listOf(entry("a", key = "secret")), 1, onChange = { saved += it }) { FakeLlm() }
        pool.save(entry("a").copy(displayName = "Renamed"), preserveKey = true)
        assertEquals("secret", pool.model("a").first.apiKey)
        assertEquals("***", pool.model("a").first.redacted().apiKey)
        assertThrows<IllegalArgumentException> { pool.save(entry("b").copy(baseUrl = "http://user:pw@host/v1")) }
        assertTrue(pool.delete("a"))
        assertFalse(pool.delete("a"))
        assertEquals(listOf(1, 0), saved.map { it.size })
        assertThrows<IllegalArgumentException> { pool.model("a") }
        assertThrows<IllegalArgumentException> { ModelPool(listOf(entry("a"), entry("a")), 1) { FakeLlm() } }
    }

    @Test
    fun agentFilesWritesOwner(@TempDir dir: Path) {
        val files = AgentFiles(dir).child("scout")
        files.write("models.json", ListSerializer(ModelEntry.serializer()), listOf(entry("a")))
        assertEquals(listOf(entry("a")), files.read("models.json", ListSerializer(ModelEntry.serializer())))
        assertNull(files.read("missing.json", ListSerializer(ModelEntry.serializer())))
        val path = dir.resolve("scout/models.json")
        if ("posix" in path.fileSystem.supportedFileAttributeViews())
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(path))
        assertEquals(listOf("models.json"), Files.list(dir.resolve("scout")).map { it.fileName.toString() }.toList())
        assertThrows<IllegalArgumentException> { files.resolve("../escape.json") }
        assertThrows<IllegalArgumentException> { AgentFiles(dir).child("a/b") }
    }

    @Test
    fun modelEntryMapsToCompatibleLlmConfig() {
        val cfg: LlmConfig = entry("a", vision = true).llmConfig()
        assertEquals("compatible", cfg.provider)
        assertEquals("http://127.0.0.1:1/v1", cfg.baseUrl)
        assertTrue(cfg.supportsVision)
    }
}
