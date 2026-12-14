package org.mindcraftce.mindcraftUnleashed.client.agent

import baritone.api.BaritoneAPI
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.minecraft.client.Minecraft
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.slf4j.LoggerFactory

private const val PROGRESS_POLL_MS = 1000L

// extra slack so navigation reports its own timeout before the watchdog
private const val TIMEOUT_GRACE_MS = 5_000L

internal const val CANCEL_GRACE_MS = 3_000L

internal class ActionAbandonedException : CancellationException("action did not unwind after cancellation")

internal suspend fun <T> awaitWithCancelGrace(job: Deferred<T>, graceMs: Long = CANCEL_GRACE_MS, pollMs: Long = 250): T {
    while (!job.isCompleted) {
        if (job.isCancelled) {
            if (withTimeoutOrNull(graceMs) { job.join() } == null) throw ActionAbandonedException()
            break
        }
        withTimeoutOrNull(pollMs) { job.join() }
    }
    return job.await()
}

class ActionManager(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftAction")
    private val executeLock = Mutex()
    @Volatile private var currentJob: Job? = null
    @Volatile private var currentActionName: String? = null
    @Volatile private var startedAtMs = 0L

    val isBusy: Boolean get() = currentJob?.isActive == true
    val currentAction: String? get() = currentActionName

    val currentActionAgeMs: Long
        get() = if (isBusy && startedAtMs != 0L) System.currentTimeMillis() - startedAtMs else -1L

    suspend fun execute(tool: Tool, args: Map<String, Any?>): ToolResult {
        agent.modeRunner.awaitSafetyIdle()
        interrupt()
        return executeLock.withLock {
            BrainEventBus.emit("action_start", mapOf("action_name" to tool.name, "args" to args.toString()))
            val idleTimeout = tool.timeoutFor(agent, args).takeIf { it > 0 } ?: agent.config.behavior.actionTimeoutMs
            // on agent.scope so a stuck cleanup can be abandoned
            val job = agent.scope.async { tool.perform(agent, args) }
            currentJob = job
            currentActionName = tool.name
            startedAtMs = System.currentTimeMillis()
            coroutineScope {
                var timedOut = false
                val watchdog = launch {
                    var deadline = System.currentTimeMillis() + idleTimeout + TIMEOUT_GRACE_MS
                    while (isActive) {
                        delay(PROGRESS_POLL_MS)
                        if (agent.navigation.madeProgressWithin(PROGRESS_POLL_MS * 2))
                            deadline = System.currentTimeMillis() + idleTimeout + TIMEOUT_GRACE_MS
                        if (System.currentTimeMillis() >= deadline) {
                            timedOut = true
                            job.cancel()
                            break
                        }
                    }
                }

                try {
                    val result = awaitWithCancelGrace(job)
                    BrainEventBus.emit("action_complete", mapOf("action_name" to tool.name, "result" to result.text, "status" to result.status.wire))
                    result
                } catch (e: CancellationException) {
                    job.cancel()
                    if (currentJob === job) cancelBaritone()
                    if (e is ActionAbandonedException) {
                        logger.warn("Action '{}' ignored cancellation for {}ms, abandoning wait", tool.name, CANCEL_GRACE_MS)
                    }
                    currentCoroutineContext().ensureActive()
                    val msg = if (timedOut) "Action '${tool.name}' timed out"
                              else "Action '${tool.name}' was interrupted"
                    BrainEventBus.emit("action_error", mapOf("action_name" to tool.name, "error" to msg))
                    if (timedOut) ToolResult.failed(msg, ToolCodes.ACTION_TIMEOUT) else ToolResult.cancelled(msg, ToolCodes.INTERRUPTED)
                } finally {
                    watchdog.cancel()
                    if (currentJob === job) {
                        currentJob = null
                        currentActionName = null
                    }
                }
            }
        }
    }

    fun interrupt() {
        currentJob?.cancel()
        cancelBaritone()
    }

    private fun cancelBaritone() {
        Minecraft.getInstance().execute {
            runCatching { agent.navigation.stopFollowing() }
            runCatching { BaritoneAPI.getProvider().primaryBaritone.pathingBehavior.cancelEverything() }
        }
    }
}
