package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.mindcraftce.mindcraftUnleashed.core.config.SpeechEndpoint

@EnabledIfEnvironmentVariable(named = "VOICE_LIVE_URL", matches = ".+")
class SpeechLiveTest {
    private fun env(name: String) = System.getenv(name).orEmpty()
    private val tts = OpenAiCompatibleSpeech(SpeechEndpoint(baseUrl = env("VOICE_LIVE_URL"), model = env("VOICE_LIVE_TTS_MODEL"),
        voice = env("VOICE_LIVE_VOICE"), apiKey = env("VOICE_LIVE_API_KEY")))
    private val stt = OpenAiCompatibleSpeech(SpeechEndpoint(baseUrl = env("VOICE_LIVE_URL"), model = env("VOICE_LIVE_STT_MODEL"),
        apiKey = env("VOICE_LIVE_API_KEY")))

    @Test
    fun ttsToSttRoundTrip() = runBlocking {
        val line = "Alice, I am coming over to help you mine some iron."
        val pcm = tts.synthesize(line)
        assertTrue(pcm.size > Pcm.SAMPLE_RATE / 2, "expected >0.5s audio, got ${pcm.size} samples")
        assertTrue(Pcm.rms(pcm) > 300, "expected audible rms, got ${Pcm.rms(pcm)}")
        val wav = Pcm.toWav(Pcm.resample(pcm, Pcm.SAMPLE_RATE, SttQueue.STT_RATE), SttQueue.STT_RATE)
        val text = stt.transcribe(wav, "Minecraft. Players: Alice.").lowercase()
        assertTrue("alice" in text && "iron" in text, "transcript: $text")
    }
}
