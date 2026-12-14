package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.channels.Channel

// priority queue for brain wakes that merges same-reason wakes to the latest timestamp
internal class WakeQueue {
    private val lock = Any()
    private val pending = HashMap<String, Long>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    fun offer(reason: String, timestamp: Long) {
        synchronized(lock) {
            val prev = pending[reason]
            if (prev == null || timestamp > prev) pending[reason] = timestamp
            signal.trySend(Unit)
        }
    }

    fun poll(): String? = synchronized(lock) {
        val best = pending.entries.minWithOrNull(
            compareBy<Map.Entry<String, Long>> { priorityOf(it.key) }.thenBy { it.value }
        ) ?: return null
        pending.remove(best.key)
        "${best.key}@${best.value}"
    }

    suspend fun receive(): String {
        while (true) {
            poll()?.let { return it }
            signal.receive()
        }
    }

    fun clear() {
        synchronized(lock) {
            pending.clear()
            while (signal.tryReceive().isSuccess) continue
        }
    }

    companion object {
        private val PRIORITIES = mapOf(
            "player" to 0,
            "task_error" to 1,
            "event" to 2,
            "task_turn_end" to 3,
            Brain.TURN_BUDGET to 4,
            "idle" to 5,
            "checkin" to 6,
            "drive" to 7
        )

        fun priorityOf(reason: String): Int = PRIORITIES[reason] ?: PRIORITIES.size
    }
}
