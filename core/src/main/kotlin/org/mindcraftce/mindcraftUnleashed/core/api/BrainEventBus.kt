package org.mindcraftce.mindcraftUnleashed.core.api

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellableContinuation
import kotlin.coroutines.resume

@Serializable
data class BrainEvent(
    val id: Long,
    val timestamp: Long,
    val type: String,
    val data: Map<String, String> = emptyMap()
)

enum class InterventionAction {
    RESUME, SKIP, ABORT, EXECUTE, INJECT
}

data class InterventionResult(
    val action: InterventionAction,
    val modifiedArgs: Map<String, Any?>? = null,
    val injectedMessage: String? = null
)

open class AgentEvents(private val replayLimit: Int = 500, private val transientTypes: Set<String> = emptySet()) {
    private val logger = LoggerFactory.getLogger("MindcraftEvents")
    private val idCounter = AtomicLong(0)
    private val subscribers = CopyOnWriteArrayList<(BrainEvent) -> Unit>()
    private val recentEvents = ArrayDeque<BrainEvent>(replayLimit)
    val isPaused = AtomicBoolean(false)

    internal data class Intervention(val id: String, val tool: String, val args: String)
    private data class Pending(val info: Intervention, val continuation: CancellableContinuation<InterventionResult>)
    private val pending = AtomicReference<Pending?>()
    internal val pendingIntervention: Intervention? get() = pending.get()?.info

    fun emit(type: String, data: Map<String, String> = emptyMap()) = emit(type, data, replay = true)

    fun emit(type: String, data: Map<String, String>, replay: Boolean) {
        val event = synchronized(recentEvents) {
            BrainEvent(idCounter.incrementAndGet(), System.currentTimeMillis(), type, data).also {
                if (replay && type !in transientTypes) {
                    recentEvents.addLast(it)
                    if (recentEvents.size > replayLimit) recentEvents.removeFirst()
                }
            }
        }
        for (subscriber in subscribers) {
            try {
                subscriber(event)
            } catch (e: Exception) {
                logger.warn("Event subscriber failed on '{}': {}", type, e.toString())
            }
        }
    }

    val lastEventId: Long get() = idCounter.get()

    fun subscribe(callback: (BrainEvent) -> Unit) { subscribers.add(callback) }
    fun unsubscribe(callback: (BrainEvent) -> Unit) { subscribers.remove(callback) }

    fun getRecentEvents(since: Long = 0): List<BrainEvent> =
        synchronized(recentEvents) { recentEvents.filter { it.id > since } }

    suspend fun awaitIntervention(toolName: String, args: String): InterventionResult =
        awaitIntervention(toolName, args, null)

    internal suspend fun awaitIntervention(
        toolName: String, args: String, stopped: (() -> Boolean)?
    ): InterventionResult {
        return suspendCancellableCoroutine { cont ->
            val info = Intervention(java.util.UUID.randomUUID().toString(), toolName, args)
            val request = Pending(info, cont)
            // Register under the same lock as unpause, then check whether Stop
            // won the race between the tool loop's initial check and registration.
            synchronized(pending) {
                if (stopped != null && !isPaused.get()) {
                    cont.resume(InterventionResult(InterventionAction.RESUME))
                    return@suspendCancellableCoroutine
                }
                check(pending.compareAndSet(null, request)) { "Only one tool intervention may be pending" }
            }
            cont.invokeOnCancellation { pending.compareAndSet(request, null) }
            if (stopped?.invoke() == true) {
                resolveIntervention(InterventionResult(InterventionAction.ABORT), info.id)
                return@suspendCancellableCoroutine
            }
            if (cont.isActive) emit("paused", mapOf(
                "intervention_id" to info.id, "pending_tool" to toolName, "pending_args" to args
            ))
        }
    }

    fun resolveIntervention(result: InterventionResult): Boolean = resolveIntervention(result, null)

    // An old browser tab must never approve a subsequent tool call.
    internal fun unpause(expectedId: String?): Boolean {
        val request = synchronized(pending) {
            val current = pending.get()
            // Older clients omit the ID. The deck sends an empty ID if there was no prompt.
            if (expectedId != null && current?.info?.id.orEmpty() != expectedId) return false
            isPaused.set(false)
            current
        }
        if (request != null) resolveIntervention(InterventionResult(InterventionAction.RESUME), request.info.id)
        return true
    }

    internal fun resolveIntervention(result: InterventionResult, expectedId: String?): Boolean {
        val request = pending.get() ?: return false
        if (expectedId != null && request.info.id != expectedId) return false
        if (!pending.compareAndSet(request, null)) return false
        emit("resumed", mapOf("action" to result.action.name, "intervention_id" to request.info.id))
        request.continuation.resume(result)
        return true
    }

    fun hasPendingIntervention(): Boolean = pending.get() != null
}

// shared event bus for the single-bot client mod
object BrainEventBus : AgentEvents()
