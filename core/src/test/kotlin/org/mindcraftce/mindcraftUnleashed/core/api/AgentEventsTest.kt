package org.mindcraftce.mindcraftUnleashed.core.api

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentEventsTest {
    @Test
    fun instancesIsolateReplayBuffers() = runBlocking {
        withTimeout(5_000) {
            val first = AgentEvents()
            val second = AgentEvents()
            first.emit("init", mapOf("bot" to "first"))
            first.isPaused.set(true)

            val pending = async(start = CoroutineStart.UNDISPATCHED) { first.awaitIntervention("mine", "{}") }
            val result = InterventionResult(InterventionAction.RESUME)
            assertTrue(first.hasPendingIntervention())
            assertFalse(second.isPaused.get())
            assertFalse(second.resolveIntervention(result))
            assertTrue(second.getRecentEvents().isEmpty())

            assertTrue(first.resolveIntervention(result))
            assertFalse(first.resolveIntervention(result))
            assertEquals(result, pending.await())
            assertEquals(listOf("init", "paused", "resumed"), first.getRecentEvents().map(BrainEvent::type))
        }
    }

    @Test
    fun cancellationReleasesPendingInterventionSlot() = runBlocking {
        withTimeout(5_000) {
            val events = AgentEvents()
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { events.awaitIntervention("mine", "{}") }
            cancelled.cancelAndJoin()
            assertFalse(events.hasPendingIntervention())

            val result = InterventionResult(InterventionAction.SKIP)
            events.subscribe { if (it.type == "paused") events.resolveIntervention(result) }
            assertEquals(result, events.awaitIntervention("craft", "{}"))
            assertFalse(events.hasPendingIntervention())
        }
    }

    @Test
    fun staleInterventionCannotResolveNextCall() = runBlocking {
        withTimeout(5_000) {
            val events = AgentEvents()
            val old = async(start = CoroutineStart.UNDISPATCHED) { events.awaitIntervention("mine", "{}") }
            val id = events.pendingIntervention!!.id
            old.cancelAndJoin()
            val next = async(start = CoroutineStart.UNDISPATCHED) { events.awaitIntervention("craft", "{}") }
            val result = InterventionResult(InterventionAction.SKIP)
            events.isPaused.set(true)
            assertFalse(events.unpause(id))
            assertFalse(events.unpause(""))
            assertTrue(events.isPaused.get())
            assertFalse(events.resolveIntervention(result, id))
            val current = events.pendingIntervention!!
            assertEquals("craft", current.tool)
            assertTrue(events.resolveIntervention(result, current.id))
            assertEquals(result, next.await())
            assertFalse(events.hasPendingIntervention())
        }
    }

    @Test
    fun earlyStopOrUnpauseCannotLeaveAnOrphanPrompt() = runBlocking {
        withTimeout(5_000) {
            val events = AgentEvents()
            events.isPaused.set(true)
            assertEquals(InterventionAction.ABORT, events.awaitIntervention("mine", "{}") { true }.action)
            assertTrue(events.unpause(""))
            assertEquals(InterventionAction.RESUME, events.awaitIntervention("mine", "{}") { false }.action)
            assertFalse(events.hasPendingIntervention())
        }
    }

    @Test
    fun transientEventsSkipReplayBuffer() = runBlocking {
        withTimeout(5_000) {
            val events = AgentEvents(transientTypes = setOf("llm_token"))
            val received = mutableListOf<BrainEvent>()
            events.subscribe { received.add(it) }

            events.emit("llm_token", mapOf("token" to "hello"))
            events.emit("tool_result", mapOf("tool" to "mine", "result" to "ore"))

            assertEquals(listOf("llm_token", "tool_result"), received.map(BrainEvent::type))
            assertEquals(listOf("tool_result"), events.getRecentEvents().map(BrainEvent::type))
        }
    }
}
