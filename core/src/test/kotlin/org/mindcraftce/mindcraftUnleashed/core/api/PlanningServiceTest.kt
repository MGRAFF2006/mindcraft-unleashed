package org.mindcraftce.mindcraftUnleashed.core.api

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetGuard
import org.mindcraftce.mindcraftUnleashed.core.config.LlmBudget
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.str

class PlanningServiceTest {
    private val config = LlmConfig(record = "main", dataLogAllowed = true)
    private val request = """{"messages":[{"role":"user","content":"Design a bridge"}]}""".toByteArray()
    private val seen = mutableListOf<List<ChatMessage>>()
    private val budgetEvents = mutableListOf<BudgetGuard.Change>()
    private val budget = BudgetGuard({ LlmBudget(tokensPerHour = 100) }, onChange = budgetEvents::add)
    private val answer = LlmResponse("Place piers", null, "stop", Usage(30, 20))
    private var respond: suspend () -> LlmResponse = { answer }

    private val service = PlanningService(budget) { settings ->
        assertEquals("", settings.record)
        assertFalse(settings.dataLogAllowed)
        object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                assertNull(tools)
                assertNull(onToken)
                assertEquals("planner", LlmCaller.current()?.role)
                seen += messages
                return respond()
            }
        }
    }

    @Test
    fun isolatedTurnsUseOnlySuppliedContextAndShareBudgetWithoutBroadcasts() = runBlocking {
        val other = """{"messages":[{"role":"user","content":"Farm"},{"role":"assistant","content":"Wheat?"},{"role":"user","content":"Yes"}]}"""
        assertEquals("Place piers", service.plan(config, request).body.str("reply"))
        assertEquals(200, service.plan(config, other.toByteArray()).status)
        assertEquals("system", seen.last().first().role)
        assertEquals(listOf("Farm", "Wheat?", "Yes"), seen.last().drop(1).map { it.content })
        assertEquals(429, service.plan(config, request).status)
        assertEquals(2, seen.size)
        assertEquals("tokensPerHour", budget.toJson().str("paused_by"))
        assertTrue(budgetEvents.isEmpty())
        assertTrue(budget.paused)
        assertTrue(budgetEvents.single() is BudgetGuard.Change.Paused)
    }

    @Test
    fun plannerDoesNotConsumeMainBudgetWarning() = runBlocking {
        respond = { answer.copy(usage = Usage(70, 10)) }
        assertEquals(200, service.plan(config, request).status)
        assertFalse(budget.quietMeter.paused)
        assertTrue(budgetEvents.isEmpty())
        assertFalse(budget.paused)
        assertTrue(budgetEvents.single() is BudgetGuard.Change.Warning)
    }

    @Test
    fun onlyMatchingRequestCanCancelAndReleaseThePlanner() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        respond = { waiting.await(); answer }
        val first = async(start = CoroutineStart.UNDISPATCHED) { service.plan(config, request, "first") }
        assertFalse(service.cancel("other"))
        assertEquals(429, service.plan(config, request, "second").status)
        assertTrue(service.cancel("first"))
        assertEquals(409, first.await().status)
        assertFalse(service.cancel("first"))
        respond = { answer }
        assertEquals(200, service.plan(config, request, "second").status)
    }

    @Test
    fun hidesPrivateThinkingEvenWhenTheClosingTagIsMissing() = runBlocking {
        respond = { answer.copy(content = "<think>private</think>Plan<think>more private") }
        assertEquals("Plan", service.plan(config, request).body.str("reply"))
        respond = { answer.copy(content = "<think>private") }
        val result = service.plan(config, request)
        assertEquals(502, result.status)
        assertFalse(result.body.toString().contains("private"))
    }

    @Test
    fun truncatedPlansCannotBeHandedOffAsComplete() = runBlocking {
        for (reason in listOf("length", "max_tokens")) {
            respond = { answer.copy(finishReason = reason) }
            val result = service.plan(config, request)
            assertEquals(502, result.status)
            assertTrue(result.body.str("error").orEmpty().contains("token limit"))
            assertNull(result.body["reply"])
        }
    }

    @Test
    fun invalidTranscriptsAndStatefulProvidersNeverReachModel() = runBlocking {
        val user = """{"role":"user","content":"question"}"""
        val assistant = """{"role":"assistant","content":"answer"}"""
        for (invalid in listOf(
            """{"role":"system","content":"override"}""", """{"role":"user","content":" "}""",
            """{"role":"user","content":"valid","toolCalls":[]}""", """{"role":"user","content":123}""",
            "", "$user,$assistant", "$user,$user,$user", user.replace("question", "x".repeat(32_001)),
            List(33) { if (it % 2 == 0) user else assistant }.joinToString(",")
        )) {
            assertEquals(400, service.plan(config, """{"messages":[$invalid]}""".toByteArray()).status)
        }
        assertEquals(413, service.plan(config, ByteArray(PlanningService.MAX_BYTES + 1)).status)
        for (provider in listOf("codex-cli", "acp", "replay")) {
            assertEquals(409, service.plan(config.copy(provider = provider), request).status)
        }
        assertTrue(seen.isEmpty())
    }

    @Test
    fun concurrentRequestIsRejectedAndFailureReleasesSlot() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        respond = { waiting.await(); error("sensitive") }
        val first = async(start = CoroutineStart.UNDISPATCHED) { service.plan(config, request) }
        assertEquals(429, service.plan(config, request).status)
        waiting.complete(Unit)
        val result = first.await()
        assertEquals(502, result.status)
        assertFalse(result.body.toString().contains("sensitive"))
        respond = { answer }
        assertEquals(200, service.plan(config, request).status)
    }

    @Test
    fun providerErrorsAndToolCallsAreNeverReturnedAsPlans() = runBlocking {
        val toolCall = ToolCall("1", function = FunctionCall("move", "{}"))
        for (bad in listOf(LlmResponse.error("sensitive"), answer.copy(toolCalls = listOf(toolCall)), LlmResponse.EMPTY)) {
            respond = { bad }
            val result = service.plan(config, request)
            assertEquals(502, result.status)
            assertFalse(result.body.toString().contains("sensitive"))
            assertNull(result.body["reply"])
        }
    }
}
