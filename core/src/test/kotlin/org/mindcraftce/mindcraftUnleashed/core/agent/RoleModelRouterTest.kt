package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

class RoleModelRouterTest {
    private class StubLlm(val label: String, val responder: (List<ChatMessage>) -> LlmResponse = { LlmResponse("ok", null, "stop", null) }) : LlmClient {
        override val providerName = label
        var calls = 0
        override suspend fun chatCompletion(
            messages: List<ChatMessage>,
            tools: List<ToolSchema>?,
            temperature: Double?,
            maxTokens: Int?,
            onToken: ((String) -> Unit)?
        ): LlmResponse {
            calls++
            return responder(messages)
        }
    }

    private val fastChoice = ModelChoiceConfig(
        id = "fast",
        llm = LlmConfig(provider = "openai", model = "andy-brain:fast"),
        scores = mapOf("cost" to 9, "speed" to 9, "intelligence" to 5, "creativity" to 5, "knowledge" to 5),
        notes = "Cheap check-ins"
    )
    private val balancedChoice = ModelChoiceConfig(
        id = "mid",
        llm = LlmConfig(provider = "openai", model = "andy-brain:mid", supportsVision = true),
        scores = mapOf("cost" to 6, "speed" to 7, "intelligence" to 8, "creativity" to 8, "knowledge" to 8),
        notes = "Everyday planning and chat"
    )
    private val proChoice = ModelChoiceConfig(
        id = "pro",
        llm = LlmConfig(provider = "openai", model = "andy-brain:pro", supportsVision = true),
        scores = mapOf("cost" to 2, "speed" to 4, "intelligence" to 10, "creativity" to 9, "knowledge" to 10),
        notes = "Hard recovery and multi-step planning"
    )

    @Test
    fun selectsRightModelPerDemandProfile() {
        val clients = mutableMapOf<String, StubLlm>()
        val fallback = StubLlm("fallback")
        val cfg = ModelSelectionConfig(
            enabled = true,
            defaultTaskModel = "mid",
            models = listOf(fastChoice, balancedChoice, proChoice)
        )
        val router = RoleModelRouter(cfg, LlmConfig(model = "fallback"), fallback) { llm ->
            clients.getOrPut(llm.model) { StubLlm(llm.model) }
        }

        assertEquals("fast", router.idFor(ModelDemand.LIGHT))
        assertEquals("mid", router.idFor(ModelDemand.BALANCED))
        assertEquals("pro", router.idFor(ModelDemand.FULL))
        assertEquals("fast", router.idFor(ModelDemand.SOCIAL))
        assertEquals("mid", router.idFor(ModelDemand.CREATIVE))
        assertEquals("pro", router.idFor(ModelDemand.REFLECT))

        assertEquals("mid", router.idFor(ModelDemand.LIGHT, requireVision = true))
        assertEquals("pro", router.idFor(ModelDemand.FULL, excludeIds = setOf("fast")))
        assertEquals("mid", router.idFor(ModelDemand.FULL, excludeIds = setOf("pro")))
    }

    @Test
    fun disabledOrEmptySelectionFallsBackCleanly() {
        val fallback = StubLlm("fallback")
        val router = RoleModelRouter(
            ModelSelectionConfig(enabled = false, models = listOf(fastChoice, proChoice)),
            LlmConfig(model = "fallback"),
            fallback
        ) { StubLlm(it.model) }

        assertNull(router.idFor(ModelDemand.LIGHT))
        assertNull(router.idFor(ModelDemand.FULL))
        assertEquals(fallback, router.clientFor(ModelDemand.FULL))
    }

    @Test
    fun brainClassifiesRoutineVsComplexDemand() {
        assertEquals(
            ModelDemand.LIGHT,
            Brain.classifyDemand("checkin", 1, false, false, false, true, false, 0, null)
        )
        assertEquals(
            ModelDemand.LIGHT,
            Brain.classifyDemand("idle", 1, false, false, false, false, false, 0, null)
        )
        assertEquals(
            ModelDemand.LIGHT,
            Brain.classifyDemand("task_turn_end", 1, false, false, false, true, false, 0, null)
        )
        assertEquals(
            ModelDemand.BALANCED,
            Brain.classifyDemand("player", 1, false, false, false, false, false, 0, "follow me")
        )
        assertEquals(
            ModelDemand.FULL,
            Brain.classifyDemand("player", 1, false, false, false, false, false, 0, "build an automated iron farm with redstone")
        )
        assertEquals(
            ModelDemand.FULL,
            Brain.classifyDemand("task_error", 1, false, false, false, false, false, 0, null)
        )
        assertEquals(
            ModelDemand.FULL,
            Brain.classifyDemand("checkin", 1, false, true, false, true, false, 0, null)
        )
        assertEquals(
            ModelDemand.FULL,
            Brain.classifyDemand("player", 2, false, false, false, false, false, 0, "follow me")
        )
        assertEquals(
            ModelDemand.FULL,
            Brain.classifyDemand("checkin", 1, false, false, false, true, true, 0, null)
        )
    }

