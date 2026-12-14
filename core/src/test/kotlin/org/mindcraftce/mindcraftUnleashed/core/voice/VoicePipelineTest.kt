package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class VoicePipelineTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterEach
    fun tearDown() = scope.cancel()

    private fun utterance(name: String, startedAt: Long, ms: Long = 500) = Utterance(
        Speaker(UUID.nameUUIDFromBytes(name.toByteArray()), null, name, VoiceStream.Kind.PLAYER, "t"),
        "proximity", 3.0, tone(440, ms), startedAt, startedAt + ms, emptyList())

    private suspend fun awaitUntil(check: () -> Boolean) = withTimeout(5_000) { while (!check()) delay(5) }

    @Test
    fun sttOrdersPerSpeaker() = runBlocking {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        // delay scales with clip length so a shorter 2nd utterance would finish first if not serialized
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?): String {
                peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
                val samples = Pcm.fromWav(wav).pcm.size
                delay(samples / 160L)
                running.decrementAndGet()
                return "len $samples"
            }
        }
        val out = Collections.synchronizedList(mutableListOf<Transcript>())
        val queue = SttQueue(scope, 2, { 3 }, { stt }, { null }, { out += it }, { _, e -> error(e) })
        queue.submit(utterance("Alice", 0, 900))
        queue.submit(utterance("Alice", 1000, 300))
        queue.submit(utterance("Bob", 0, 600))
        queue.submit(utterance("Cara", 0, 700))
        awaitUntil { out.size == 4 }
        assertEquals(2, peak.get(), "at most maxConcurrent transcriptions at once")
        val alice = out.filter { it.speaker.name == "Alice" }.map { it.utterance.startedAt }
        assertEquals(listOf(0L, 1000L), alice)
    }

    @Test
    fun fullLaneMergesOldestUtterances() = runBlocking {
        val block = CompletableDeferred<Unit>()
        val heard = Collections.synchronizedList(mutableListOf<Long>())
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?): String {
                block.await()
                heard += Pcm.fromWav(wav).pcm.size.toLong()
                return "x"
            }
        }
        val out = Collections.synchronizedList(mutableListOf<Transcript>())
        val queue = SttQueue(scope, 1, { 2 }, { stt }, { null }, { out += it }, { _, e -> error(e) })
        repeat(5) { queue.submit(utterance("Alice", it * 1000L)) }
        block.complete(Unit)
        awaitUntil { out.size == 3 }
        delay(50)
        assertEquals(3, out.size, "one running, then the rest merged pairwise: ${heard}")
        assertEquals(0L, out.first().utterance.startedAt)
        assertEquals(4500L, out.last().utterance.endedAt)
    }

    @Test
    fun batcherWaitsItsWindow() {
        val b = TranscriptBatcher { 1000 }
        b.add(Transcript(utterance("Bob", 500), "hi"), 100)
        b.add(Transcript(utterance("Alice", 200), "hello"), 600)
        assertEquals(emptyList<Transcript>(), b.drainDue(900))
        assertEquals(listOf("Alice", "Bob"), b.drainDue(1100).map { it.speaker.name })
        assertEquals(emptyList<Transcript>(), b.drainDue(5000))
    }

    @Test
    fun outputPaces20msFrames() = runBlocking {
        val t = FakeTransport("a")
        val pacer = VirtualPacer()
        val done = Collections.synchronizedList(mutableListOf<Pair<Long, Boolean>>())
        val out = VoiceOutput(scope, { t }, { null }, object : VoiceOutput.Listener {
            override fun onStart(item: VoiceOutput.Item) {}
            override fun onDone(item: VoiceOutput.Item, interrupted: Boolean, error: String?) { done += item.id to interrupted }
        }, pacer)
        out.start()
        val id = out.play(tone(440, 200), VoiceOutput.Priority.NORMAL, "whisper", "test")
        awaitUntil { done.isNotEmpty() }
        assertEquals(listOf(id to false), done)
        assertEquals(10, t.sent.size)
        assertTrue(t.sent.all { it.first == "whisper" })
        assertEquals((0 until 10).map { it * 20_000_000L }, pacer.waits.toList())
        assertEquals(listOf<String?>("whisper"), t.ends.toList())
    }

    @Test
    fun priorityOrdering() = runBlocking {
        val t = FakeTransport("a")
        val pacer = VirtualPacer()
        val order = Collections.synchronizedList(mutableListOf<String>())
        val done = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val started = CompletableDeferred<Unit>()
        // 50ms per sentence keeps the first item playing while others queue
        val tts = object : TextToSpeech {
            override suspend fun synthesize(text: String): ShortArray {
                if (text.startsWith("long")) started.complete(Unit)
                delay(50)
                return tone(300, 100)
            }
        }
        val out = VoiceOutput(scope, { t }, { tts }, object : VoiceOutput.Listener {
            override fun onStart(item: VoiceOutput.Item) { order += item.text.orEmpty() }
            override fun onDone(item: VoiceOutput.Item, interrupted: Boolean, error: String?) { done += item.text.orEmpty() to interrupted }
        }, pacer)
        out.start()
        out.say("long one. two. three. four.", VoiceOutput.Priority.NORMAL, null, "test")
        started.await()
        out.say("normal later", VoiceOutput.Priority.NORMAL, null, "test")
        out.say("important", VoiceOutput.Priority.IMPORTANT, null, "test")
        out.say("interrupt", VoiceOutput.Priority.INTERRUPT, null, "test")
        awaitUntil { done.size == 4 }
        assertEquals(listOf("long one. two. three. four.", "interrupt", "important", "normal later"), order.toList())
        assertEquals("long one. two. three. four." to true, done[0])

        for ((priority, cut) in listOf(VoiceOutput.Priority.NORMAL to true, VoiceOutput.Priority.IMPORTANT to false)) {
            done.clear()
            out.say("one. two. three. four.", priority, null, "test")
            awaitUntil { out.isSpeaking }
            out.bargeIn()
            awaitUntil { done.size == 1 }
            assertEquals(cut, done[0].second, "barge-in on a $priority item")
        }
    }

    @Test
    fun staleNormalItemsAreDropped() = runBlocking {
        val t = FakeTransport("a")
        val pacer = VirtualPacer()
        val errors = Collections.synchronizedList(mutableListOf<String?>())
        val out = VoiceOutput(scope, { t }, { null }, object : VoiceOutput.Listener {
            override fun onStart(item: VoiceOutput.Item) {}
            override fun onDone(item: VoiceOutput.Item, interrupted: Boolean, error: String?) { errors += error }
        }, pacer)
        out.play(tone(300, 40), VoiceOutput.Priority.NORMAL, null, "test")
        pacer.now += (VoiceOutput.STALE_MS + 1) * 1_000_000
        out.start()
        awaitUntil { errors.isNotEmpty() }
        assertEquals("dropped: stale", errors[0])
        assertEquals(0, t.sent.size)
    }

    @Test
    fun sentencesSplitForStreamingTts() {
        assertEquals(listOf("Hi there!", "How are you?", "Fine"), VoiceOutput.sentences("Hi there! How are you? Fine"))
        assertEquals(listOf("no punctuation"), VoiceOutput.sentences("no punctuation"))
    }
}

class VoiceServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 0L

    @AfterEach
    fun tearDown() {
        scope.cancel()
        VoiceTransports.all().forEach { VoiceTransports.unregister(it.id) }
    }

    private fun service(host: RecordingHost, stt: SpeechToText? = null) =
        VoiceService(host, VoiceTransports, { stt }, { null }, { now }, VirtualPacer())

    private fun speak(sink: VoiceSink, stream: VoiceStream, ms: Long) {
        repeat((ms / Pcm.FRAME_MS).toInt()) {
            sink.onFrame(stream, loudFrame())
            now += Pcm.FRAME_MS
        }
    }

    @Test
    fun testDeduplicatesSpeakerAcrossTransports() = runBlocking {
        val a = FakeTransport("tA")
        val b = FakeTransport("tB", connected = false)
        VoiceTransports.register(a)
        VoiceTransports.register(b)
        val host = RecordingHost(scope)
        val alice = UUID.randomUUID().also { host.names[it] = "Alice" }
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?) = "hello"
        }
        val voice = service(host, stt)
        voice.start()
        speak(a.sink, player(alice), 300)
        speak(b.sink, player(alice, stream = UUID.randomUUID()), 300)
        repeat(30) {
            now += 50
            voice.tick()
        }
        withTimeout(5_000) {
            while (host.delivered.isEmpty()) {
                now += 100
                voice.tick()
                delay(5)
            }
        }
        assertEquals(1, host.events.count { it.first == "voiceStart" })
        assertEquals("Alice", host.delivered.flatten().single().speaker.name)
        assertEquals("tA", voice.speakingTransport()?.id, "auto picks the connected transport")
        assertEquals(-1L, VoiceService(RecordingHost(scope, VoiceConfig(enabled = true, transport = "tB")), VoiceTransports, { null }, { null }).say("x", VoiceOutput.Priority.NORMAL, null, "t"))
        voice.stop()
    }

    @Test
    fun isolatedTransportSourcesDoNotLeak() = runBlocking {
        val mine = FakeTransport("plasmo")
        val theirs = FakeTransport("plasmo")
        val host = RecordingHost(scope)
        val other = RecordingHost(scope)
        val alice = UUID.randomUUID().also {
            host.names[it] = "Alice"
            other.names[it] = "Alice"
        }
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?) = "hello"
        }
        val voice = VoiceService(host, VoiceTransportSource.of(mine), { stt }, { null }, { now }, VirtualPacer())
        val otherVoice = VoiceService(other, VoiceTransportSource.of(theirs), { stt }, { null }, { now }, VirtualPacer())
        voice.start()
        otherVoice.start()
        assertTrue(VoiceTransports.all().isEmpty(), "nothing is registered globally")
        speak(mine.sink, player(alice), 400)
        withTimeout(5_000) {
            while (host.delivered.isEmpty()) {
                now += 100
                voice.tick()
                otherVoice.tick()
                delay(5)
            }
        }
        assertTrue(other.delivered.isEmpty())
        assertSame(mine, voice.speakingTransport())
        assertSame(theirs, otherVoice.speakingTransport())
        voice.stop()
        otherVoice.stop()
    }

    @Test
    fun testPackCanConsume() = runBlocking {
        val t = FakeTransport("tC")
        VoiceTransports.register(t)
        val host = RecordingHost(scope)
        val alice = UUID.randomUUID().also { host.names[it] = "Alice" }
        val texts = ArrayDeque(listOf("stop", "come here"))
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?) = synchronized(texts) { texts.removeFirst() }
        }
        host.interceptor = { tr -> if (tr.text == "stop") Intercepted(true, null, "pack") else Intercepted(false, "COME HERE", "pack") }
        val voice = service(host, stt)
        voice.start()
        speak(t.sink, player(alice), 400)
        repeat(20) {
            now += 50
            voice.tick()
        }
        withTimeout(5_000) { while (host.events.none { it.first == "voice" }) delay(5) }
        speak(t.sink, player(alice), 400)
        withTimeout(5_000) {
            while (host.delivered.isEmpty()) {
                now += 100
                voice.tick()
                delay(5)
            }
        }
        assertEquals(listOf("COME HERE"), host.delivered.flatten().map { it.text })
        assertEquals("pack", host.events.first { it.first == "voice" }.second["consumedBy"])
        voice.stop()
    }

    @Test
    fun nearbyReplyRoutesByPlayerDistance() {
        VoiceTransports.register(FakeTransport("tE"))
        val host = RecordingHost(scope)
        val tts = object : TextToSpeech { override suspend fun synthesize(text: String) = ShortArray(0) }
        val voice = VoiceService(host, VoiceTransports, { null }, { tts }, { now }, VirtualPacer())
        voice.start()
        host.distances = mapOf("Alice" to 6.0, "Bob" to 80.0)
        assertEquals(VoiceService.Reply.VOICE, voice.replyChannel("alice"))
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel("Bob"))
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel("Carol"), "not in sight")
        assertEquals(VoiceService.Reply.BOTH, voice.replyChannel(null), "one near, one far")
        host.distances = mapOf("Alice" to 6.0)
        assertEquals(VoiceService.Reply.VOICE, voice.replyChannel(null))
        host.distances = emptyMap()
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel(null))
        voice.stop()
    }

    @Test
    fun mirrorReplyFollowsLastInputChannel() {
        val t = FakeTransport("tD")
        VoiceTransports.register(t)
        val host = RecordingHost(scope)
        val tts = object : TextToSpeech { override suspend fun synthesize(text: String) = ShortArray(0) }
        val voice = VoiceService(host, VoiceTransports, { null }, { tts }, { now }, VirtualPacer())
        voice.start()
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel("Alice"))
        assertNull(voice.replyLine("Alice"))
        voice.noteTextChat("Alice")
        now += 10
        host.config = host.config.copy(reply = "mirror")
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel("Alice"), "Alice last typed")
        host.config = host.config.copy(reply = "voice")
        assertEquals(VoiceService.Reply.VOICE, voice.replyChannel("Alice"))
        host.config = host.config.copy(reply = "chat")
        assertEquals(VoiceService.Reply.CHAT, voice.replyChannel(null))
        voice.stop()
    }
}
