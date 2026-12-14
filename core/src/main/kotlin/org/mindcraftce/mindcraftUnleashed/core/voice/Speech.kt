package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.config.SpeechEndpoint
import org.mindcraftce.mindcraftUnleashed.core.double
import org.mindcraftce.mindcraftUnleashed.core.str
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

interface SpeechToText {
    // expects 16khz mono wav
    suspend fun transcribe(wav: ByteArray, prompt: String?): String

    suspend fun transcribeDetailed(wav: ByteArray, prompt: String?): Heard = Heard(transcribe(wav, prompt), false)
}

data class Heard(val text: String, val noSpeech: Boolean)

interface TextToSpeech {
    // returns 48khz mono pcm
    suspend fun synthesize(text: String): ShortArray
}

object SpeechProviders {
    fun stt(cfg: SpeechEndpoint): SpeechToText? = when {
        cfg.model.isBlank() -> null
        cfg.provider == "openai-compatible" -> OpenAiCompatibleSpeech(cfg)
        else -> null
    }

    fun tts(cfg: SpeechEndpoint): TextToSpeech? = when {
        cfg.model.isBlank() -> null
        cfg.provider == "openai-compatible" -> OpenAiCompatibleSpeech(cfg)
        else -> null
    }

    fun problem(cfg: SpeechEndpoint): String? = when {
        cfg.provider != "openai-compatible" -> "provider '${cfg.provider}' is not supported (openai-compatible)"
        cfg.model.isBlank() -> "no model set"
        else -> null
    }
}

class OpenAiCompatibleSpeech(private val cfg: SpeechEndpoint) : SpeechToText, TextToSpeech {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()
    private val base = cfg.baseUrl.trimEnd('/')

    // fall back to plain json after a 400 on endpoints without verbose_json (like gpt-4o-transcribe)
    @Volatile private var verbose = true

    override suspend fun transcribe(wav: ByteArray, prompt: String?): String = transcribeDetailed(wav, prompt).text

    override suspend fun transcribeDetailed(wav: ByteArray, prompt: String?): Heard {
        val json = if (verbose) {
            runCatching { request(wav, prompt, "verbose_json") }.getOrElse { e ->
                if (e is CancellationException) throw e
                if (e.message?.startsWith("400") != true) throw e
                verbose = false
                request(wav, prompt, "json")
            }
        } else request(wav, prompt, "json")
        val text = (json.first?.str("text") ?: json.second).trim()
        val segments = (json.first?.get("segments") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val rated = segments.mapNotNull { seg ->
            val noSpeech = seg.double("no_speech_prob") ?: return@mapNotNull null
            noSpeech > 0.6 && (seg.double("avg_logprob") ?: 0.0) < -1.0
        }
        return Heard(text, rated.isNotEmpty() && rated.all { it })
    }

    private suspend fun request(wav: ByteArray, prompt: String?, format: String): Pair<JsonObject?, String> {
        val boundary = "----mindcraft" + UUID.randomUUID().toString().replace("-", "")
        val body = ByteArrayOutputStream()
        fun field(name: String, value: String) =
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        field("model", cfg.model)
        field("response_format", format)
        cfg.language?.takeIf { it.isNotBlank() }?.let { field("language", it) }
        prompt?.takeIf { it.isNotBlank() }?.let { field("prompt", it) }
        body.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        body.write(wav)
        body.write("\r\n--$boundary--\r\n".toByteArray())
        val text = String(post("$base/audio/transcriptions", "multipart/form-data; boundary=$boundary", body.toByteArray()))
        return runCatching { LenientJson.parseToJsonElement(text) as? JsonObject }.getOrNull() to text
    }

    override suspend fun synthesize(text: String): ShortArray {
        val request = buildJsonObject {
            put("model", cfg.model)
            put("input", text)
            put("voice", cfg.voice.ifBlank { "alloy" })
            cfg.language?.takeIf { it.isNotBlank() }?.let { put("language", it) }
            put("response_format", "wav")
        }
        val audio = Pcm.fromWav(post("$base/audio/speech", "application/json", Json.encodeToString(JsonObject.serializer(), request).toByteArray()))
        return Pcm.resample(audio.pcm, audio.rate, Pcm.SAMPLE_RATE)
    }

    private suspend fun post(url: String, contentType: String, body: ByteArray): ByteArray {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(cfg.timeoutSeconds.toLong()))
            .header("Content-Type", contentType)
            .apply { if (cfg.apiKey.isNotBlank()) header("Authorization", "Bearer ${cfg.apiKey}") }
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val response = runInterruptible(Dispatchers.IO) { http.send(request, HttpResponse.BodyHandlers.ofByteArray()) }
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("${response.statusCode()} from $url: ${String(response.body()).take(300)}")
        }
        return response.body()
    }
}
