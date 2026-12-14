package org.mindcraftce.mindcraftUnleashed.core.voice

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.SpeechEndpoint
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID

class VoiceFilterTest {
    @Test
    fun testRejectsNonSpeechTranscripts() {
        for (junk in listOf("", "...", "?!", "h", "%$#@ !! ##", "[BLANK_AUDIO]", "(coughing)", "*cough*", "♪♪", "Coughing.",
            "Thanks for watching!", "Subtitles by the Amara.org community", "hhhhhhhh", "ahhhhhh", "the the the the", "no no no no no")) {
            assertNotNull(VoiceFilter.junkReason(junk), "should be junk: '$junk'")
        }
    }

    @Test
    fun rejectsHallucinatedVideoOutros() {
        for (junk in listOf("I'm going to go to the next video.", "Thanks for watching!", "Thank you so much for watching.",
            "See you in the next video.", "Please like and subscribe.", "Subtitles by the Amara.org community", "Don't forget to subscribe")) {
            assertNotNull(VoiceFilter.junkReason(junk), "should be junk: '$junk'")
        }
        for (speech in listOf("Let's go to the next village.", "I'm going to go mine some iron.", "Watch out, a creeper!")) {
            assertNull(VoiceFilter.junkReason(speech), "should pass: '$speech'")
        }
    }

    @Test
    fun onlyLoudFramesCountAsSpeech() {
        val clip = Pcm.concat(listOf(tone(220, 400, amp = 3000.0), ShortArray(Pcm.FRAME * 10) { (it % 7 * 40 - 120).toShort() }))
        assertEquals(400L, VoiceFilter.voicedMs(clip, 700.0))
        assertEquals(0L, VoiceFilter.voicedMs(tone(220, 1000, amp = 500.0), 700.0))
    }

    @Test
    fun allowsNormalSpeechInMultipleLanguages() {
        for (speech in listOf("Hey, come here.", "Can you mine some iron for me?", "ok", "Thank you!", "Merhaba, demir kaz.",
            "Hej, chodź tutaj.", "stop", "No, no, wait.", "Привет", "ついてきて")) {
            assertNull(VoiceFilter.junkReason(speech), "should pass: '$speech'")
        }
    }
}

class SpeechVerboseTest {
    private var server: HttpServer? = null

    @AfterEach
    fun stop() {
        server?.stop(0)
    }

    private fun serve(handler: (String) -> Pair<Int, String>): String {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/v1/audio/transcriptions") { ex ->
            val body = String(ex.requestBody.readAllBytes())
            val format = Regex("name=\"response_format\"\r\n\r\n(\\w+)").find(body)?.groupValues?.get(1) ?: "?"
            val (code, text) = handler(format)
            val b = text.toByteArray()
            ex.sendResponseHeaders(code, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        s.start()
        server = s
        return "http://127.0.0.1:${s.address.port}/v1"
    }

    private fun stt(base: String) = OpenAiCompatibleSpeech(SpeechEndpoint(baseUrl = base, model = "m"))

    @Test
    fun flagsHighNoSpeechProbSegments() = runBlocking {
        val base = serve { f ->
            assertEquals("verbose_json", f)
            200 to """{"text": "I'm going to go to the next video.", "segments": [{"text": "x", "no_speech_prob": 0.92, "avg_logprob": -1.4}]}"""
        }
        val heard = stt(base).transcribeDetailed(ByteArray(10), null)
        assertEquals("I'm going to go to the next video.", heard.text)
        assertEquals(true, heard.noSpeech)
        server!!.stop(0)
        val base2 = serve { _ -> 200 to """{"text": "come here", "segments": [{"no_speech_prob": 0.02, "avg_logprob": -0.2}]}""" }
        assertEquals(Heard("come here", false), stt(base2).transcribeDetailed(ByteArray(10), null))
    }

    @Test
    fun fallsBackFromVerboseJsonToJson() = runBlocking {
        val formats = mutableListOf<String>()
        val base = serve { f ->
            formats += f
            if (f == "verbose_json") 400 to """{"error": "unsupported response_format"}""" else 200 to """{"text": "hi"}"""
        }
        val s = stt(base)
        assertEquals("hi", s.transcribe(ByteArray(10), null))
        assertEquals("hi", s.transcribe(ByteArray(10), null))
        assertEquals(listOf("verbose_json", "json", "json"), formats)
    }
}

class VoiceDropTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 0L

    @AfterEach
    fun tearDown() {
        scope.cancel()
        VoiceTransports.all().forEach { VoiceTransports.unregister(it.id) }
    }

    @Test
    fun dropsJunk() = runBlocking {
        val t = FakeTransport("tF")
        VoiceTransports.register(t)
        val host = RecordingHost(scope)
        val alice = UUID.randomUUID().also { host.names[it] = "Alice" }
        val texts = ArrayDeque(listOf("%%% ## !!", "Hej, misja mi do", "Come here please"))
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?) = synchronized(texts) { texts.removeFirst() }
        }
        host.judge = { tr -> !tr.text.startsWith("Hej") }
        val voice = VoiceService(host, VoiceTransports, { stt }, { null }, { now }, VirtualPacer())
        voice.start()
        repeat(3) {
            repeat(20) {
                t.sink.onFrame(player(alice), loudFrame())
                now += Pcm.FRAME_MS
            }
            repeat(20) {
                now += 50
                voice.tick()
            }
            withTimeout(5_000) {
                while (host.events.count { it.first == "voiceDropped" || it.first == "voice" } <= it) delay(5)
            }
        }
        withTimeout(5_000) {
            while (host.delivered.isEmpty()) {
                now += 100
                voice.tick()
                delay(5)
            }
        }
        assertEquals(listOf("Come here please"), host.delivered.flatten().map { it.text })
        val dropped = host.events.filter { it.first == "voiceDropped" }.map { it.second["text"] to it.second["reason"] }
        assertEquals(listOf("%%% ## !!" to "no words", "Hej, misja mi do" to "not a clear message (decision model)"), dropped)
        voice.stop()
    }

    @Test
    fun testSkipsSttForQuietAudio() = runBlocking {
        val t = FakeTransport("tQ")
        VoiceTransports.register(t)
        val host = RecordingHost(scope)
        val alice = UUID.randomUUID().also { host.names[it] = "Alice" }
        var calls = 0
        val stt = object : SpeechToText {
            override suspend fun transcribe(wav: ByteArray, prompt: String?) = "I'm going to go to the next video.".also { calls++ }
        }
        val voice = VoiceService(host, VoiceTransports, { stt }, { null }, { now }, VirtualPacer())
        voice.start()
        // long enough to segment, quiet enough to fail the voiced rms gate
        repeat(30) {
            t.sink.onFrame(player(alice), tone(200, Pcm.FRAME_MS, amp = 400.0))
            now += Pcm.FRAME_MS
        }
        repeat(30) {
            now += 50
            voice.tick()
        }
        withTimeout(5_000) { while (host.events.none { it.first == "voiceDropped" }) delay(5) }
        val dropped = host.events.first { it.first == "voiceDropped" }.second
        assertEquals(0, calls)
        assertTrue((dropped["reason"] as String).startsWith("too little voice"), dropped.toString())
        voice.stop()
    }
}
