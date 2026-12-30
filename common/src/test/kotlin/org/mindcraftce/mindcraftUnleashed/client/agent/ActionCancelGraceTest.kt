package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.cleanup

class ActionCancelGraceTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @Test
    fun idleRetryYieldsToQueuedAndRunningActionsAndStop() = runBlocking {
        val gate = ActionGate()
        val retry = checkNotNull(gate.reserveIdle())
        val meal = gate.ticket()
        assertEquals(null, gate.reserveIdle())
        val eating = async(start = CoroutineStart.LAZY) { "ate" }
        assertTrue(gate.register(meal, eating))
        val stale = async(start = CoroutineStart.LAZY) { error("retry replaced meal") }
        assertTrue(!gate.register(retry, stale))
        assertTrue(stale.isCancelled)
        assertEquals(null, gate.reserveIdle())
        assertEquals("ate", eating.await())
        gate.clear(eating)
        gate.finish(meal)

        val stopped = checkNotNull(gate.reserveIdle())
        gate.interrupt()
        val blocked = async(start = CoroutineStart.LAZY) { error("retry ran after stop") }
        assertTrue(!gate.register(stopped, blocked))
        assertTrue(blocked.isCancelled)
        val allowed = async(start = CoroutineStart.LAZY) { "safe" }
        assertTrue(gate.register(checkNotNull(gate.reserveIdle()), allowed))
        assertEquals("safe", allowed.await())
    }

    @Test
    fun interruptInvalidatesSafetyWaitLockWaitAndRegisteredJobs() = runBlocking {
        val gate = ActionGate()
        val safety = gate.ticket()
        gate.interrupt()
        assertTrue(!gate.replacePrevious(safety))

        val queued = gate.ticket()
        assertTrue(gate.replacePrevious(queued))
        gate.interrupt()
        val obsolete = async(start = CoroutineStart.LAZY) { error("stale action ran") }
        assertTrue(!gate.register(queued, obsolete))
        assertTrue(obsolete.isCancelled)

        val active = async(start = CoroutineStart.LAZY) { error("interrupted action ran") }
        assertTrue(gate.register(gate.ticket(), active))
        gate.interrupt()
        assertTrue(!active.start())
        val next = async(start = CoroutineStart.LAZY) { "new" }
        assertTrue(gate.register(gate.ticket(), next))
        assertEquals("new", next.await())
    }

    @Test
    fun returnsResultWhenJobCompletesNormally() = runBlocking {
        val job = scope.async {
            delay(50)
            "done"
        }
        assertEquals("done", awaitWithCancelGrace(job, graceMs = 500, pollMs = 10))
    }

    @Test
    fun cancelledJobReportsCancellation() = runBlocking {
        val job = scope.async { awaitCancellation() }
        delay(20)
        job.cancel()
        val e = assertThrows(CancellationException::class.java) {
            runBlocking { awaitWithCancelGrace(job, graceMs = 500, pollMs = 10) }
        }
        assertTrue(e !is ActionAbandonedException)
    }

    @Test
    fun stuckCleanupAbandonedAfterGracePeriod() = runBlocking {
        val never = CompletableDeferred<Unit>()
        val job = scope.async {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { never.await() }
            }
        }
        delay(20)
        job.cancel()
        val start = System.currentTimeMillis()
        assertThrows(ActionAbandonedException::class.java) {
            runBlocking { awaitWithCancelGrace(job, graceMs = 200, pollMs = 10) }
        }
        assertTrue(System.currentTimeMillis() - start < 2_000)
        scope.cancel()
    }

    @Test
    fun cleanupTimesOutBlockedBlock() = runBlocking {
        // Initialize the client cleanup helper and its logger before timing cancellation.
        // Start undispatched so cancellation cannot pass the test by skipping the body.
        cleanup { Unit }
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val job = scope.async(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                cleanup(timeoutMs = 100) {
                    entered.complete(Unit)
                    never.await()
                }
            }
        }
        job.cancel()
        assertEquals(true, withTimeoutOrNull(2_000) {
            job.join()
            true
        })
        assertTrue(entered.isCompleted)
    }
}
