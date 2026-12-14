package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.Serializable

@Serializable
data class VoiceConfig(
    val enabled: Boolean = false,
    // "auto" picks the first connected transport, or pass a transport id
    val transport: String = "auto",
    // all, allow or off (speak only)
    val listen: String = "all",
    val allow: List<String> = emptyList(),
    val ignore: List<String> = emptyList(),
    val maxDistance: Double = 32.0,
    val listenToOther: Boolean = false,
    val stt: SpeechEndpoint = SpeechEndpoint(),
    val tts: SpeechEndpoint = SpeechEndpoint(),
    // nearby, mirror, voice, chat or both
    val reply: String = "nearby",
    val replyDistance: Double = 24.0,
    val bargeIn: Boolean = true,
    val maxConcurrentStt: Int = 3,
    val maxQueuedPerSpeaker: Int = 3,
    val batchWindowMs: Long = 1200,
    val segmenter: SegmenterConfig = SegmenterConfig()
)

@Serializable
data class SpeechEndpoint(
    val provider: String = "openai-compatible",
    val baseUrl: String = "https://api.openai.com/v1",
    val model: String = "",
    val apiKey: String = "",
    val voice: String = "",
    // optional iso-639-1 hint
    val language: String? = null,
    val timeoutSeconds: Int = 60
)

@Serializable
data class SegmenterConfig(
    val endSilenceMs: Long = 700,
    val minUtteranceMs: Long = 300,
    val maxUtteranceMs: Long = 15_000,
    // trims leading/trailing frames below this rms
    val silenceRms: Double = 250.0,
    // requires minVoicedMs of 20ms frames at or above this rms to send to stt
    val voicedRms: Double = 700.0,
    val minVoicedMs: Long = 200
)
