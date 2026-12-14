package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.UUID

class Transcript(val utterance: Utterance, val text: String, val noSpeech: Boolean = false) {
    val speaker get() = utterance.speaker
}

class SttQueue(
    private val scope: CoroutineScope,
    maxConcurrent: Int,
    private val maxQueued: () -> Int,
    private val stt: () -> SpeechToText?,
    private val prompt: () -> String?,
    private val onTranscript: suspend (Transcript) -> Unit,
    private val onError: (Utterance, String) -> Unit,
) {
    private class Lane {
        val waiting = ArrayDeque<Utterance>()
        var running = false
    }

    private val permits = Semaphore(maxConcurrent.coerceAtLeast(1))
    private val lanes = HashMap<UUID, Lane>()

    fun submit(u: Utterance) {
        val lane: Lane
        synchronized(lanes) {
            lane = lanes.getOrPut(u.speaker.key) { Lane() }
            if (lane.waiting.size >= maxQueued().coerceAtLeast(1) && lane.waiting.size >= 2) {
                val first = lane.waiting.removeFirst()
                lane.waiting.addFirst(first.merge(lane.waiting.removeFirst()))
            }
            lane.waiting.addLast(u)
            if (lane.running) return
            lane.running = true
        }
        scope.launch { drain(lane) }
    }

    fun backlog(): Map<String, Int> = synchronized(lanes) {
        lanes.values.flatMap { it.waiting }.groupingBy { it.speaker.name }.eachCount()
    }

    private suspend fun drain(lane: Lane) {
        while (true) {
            val u = synchronized(lanes) {
                val next = lane.waiting.removeFirstOrNull()
                if (next == null) {
                    lane.running = false
                    return
                }
                next
            }
            val provider = stt()
            if (provider == null) {
                onError(u, "no speech-to-text endpoint configured")
                continue
            }
            try {
                val heard = permits.withPermit {
                    provider.transcribeDetailed(Pcm.toWav(Pcm.resample(u.pcm, Pcm.SAMPLE_RATE, STT_RATE), STT_RATE), prompt())
                }
                if (heard.text.isNotBlank()) onTranscript(Transcript(u, heard.text, heard.noSpeech))
            } catch (e: CancellationException) {
                synchronized(lanes) { lane.running = false }
                throw e
            } catch (e: Exception) {
                onError(u, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    companion object {
        const val STT_RATE = 16_000
    }
}

class TranscriptBatcher(private val windowMs: () -> Long) {
    private val pending = ArrayList<Transcript>()
    private var firstAt = 0L

    fun add(t: Transcript, now: Long) = synchronized(pending) {
        if (pending.isEmpty()) firstAt = now
        pending += t
    }

    fun drainDue(now: Long): List<Transcript> = synchronized(pending) {
        if (pending.isEmpty() || now - firstAt < windowMs()) return emptyList()
        pending.sortedBy { it.utterance.startedAt }.also { pending.clear() }
    }
}
