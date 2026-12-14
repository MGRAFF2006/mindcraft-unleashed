package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.yield
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin

fun tone(hz: Int, ms: Long, amp: Double = 8000.0): ShortArray =
    ShortArray((Pcm.SAMPLE_RATE * ms / 1000).toInt()) { i -> (sin(2 * PI * hz * i / Pcm.SAMPLE_RATE) * amp).toInt().toShort() }

fun loudFrame(hz: Int = 440) = tone(hz, Pcm.FRAME_MS)
fun quietFrame() = ShortArray(Pcm.FRAME)

class FakeTransport(
    override val id: String,
    override var connected: Boolean = true,
    override val lines: List<String> = listOf("proximity", "whisper"),
    override val capabilities: Set<VoiceTransport.Capability> = setOf(VoiceTransport.Capability.PER_SPEAKER, VoiceTransport.Capability.SEND),
) : VoiceTransport {
    lateinit var sink: VoiceSink
    val sent = CopyOnWriteArrayList<Pair<String?, ShortArray>>()
    val ends = CopyOnWriteArrayList<String?>()
    override fun start(sink: VoiceSink) { this.sink = sink }
    override fun send(frame: ShortArray, line: String?) { sent += line to frame }
    override fun endOfSpeech(line: String?) { ends += line }
    override fun stop() {}
}

fun player(id: UUID, line: String = "proximity", stream: UUID = id, distance: Double? = 5.0) =
    VoiceStream(stream, id, VoiceStream.Kind.PLAYER, line, distance)

class VirtualPacer : VoiceOutput.Pacer {
    @Volatile var now = 0L
    val waits = CopyOnWriteArrayList<Long>()
    override fun nowNanos() = now
    override suspend fun waitUntil(nanos: Long) {
        waits += nanos
        if (nanos > now) now = nanos
        yield()
    }
}

class RecordingHost(override val scope: CoroutineScope, var config: VoiceConfig = VoiceConfig(enabled = true)) : VoiceHost {
    val names = HashMap<UUID, String>()
    val delivered = CopyOnWriteArrayList<List<Transcript>>()
    val events = CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
    var interceptor: (Transcript) -> Intercepted? = { null }
    override val voiceConfig get() = config
    override fun playerName(id: UUID) = names[id]
    override fun selfId(): UUID? = null
    override fun knownNames() = names.values.toList()
    var distances: Map<String, Double> = emptyMap()
    override fun playerDistances() = distances
    override fun intercept(t: Transcript) = interceptor(t)
    var judge: (Transcript) -> Boolean? = { null }
    override suspend fun meaningful(t: Transcript) = judge(t)
    override fun deliver(batch: List<Transcript>) { delivered += batch }
    override fun event(type: String, data: Map<String, Any?>) { events += type to data }
}
