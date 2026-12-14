package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

interface VoiceHost {
    val voiceConfig: VoiceConfig
    val scope: CoroutineScope
    fun playerName(id: UUID): String?
    fun selfId(): UUID?
    fun knownNames(): List<String>
    // distances in blocks to loaded players in the same dimension
    fun playerDistances(): Map<String, Double>
    // returns null if unsure
    suspend fun meaningful(t: Transcript): Boolean?
    fun intercept(t: Transcript): Intercepted?
    fun deliver(batch: List<Transcript>)
    fun event(type: String, data: Map<String, Any?>)
}

data class Intercepted(val consumed: Boolean, val text: String?, val by: String)

class VoiceService(
    private val host: VoiceHost,
    private val transports: VoiceTransportSource = VoiceTransports,
    private val sttFactory: (VoiceConfig) -> SpeechToText? = { SpeechProviders.stt(it.stt) },
    private val ttsFactory: (VoiceConfig) -> TextToSpeech? = { SpeechProviders.tts(it.tts) },
    private val clock: () -> Long = System::currentTimeMillis,
    pacer: VoiceOutput.Pacer = VoiceOutput.Pacer.REAL,
) {
    private val logger = LoggerFactory.getLogger("MindcraftVoice")
    private val cfg get() = host.voiceConfig

    // rebuilt when the dashboard changes the endpoint
    private val sttMemo = Memo(sttFactory) { it.stt }
    private val ttsMemo = Memo(ttsFactory) { it.tts }
    private val stt get() = sttMemo.get(cfg)
    private val tts get() = ttsMemo.get(cfg)
    private val batcher = TranscriptBatcher { cfg.batchWindowMs }
    private val started = ConcurrentHashMap.newKeySet<String>()
    private val lastVoiceFrom = ConcurrentHashMap<String, Long>()
    private val lastTextFrom = ConcurrentHashMap<String, Long>()
    private val lastLineOf = ConcurrentHashMap<String, String>()
    private var ticker: Job? = null
    private val onTransport: (VoiceTransport) -> Unit = { attach(it) }

    val router = SpeakerRouter({ cfg }, host::playerName, host::selfId, object : SpeakerRouter.Listener {
        override fun onStart(speaker: Speaker, line: String?, distance: Double?) {
            if (cfg.bargeIn) output.bargeIn()
            host.event("voiceStart", mapOf("speaker" to speaker.name, "uuid" to speaker.playerId?.toString(),
                "kind" to speaker.kind.name.lowercase(), "transport" to speaker.transport, "line" to line, "distance" to distance))
        }

        override fun onEnd(speaker: Speaker, durationMs: Long) =
            host.event("voiceEnd", mapOf("speaker" to speaker.name, "uuid" to speaker.playerId?.toString(), "durationMs" to durationMs))

        override fun onUtterance(utterance: Utterance) {
            // quiet noise makes stt hallucinate
            val voiced = VoiceFilter.voicedMs(utterance.pcm, cfg.segmenter.voicedRms)
            if (voiced < cfg.segmenter.minVoicedMs) {
                host.event("voiceDropped", mapOf("speaker" to utterance.speaker.name, "uuid" to utterance.speaker.playerId?.toString(),
                    "text" to "", "reason" to "too little voice (${voiced} of ${utterance.durationMs} ms loud enough)",
                    "levels" to levels(utterance)))
                return
            }
            queue.submit(utterance)
        }
    }, clock)

    private val queue = SttQueue(host.scope, cfg.maxConcurrentStt, { cfg.maxQueuedPerSpeaker }, { stt }, ::sttPrompt,
        onTranscript = ::onTranscript,
        onError = { u, why -> logger.warn("Voice: could not transcribe {} ({} ms): {}", u.speaker.name, u.durationMs, why) })

    val output = VoiceOutput(host.scope, ::speakingTransport, { tts }, object : VoiceOutput.Listener {
        override fun onStart(item: VoiceOutput.Item) = host.event("speechStart", mapOf("id" to item.id, "text" to item.text,
            "source" to item.source, "priority" to item.priority.name.lowercase(), "line" to item.line))

        override fun onDone(item: VoiceOutput.Item, interrupted: Boolean, error: String?) {
            error?.let { logger.warn("Voice: item {} not spoken: {}", item.id, it) }
            host.event("speechDone", mapOf("id" to item.id, "interrupted" to interrupted, "error" to error, "source" to item.source))
        }
    }, pacer)

    val enabled get() = cfg.enabled

    fun start() {
        if (!cfg.enabled) return
        transports.all().forEach(::attach)
        transports.onRegistered(onTransport)
        output.start()
        if (ticker?.isActive != true) ticker = host.scope.launch {
            while (isActive) {
                delay(TICK_MS)
                tick()
            }
        }
        if (transports.all().isEmpty()) logger.info("Voice on, but no voice-chat adapter is installed; the bot stays text-only")
        if (stt == null && cfg.listen != "off") logger.warn("Voice: no speech-to-text endpoint (voice.stt); players are not transcribed")
        if (tts == null) logger.warn("Voice: no text-to-speech endpoint (voice.tts); the bot cannot talk")
    }

    fun stop() {
        transports.removeListener(onTransport)
        ticker?.cancel()
        output.stop()
        transports.all().filter { it.id in started }.forEach { runCatching { it.stop() } }
        started.clear()
    }

    fun reconfigure(old: VoiceConfig) {
        if (old.enabled && !cfg.enabled) stop()
        else if (!old.enabled && cfg.enabled) start()
    }

    fun tick() {
        router.poll()
        batcher.drainDue(clock()).takeIf { it.isNotEmpty() }?.let(host::deliver)
    }

    private fun attach(t: VoiceTransport) {
        if (!started.add(t.id)) return
        try {
            t.start(router.sink(t.id))
            logger.info("Voice: transport '{}' attached ({})", t.id, t.capabilities.joinToString())
        } catch (e: Exception) {
            started.remove(t.id)
            logger.warn("Voice: transport '{}' failed to start: {}", t.id, e.toString())
        }
    }

    private fun levels(u: Utterance): String {
        val peak = Pcm.frames(u.pcm).maxOfOrNull { Pcm.rms(it) } ?: 0.0
        return "${u.durationMs} ms, ${VoiceFilter.voicedMs(u.pcm, cfg.segmenter.voicedRms)} ms voiced, peak rms ${peak.toInt()}"
    }

    private suspend fun onTranscript(t: Transcript) {
        val name = t.speaker.name
        val junk = VoiceFilter.junkReason(t.text) ?: "the model heard no speech".takeIf { t.noSpeech }
            ?: "not a clear message (decision model)".takeIf { host.meaningful(t) == false }
        if (junk != null) {
            host.event("voiceDropped", mapOf("speaker" to name, "uuid" to t.speaker.playerId?.toString(), "text" to t.text, "reason" to junk,
                "levels" to levels(t.utterance)))
            return
        }
        lastVoiceFrom[name.lowercase()] = clock()
        t.utterance.line?.let { lastLineOf[name.lowercase()] = it }
        val answer = host.intercept(t)
        host.event("voice", mapOf("speaker" to name, "uuid" to t.speaker.playerId?.toString(), "kind" to t.speaker.kind.name.lowercase(),
            "transport" to t.speaker.transport, "line" to t.utterance.line, "text" to t.text, "startedAt" to t.utterance.startedAt,
            "endedAt" to t.utterance.endedAt, "distance" to t.utterance.distance, "overlapsWith" to t.utterance.overlapsWith,
            "levels" to levels(t.utterance),
            "consumedBy" to answer?.takeIf { it.consumed }?.by))
        if (answer?.consumed == true) return
        val text = answer?.text?.takeIf { it.isNotBlank() }
        batcher.add(if (text != null) Transcript(t.utterance, text) else t, clock())
    }

    private fun sttPrompt(): String? = host.knownNames().takeIf { it.isNotEmpty() }?.let { "Minecraft. Players: ${it.joinToString(", ")}." }

    fun speakingTransport(): VoiceTransport? {
        val all = transports.all().filter { it.id in started && it.connected && VoiceTransport.Capability.SEND in it.capabilities }
        return if (cfg.transport == "auto") all.firstOrNull() else all.firstOrNull { it.id == cfg.transport }
    }

    val canSpeak get() = cfg.enabled && tts != null && speakingTransport() != null

    fun noteTextChat(sender: String) {
        lastTextFrom[sender.lowercase()] = clock()
    }

    enum class Reply(val chat: Boolean, val voice: Boolean) { CHAT(true, false), VOICE(false, true), BOTH(true, true) }

    fun replyChannel(target: String?): Reply {
        if (!canSpeak) return Reply.CHAT
        return when (cfg.reply) {
            "voice" -> Reply.VOICE
            "both" -> Reply.BOTH
            "chat" -> Reply.CHAT
            "mirror" -> {
                val now = clock()
                val voiceAt = if (target != null) lastVoiceFrom[target.lowercase()] ?: 0L else lastVoiceFrom.values.maxOrNull() ?: 0L
                val textAt = if (target != null) lastTextFrom[target.lowercase()] ?: 0L else lastTextFrom.values.maxOrNull() ?: 0L
                if (voiceAt > textAt && now - voiceAt < MIRROR_WINDOW_MS) Reply.VOICE else Reply.CHAT
            }
            else -> {
                val distances = host.playerDistances()
                fun near(d: Double?) = d != null && d <= cfg.replyDistance
                if (target != null) {
                    if (near(distances.entries.firstOrNull { it.key.equals(target, ignoreCase = true) }?.value)) Reply.VOICE else Reply.CHAT
                } else {
                    val anyNear = distances.values.any { near(it) }
                    val anyFar = distances.isEmpty() || distances.values.any { !near(it) }
                    when {
                        anyNear && anyFar -> Reply.BOTH
                        anyNear -> Reply.VOICE
                        else -> Reply.CHAT
                    }
                }
            }
        }
    }

    fun replyLine(target: String?): String? {
        val line = target?.let { lastLineOf[it.lowercase()] } ?: return null
        return line.takeIf { speakingTransport()?.lines?.contains(it) == true }
    }

    fun say(text: String, priority: VoiceOutput.Priority, line: String?, source: String): Long {
        val t = speakingTransport() ?: return -1
        return output.say(text, priority, line?.takeIf { it in t.lines }, source)
    }

    fun play(pcm48k: ShortArray, priority: VoiceOutput.Priority, line: String?, source: String): Long {
        val t = speakingTransport() ?: return -1
        return output.play(pcm48k, priority, line?.takeIf { it in t.lines }, source)
    }

    fun status(): Map<String, Any?> = mapOf(
        "enabled" to cfg.enabled,
        "transports" to transports.all().map { mapOf("id" to it.id, "connected" to it.connected, "lines" to it.lines) },
        "speakingOn" to speakingTransport()?.id,
        "listen" to (cfg.enabled && cfg.listen != "off" && stt != null),
        "speak" to canSpeak,
        "speakers" to router.speakers().map { mapOf("speaker" to it.speaker.name, "uuid" to it.speaker.playerId?.toString(),
            "speaking" to it.speaking, "lastHeardMs" to it.lastHeardMs, "lines" to it.lines.toList()) },
        "botSpeaking" to output.isSpeaking,
        "backlog" to queue.backlog(),
    )

    private class Memo<T>(private val make: (VoiceConfig) -> T?, private val key: (VoiceConfig) -> Any) {
        @Volatile private var last: Pair<Any, T?>? = null

        fun get(c: VoiceConfig): T? {
            val k = key(c)
            last?.let { if (it.first == k) return it.second }
            return make(c).also { last = k to it }
        }
    }

    companion object {
        const val TICK_MS = 50L
        const val MIRROR_WINDOW_MS = 120_000L
    }
}
