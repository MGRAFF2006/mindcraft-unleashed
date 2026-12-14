package org.mindcraftce.mindcraftUnleashed.core.voice

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

// voice chat mod adapter, audio is 48khz mono 16-bit pcm in 20ms frames (Pcm.FRAME samples)
interface VoiceTransport {
    val id: String
    val capabilities: Set<Capability>
    val connected: Boolean
    // output lines like "proximity", "whisper" or "group", first is default
    val lines: List<String>

    fun start(sink: VoiceSink)
    fun send(frame: ShortArray, line: String?)
    fun endOfSpeech(line: String?)
    fun stop()

    enum class Capability {
        PER_SPEAKER,
        SEND,
        DISTANCE,
    }
}

// called on audio threads, must not block
interface VoiceSink {
    fun onFrame(stream: VoiceStream, pcm: ShortArray)
    fun onStreamClosed(stream: VoiceStream)
}

data class VoiceStream(
    val streamId: UUID,
    val speakerId: UUID?,
    val kind: Kind,
    val line: String?,
    val distance: Double?,
) {
    enum class Kind { PLAYER, OTHER }
}

interface VoiceTransportSource {
    fun all(): List<VoiceTransport>
    fun onRegistered(listener: (VoiceTransport) -> Unit)
    fun removeListener(listener: (VoiceTransport) -> Unit)

    companion object {
        fun of(vararg transports: VoiceTransport): VoiceTransportSource = object : VoiceTransportSource {
            private val list = transports.toList()
            override fun all() = list
            override fun onRegistered(listener: (VoiceTransport) -> Unit) = Unit
            override fun removeListener(listener: (VoiceTransport) -> Unit) = Unit
        }
    }
}

object VoiceTransports : VoiceTransportSource {
    private val all = CopyOnWriteArrayList<VoiceTransport>()
    private val listeners = CopyOnWriteArrayList<(VoiceTransport) -> Unit>()

    fun register(transport: VoiceTransport) {
        all.removeIf { it.id == transport.id }
        all += transport
        listeners.forEach { it(transport) }
    }

    fun unregister(id: String) {
        all.removeIf { it.id == id }
    }

    override fun all(): List<VoiceTransport> = all.toList()

    override fun onRegistered(listener: (VoiceTransport) -> Unit) {
        listeners += listener
    }

    override fun removeListener(listener: (VoiceTransport) -> Unit) {
        listeners -= listener
    }
}
