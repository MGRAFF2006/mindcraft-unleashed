package org.mindcraftce.mindcraftUnleashed.core.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

class VoiceOutput(
    private val scope: CoroutineScope,
    private val transport: () -> VoiceTransport?,
    private val tts: () -> TextToSpeech?,
    private val listener: Listener,
    private val pacer: Pacer = Pacer.REAL,
) {
    enum class Priority {
        NORMAL, IMPORTANT, INTERRUPT;

        companion object {
            fun parse(s: String?) = entries.firstOrNull { it.name.equals(s?.trim(), ignoreCase = true) } ?: NORMAL
        }
    }

    class Item(val id: Long, val text: String?, val clip: ShortArray?, val priority: Priority, val line: String?, val source: String, val queuedAt: Long)

    interface Listener {
        fun onStart(item: Item)
        fun onDone(item: Item, interrupted: Boolean, error: String?)
    }

    interface Pacer {
        fun nowNanos(): Long
        suspend fun waitUntil(nanos: Long)

        companion object {
            val REAL = object : Pacer {
                override fun nowNanos() = System.nanoTime()
                override suspend fun waitUntil(nanos: Long) {
                    val ms = (nanos - System.nanoTime()) / 1_000_000
                    if (ms > 0) delay(ms)
                }
            }
        }
    }

    private val ids = AtomicLong()
    private val queue = ArrayDeque<Item>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var current: Item? = null
    @Volatile private var skipCurrent = false
    private var worker: Job? = null

    val isSpeaking get() = current != null
    val currentItem get() = current

    fun start() {
        if (worker?.isActive == true) return
        worker = scope.launch { run() }
    }

    fun stop() {
        worker?.cancel()
        worker = null
        synchronized(queue) { queue.clear() }
        skipCurrent = true
    }

    // returns item id or -1 if the IMPORTANT queue is full
    fun say(text: String, priority: Priority, line: String?, source: String) = enqueue(text, null, priority, line, source)

    // expects 48khz mono pcm
    fun play(clip: ShortArray, priority: Priority, line: String?, source: String) = enqueue(null, clip, priority, line, source)

    fun cancel(id: Long? = null) {
        synchronized(queue) {
            if (id == null) queue.clear() else queue.removeAll { it.id == id }
        }
        if (id == null || current?.id == id) skipCurrent = true
    }

    fun bargeIn() {
        if (current?.priority == Priority.NORMAL) skipCurrent = true
    }

    private fun enqueue(text: String?, clip: ShortArray?, priority: Priority, line: String?, source: String): Long {
        val item = Item(ids.incrementAndGet(), text, clip, priority, line, source, pacer.nowNanos())
        synchronized(queue) {
            when (priority) {
                Priority.INTERRUPT -> {
                    queue.addFirst(item)
                    skipCurrent = current != null
                }
                Priority.IMPORTANT -> {
                    if (queue.count { it.priority == Priority.IMPORTANT } >= MAX_IMPORTANT) return -1
                    val at = queue.indexOfFirst { it.priority == Priority.NORMAL }.let { if (it < 0) queue.size else it }
                    queue.add(at, item)
                }
                Priority.NORMAL -> {
                    queue.addLast(item)
                    while (queue.count { it.priority == Priority.NORMAL } > MAX_NORMAL) {
                        val stale = queue.firstOrNull { it.priority == Priority.NORMAL } ?: break
                        queue.remove(stale)
                        listener.onDone(stale, true, "dropped: queue full")
                    }
                }
            }
        }
        wake.trySend(Unit)
        return item.id
    }

    private fun next(): Item? {
        val now = pacer.nowNanos()
        synchronized(queue) {
            while (true) {
                val item = queue.removeFirstOrNull() ?: return null
                if (item.priority != Priority.NORMAL || now - item.queuedAt <= STALE_MS * 1_000_000) return item
                listener.onDone(item, true, "dropped: stale")
            }
        }
    }

    private suspend fun run() {
        while (true) {
            val item = next()
            if (item == null) {
                wake.receive()
                continue
            }
            current = item
            skipCurrent = false
            listener.onStart(item)
            var error: String? = null
            try {
                speak(item)
            } catch (e: CancellationException) {
                current = null
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            val interrupted = skipCurrent
            current = null
            listener.onDone(item, interrupted, error)
        }
    }

    private suspend fun speak(item: Item) {
        val t = transport() ?: throw IllegalStateException("no connected voice transport")
        try {
            if (item.clip != null) {
                send(t, item.clip, item.line)
                return
            }
            val engine = tts() ?: throw IllegalStateException("no text-to-speech endpoint configured")
            // synthesize the next sentence while this one plays
            val parts = sentences(item.text.orEmpty())
            var pending: Deferred<ShortArray>? = parts.firstOrNull()?.let { scope.async { engine.synthesize(it) } }
            for (i in parts.indices) {
                val audio = pending!!.await()
                pending = parts.getOrNull(i + 1)?.let { s -> scope.async { engine.synthesize(s) } }
                if (skipCurrent) {
                    pending?.cancel()
                    return
                }
                send(t, audio, item.line)
                if (skipCurrent) {
                    pending?.cancel()
                    return
                }
            }
        } finally {
            t.endOfSpeech(item.line)
        }
    }

    private suspend fun send(t: VoiceTransport, pcm: ShortArray, line: String?) {
        val start = pacer.nowNanos()
        for ((k, frame) in Pcm.frames(pcm).withIndex()) {
            if (skipCurrent) return
            pacer.waitUntil(start + k * Pcm.FRAME_MS * 1_000_000)
            t.send(frame, line)
        }
    }

    companion object {
        const val MAX_IMPORTANT = 8
        const val MAX_NORMAL = 4
        const val STALE_MS = 10_000L

        fun sentences(text: String): List<String> =
            Regex("""[^.!?]+(?:[.!?]+|$)""").findAll(text).map { it.value.trim() }.filter { it.isNotEmpty() }.toList()
                .ifEmpty { listOf(text.trim()).filter { it.isNotEmpty() } }
    }
}
