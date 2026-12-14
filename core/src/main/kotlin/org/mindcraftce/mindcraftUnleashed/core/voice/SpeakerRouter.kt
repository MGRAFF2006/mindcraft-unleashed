package org.mindcraftce.mindcraftUnleashed.core.voice

import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Speaker(
    val key: UUID,
    val playerId: UUID?,
    val name: String,
    val kind: VoiceStream.Kind,
    val transport: String,
)

class Utterance(
    val speaker: Speaker,
    val line: String?,
    val distance: Double?,
    val pcm: ShortArray,
    val startedAt: Long,
    val endedAt: Long,
    val overlapsWith: List<String>,
) {
    val durationMs get() = endedAt - startedAt

    fun merge(next: Utterance) = Utterance(speaker, next.line ?: line, next.distance ?: distance,
        Pcm.concat(listOf(pcm, Pcm.silence(200), next.pcm)), startedAt, next.endedAt, (overlapsWith + next.overlapsWith).distinct())
}

// splits incoming frames into per-speaker utterances
// listener callbacks run on the caller's audio thread so only queue work there
class SpeakerRouter(
    private val settings: () -> VoiceConfig,
    private val nameOf: (UUID) -> String?,
    private val selfId: () -> UUID?,
    private val listener: Listener,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Listener {
        fun onStart(speaker: Speaker, line: String?, distance: Double?)
        fun onEnd(speaker: Speaker, durationMs: Long)
        fun onUtterance(utterance: Utterance)
    }

    data class Snapshot(val speaker: Speaker, val speaking: Boolean, val lastHeardMs: Long, val lines: Set<String>)

    private class Track(val speaker: Speaker) {
        var name = speaker.name
        var accepted = true
        val openStreams = HashSet<UUID>()
        var primary: UUID? = null
        val lines = LinkedHashSet<String>()
        val frames = ArrayList<ShortArray>()
        var speaking = false
        var startedAt = 0L
        var segmentStart = 0L
        var lastFrameAt = 0L
        var line: String? = null
        var distance: Double? = null
    }

    private data class Spoken(val key: UUID, val name: String, val start: Long, val end: Long)

    private val tracks = ConcurrentHashMap<UUID, Track>()
    private val recent = ArrayDeque<Spoken>()
    private val ignored = ConcurrentHashMap.newKeySet<String>()

    fun ignore(name: String, on: Boolean) {
        if (on) ignored += name.lowercase() else ignored -= name.lowercase()
        tracks.values.forEach { t -> synchronized(t) { t.accepted = accepts(t.speaker, t.name, null) } }
    }

    fun sink(transport: String) = object : VoiceSink {
        override fun onFrame(stream: VoiceStream, pcm: ShortArray) = frame(transport, stream, pcm)
        override fun onStreamClosed(stream: VoiceStream) = closed(transport, stream)
    }

    fun frame(transport: String, stream: VoiceStream, pcm: ShortArray) {
        val cfg = settings()
        if (cfg.listen == "off" || (stream.speakerId != null && stream.speakerId == selfId())) return
        if (stream.kind == VoiceStream.Kind.OTHER && !cfg.listenToOther) return
        val key = stream.speakerId ?: stream.streamId
        val track = tracks.computeIfAbsent(key) {
            val name = stream.speakerId?.let(nameOf) ?: stream.speakerId?.toString()?.take(8) ?: "audio-${stream.streamId.toString().takeLast(8)}"
            Track(Speaker(key, stream.speakerId, name, stream.kind, transport))
        }
        val now = clock()
        synchronized(track) {
            if (!track.speaking) {
                stream.speakerId?.let(nameOf)?.let { track.name = it }
                track.accepted = accepts(track.speaker, track.name, stream.distance)
            }
            if (!track.accepted) return
            track.openStreams += stream.streamId
            // proximity + group can send at the same time, stick to one primary stream while it's active
            if (track.primary != stream.streamId && track.primary != null && now - track.lastFrameAt < SAME_VOICE_GAP_MS) return
            track.primary = stream.streamId
            stream.line?.let { track.lines += it }
            track.line = stream.line ?: track.line
            track.distance = stream.distance
            track.lastFrameAt = now
            if (!track.speaking) {
                track.speaking = true
                track.startedAt = now
                track.segmentStart = now
                listener.onStart(speakerOf(track), track.line, track.distance)
            }
            track.frames += pcm
            if (track.frames.size * Pcm.FRAME_MS >= cfg.segmenter.maxUtteranceMs) {
                cut(track, now)
                track.segmentStart = now
            }
        }
    }

    fun closed(transport: String, stream: VoiceStream) {
        val track = tracks[stream.speakerId ?: stream.streamId] ?: return
        synchronized(track) {
            track.openStreams -= stream.streamId
            if (track.speaking && track.openStreams.isEmpty()) end(track, clock())
        }
    }

    fun poll() {
        val now = clock()
        val silence = settings().segmenter.endSilenceMs
        for ((key, track) in tracks) synchronized(track) {
            if (track.speaking && now - track.lastFrameAt >= silence) end(track, now)
            if (!track.speaking && now - track.lastFrameAt > IDLE_FORGET_MS) tracks.remove(key)
        }
    }

    fun speakers(): List<Snapshot> {
        val now = clock()
        return tracks.values.map { t -> synchronized(t) { Snapshot(speakerOf(t), t.speaking, now - t.lastFrameAt, t.lines.toSet()) } }
            .sortedBy { it.lastHeardMs }
    }

    fun speakingNow(): List<String> = speakers().filter { it.speaking }.map { it.speaker.name }

    private fun accepts(speaker: Speaker, name: String, distance: Double?): Boolean {
        val cfg = settings()
        val lower = name.lowercase()
        if (distance != null && distance > cfg.maxDistance) return false
        if (lower in ignored || cfg.ignore.any { it.equals(name, ignoreCase = true) }) return false
        if (cfg.listen == "allow" && cfg.allow.none { it.equals(name, ignoreCase = true) }) return false
        return speaker.kind == VoiceStream.Kind.PLAYER || cfg.listenToOther
    }

    private fun speakerOf(t: Track) = t.speaker.copy(name = t.name)

    private fun end(track: Track, now: Long) {
        cut(track, now)
        track.speaking = false
        track.openStreams.clear()
        track.primary = null
        listener.onEnd(speakerOf(track), track.lastFrameAt + Pcm.FRAME_MS - track.startedAt)
    }

    private fun cut(track: Track, now: Long) {
        val frames = track.frames.toList()
        track.frames.clear()
        val cfg = settings().segmenter
        val loud = frames.indices.filter { Pcm.rms(frames[it]) >= cfg.silenceRms }
        if (loud.isEmpty()) return
        val first = loud.first()
        val last = loud.last()
        val kept = frames.subList(first, last + 1)
        if (kept.size * Pcm.FRAME_MS < cfg.minUtteranceMs) return
        val start = track.segmentStart + first * Pcm.FRAME_MS
        val end = start + kept.size * Pcm.FRAME_MS
        val speaker = speakerOf(track)
        val overlaps = synchronized(recent) {
            while (recent.isNotEmpty() && now - recent.first().end > OVERLAP_MEMORY_MS) recent.removeFirst()
            val others = recent.filter { it.key != speaker.key && it.start < end && it.end > start }.map { it.name } +
                tracks.values.filter { it !== track && it.speaking && it.startedAt < end }.map { it.name }
            recent.addLast(Spoken(speaker.key, speaker.name, start, end))
            others.distinct()
        }
        listener.onUtterance(Utterance(speaker, track.line, track.distance, Pcm.concat(kept), start, end, overlaps))
    }

    companion object {
        private const val IDLE_FORGET_MS = 60_000L
        private const val OVERLAP_MEMORY_MS = 30_000L
        private const val SAME_VOICE_GAP_MS = 200L
    }
}
