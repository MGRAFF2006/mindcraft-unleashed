package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.LlmBudget
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import java.nio.file.Files
import java.time.ZoneOffset

class BudgetGuardTest {
    private var now = 1_792_000_000_000L
    private val changes = mutableListOf<BudgetGuard.Change>()
    private var limits: LlmBudget? = LlmBudget(usdPerSession = 1.0)
    private val guard = BudgetGuard({ limits }, clock = { now }, zone = ZoneOffset.UTC, onChange = { changes += it })

    @Test
    fun warnsAt80Percent() {
        guard.record(0.5, 100)
        assertTrue(changes.isEmpty())
        guard.record(0.3, 100)
        guard.record(0.1, 100)
        assertEquals(listOf<BudgetGuard.Change>(BudgetGuard.Change.Warning("usdPerSession", 0.8, 1.0)), changes.map {
            if (it is BudgetGuard.Change.Warning) it.copy(used = Math.round(it.used * 10) / 10.0) else it })
        assertFalse(guard.paused)
        guard.record(0.1, 100)
        assertTrue(guard.paused)
        assertTrue(changes.last() is BudgetGuard.Change.Paused)
        assertTrue(guard.paused)
        assertEquals(1, changes.count { it is BudgetGuard.Change.Paused })
    }

    @Test
    fun resumesWhenLimitIncreases() {
        guard.record(1.2, 0)
        assertTrue(guard.paused)
        limits = LlmBudget(usdPerSession = 2.0)
        guard.limitsChanged()
        assertFalse(guard.paused)
        assertEquals(BudgetGuard.Change.Resumed, changes.last())

        guard.record(1.0, 0)
        assertTrue(guard.paused)
        guard.reset("session")
        assertFalse(guard.paused)
    }

    @Test
    fun testHourlyTokenBudgetExpiresOldUsage() {
        limits = LlmBudget(tokensPerHour = 1_000)
        guard.record(null, 600)
        now += 30 * 60_000L
        guard.record(null, 500)
        assertTrue(guard.paused)
        now += 31 * 60_000L
        assertFalse(guard.paused)
        assertEquals(BudgetGuard.Change.Resumed, changes.last())
    }

    @Test
    fun dailyBudgetPersists() {
        val file = Files.createTempFile("budget", ".json")
        try {
            limits = LlmBudget(usdPerDay = 1.0)
            val first = BudgetGuard({ limits }, clock = { now }, zone = ZoneOffset.UTC, store = BudgetDayFile(file))
            first.record(1.5, 0)
            assertTrue(first.paused)

            val restarted = BudgetGuard({ limits }, clock = { now }, zone = ZoneOffset.UTC, store = BudgetDayFile(file))
            assertTrue(restarted.paused)
            now += 24 * 3_600_000L
            assertFalse(restarted.paused)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun noLimitsNeverPauses() {
        limits = null
        guard.record(100.0, 10_000_000)
        assertFalse(guard.paused)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun budgetedClientStopsCallingOncePaused() {
        var calls = 0
        val inner = object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = LlmResponse("ok", null, "stop", Usage(promptTokens = 10, completionTokens = 5, costUsd = 0.6)).also { calls++ }
        }
        val client = BudgetedLlmClient(inner, guard)
        runBlocking { client.chatCompletion(emptyList()) }
        runBlocking { client.chatCompletion(emptyList()) }
        val third = runBlocking { client.chatCompletion(emptyList()) }
        assertEquals(2, calls)
        assertEquals(BudgetedLlmClient.PAUSED, third.finishReason)
        assertFalse(third.isError)
    }
}
