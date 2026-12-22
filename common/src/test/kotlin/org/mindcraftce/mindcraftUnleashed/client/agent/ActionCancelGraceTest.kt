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
        val never = CompletableDeferred<Unit>()
        val job = scope.async {
            try {
                awaitCancellation()
            } finally {
                cleanup(timeoutMs = 100) { never.await() }
            }
        }
        delay(20)
        job.cancel()
        assertEquals(true, withTimeoutOrNull(2_000) {
            job.join()
            true
        })
    }
}