    @Test
    fun brainRoutesCheckinToLightAndEscalatesOnLightError() = runBlocking {
        var failLight = false
        val lightLlm = StubLlm("light") {
            if (failLight) LlmResponse.error("429 rate limited")
            else LlmResponse(null, listOf(ToolCall("c1", function = FunctionCall("wait", "{}"))), "tool_calls", null)
        }
        val proLlm = StubLlm("pro") {
            LlmResponse(null, listOf(ToolCall("c2", function = FunctionCall("wait", "{}"))), "tool_calls", null)
        }
        val selection = ModelSelectionConfig(
            enabled = true,
            defaultTaskModel = "fast",
            models = listOf(fastChoice, proChoice)
        )
        val router = RoleModelRouter(selection, LlmConfig(model = "fallback"), proLlm) { llm ->
            if (llm.model.endsWith(":fast")) lightLlm else proLlm
        }
        val eventsLog = mutableListOf<BrainEvent>()
        val bus = AgentEvents()
        bus.subscribe { eventsLog += it }
        val waitTool = object : ToolSpec {
            override val name = "wait"
            override val description = "wait"
            override val parameters = emptyList<ToolParameter>()
            override val isAction = false
        }
        val host = object : BrainHost<ToolSpec> {
            override val events = bus
            override val behavior = BehaviorConfig(brainEnabled = true)
            override val goalManager = GoalManager()
            override val lastDirectiveAt = 0L
            override val isProcessing = true
            override val selfPrompterDormant = false
            override val recoveryInFlight = false
            override val llmPaused = false
            override val brainLlm = proLlm
            override val brainNativeToolCalls = true
            override fun brainLlmFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>) =
                router.clientFor(demand, hasVisionFrame, excludeModelIds)
            override fun brainModelIdFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>) =
                router.idFor(demand, hasVisionFrame, excludeModelIds)
            override fun brainNativeToolCallsFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>) =
                router.configFor(demand, hasVisionFrame, excludeModelIds).nativeToolCalls
            override fun brainToolSchemas() = emptyList<ToolSchema>()
            override fun findBrainTool(name: String) = if (name == "wait") waitTool else null
            override fun brainSystemPrompt() = "sys"
            override fun brainStatusNote(wakeNote: String?) = wakeNote ?: "status"
            override val currentObjective = "mine iron"
            override val currentAction = "mine"
            override val currentActionAgeMs = 1_000L
            override val actionBusy = true
            override fun madeProgressWithin(ms: Long) = true
            override suspend fun routineTaskStatus(): String? = null
            override fun continueTask(note: String) {}
            override fun consumeLastBlocker(): String? = null
            override suspend fun submitBrainDirective(directive: TaskDirective): String? = null
            override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>) = "ok"
        }

        val brain = Brain(host, minIntervalMs = 0L, clock = { 10_000L })

        brain.handleWake("checkin@10000")
        assertEquals(1, lightLlm.calls)
        assertEquals(0, proLlm.calls)
        val firstEnd = eventsLog.last { it.type == "brain_turn_end" }
        assertEquals("light", firstEnd.data["demand"])
        assertEquals("fast", firstEnd.data["model"])

        brain.handleWake("task_error@20000")
        assertEquals(1, lightLlm.calls)
        assertEquals(1, proLlm.calls)
        val secondEnd = eventsLog.last { it.type == "brain_turn_end" }
        assertEquals("full", secondEnd.data["demand"])
        assertEquals("pro", secondEnd.data["model"])

        failLight = true
        brain.handleWake("idle@30000")
        assertEquals(2, lightLlm.calls)
        assertEquals(2, proLlm.calls)
        val thirdEnd = eventsLog.last { it.type == "brain_turn_end" }
        assertEquals("full", thirdEnd.data["demand"])
        assertEquals("pro", thirdEnd.data["model"])
        assertTrue(thirdEnd.data["tools"] == "wait")
    }
}
