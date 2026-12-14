package org.mindcraftce.mindcraftUnleashed.client.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.client.llm.EndpointProbe
import org.mindcraftce.mindcraftUnleashed.core.voice.Pcm
import org.mindcraftce.mindcraftUnleashed.core.voice.SpeechProviders
import org.mindcraftce.mindcraftUnleashed.core.voice.SttQueue
import java.util.Base64

object VoiceProbe {
    const val PHRASE = "Hello! I can hear you, and you can hear me."
    private const val PREVIEW_RATE = 24_000

    suspend fun run(which: String, cfg: VoiceConfig): JsonObject {
        val endpoint = if (which == "tts") cfg.tts else cfg.stt
        fun failed(error: String, latencyMs: Long? = null) = buildJsonObject {
            put("ok", false)
            put("error", EndpointProbe.scrub(error, endpoint.apiKey))
            latencyMs?.let { put("latencyMs", it) }
        }
        val problem = SpeechProviders.problem(endpoint)
        if (problem != null) return failed(problem)
        var started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000
        return try {
            withTimeout(endpoint.timeoutSeconds * 2_000L + 5_000) {
                if (which == "tts") {
                    val pcm = SpeechProviders.tts(cfg.tts)!!.synthesize(PHRASE)
                    val wav = Pcm.toWav(Pcm.resample(pcm, Pcm.SAMPLE_RATE, PREVIEW_RATE), PREVIEW_RATE)
                    buildJsonObject {
                        put("ok", true)
                        put("latencyMs", elapsed())
                        put("reply", (pcm.size.toDouble() / Pcm.SAMPLE_RATE).fixed(1) + "s of speech")
                        put("audio", "data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav))
                    }
                } else {
                    val tts = SpeechProviders.tts(cfg.tts)
                    val pcm = tts?.synthesize(PHRASE) ?: Pcm.silence(1_000)
                    started = System.nanoTime()
                    val wav = Pcm.toWav(Pcm.resample(pcm, Pcm.SAMPLE_RATE, SttQueue.STT_RATE), SttQueue.STT_RATE)
                    val text = SpeechProviders.stt(cfg.stt)!!.transcribe(wav, null)
                    buildJsonObject {
                        put("ok", true)
                        put("latencyMs", elapsed())
                        put("reply", if (tts == null) "answered (no TTS endpoint to speak a test line)" else text.ifBlank { "(heard nothing)" })
                        if (tts != null) put("expected", PHRASE)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            failed("no answer in time", elapsed())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e.message ?: e.toString(), elapsed())
        }
    }
}
