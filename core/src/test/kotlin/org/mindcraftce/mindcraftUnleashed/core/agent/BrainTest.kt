package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSchemas

class BrainTest {

    private class FakeBrainTool(override val name: String, vararg params: Pair<String, Boolean>) : ToolSpec {
        override val description = "test tool"
        override val parameters = params.map { (p, required) -> ToolParameter(p, "string", p, required) }
        override val isAction = false
    }

    private class FakeHost : BrainHost<ToolSpec> {
        override val events = AgentEvents()
        private val tools = listOf(
            FakeBrainTool("directTask", "objective" to true, "briefing" to true, "approach" to false),
            FakeBrainTool("injectNote", "note" to true),
            FakeBrainTool("stopTask"),
            FakeBrainTool("say", "message" to true, "target" to false),
            FakeBrainTool("wait"),
            FakeBrainTool("setGoal"),
            FakeBrainTool("planObtain"),
            FakeBrainTool("planStep", "question" to true),
            FakeBrainTool("pauseGoal", "id" to false),
            FakeBrainTool("resumeGoal", "id" to false),
            FakeBrainTool("recipe", "item" to true),
            FakeBrainTool("knowledge", "query" to true),
        ).associateBy { it.name }
        override var behavior = BehaviorConfig()
        override val goalManager = GoalManager()
        override var lastDirectiveAt = 0L
        override var isProcessing = false
        override var selfPrompterDormant = false
        override var recoveryInFlight = false
        override var llmPaused = false
        override var brainNativeToolCalls = true
        override var currentAction: String? = null
        override var currentActionAgeMs = -1L
        override var actionBusy = false
        override var currentObjective: String? = null
        var progressing = false
        var blocker: String? = null

        var script: (Int) -> LlmResponse = { LlmResponse("ok", null, "stop", null) }
        var tokenChunks: List<String> = emptyList()
        val advertised = mutableListOf<List<String>>()
        val requests = mutableListOf<List<ChatMessage>>()
        val summaryRequests = mutableListOf<List<ChatMessage>>()
        var summaryScript: (List<ChatMessage>) -> LlmResponse = { LlmResponse.EMPTY }
        val ran = mutableListOf<String>()
        val directives = mutableListOf<TaskDirective>()

        override val brainLlm = object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                advertised += tools.orEmpty().map { it.function.name }
                requests += messages
                tokenChunks.forEach { onToken?.invoke(it) }
                return script(requests.size - 1)
            }
        }

        override val brainSummarizer = object : LlmClient {
            override val providerName = "fake-summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                summaryRequests += messages
                return summaryScript(messages)
            }
        }

        var limitAdvice = false
        override suspend fun limitStepAdvice() = limitAdvice
        override fun brainToolSchemas() = ToolSchemas.schemasFor(tools.values)
        var survival = false
        override fun findBrainTool(name: String): ToolSpec? =
            if (survival && name == "survivalAssist") FakeBrainTool(name) else tools[name]
        override fun brainSystemPrompt() = "brain system"
        override fun brainStatusNote(wakeNote: String?) = listOfNotNull("STATUS", wakeNote).joinToString("\n")
        var taskStatus: String? = null
        var statusAsks = 0
        val continued = mutableListOf<String>()
        override suspend fun routineTaskStatus(): String? = taskStatus.also { statusAsks++ }
        override fun continueTask(note: String) { continued += note }
        override fun madeProgressWithin(ms: Long) = progressing
        override fun consumeLastBlocker() = blocker.also { blocker = null }
        override suspend fun submitBrainDirective(directive: TaskDirective): String? {
            directives += directive
            return null
        }
        override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>): String {
            ran += tool.name
            onTool?.invoke(tool.name)
            return toolOutput(tool.name)
        }
        var onTool: ((String) -> Unit)? = null
        var toolOutput: (String) -> String = { "ok: $it" }

        var freshFrame: ImageAttachment? = null
        var pendingFrame: ImageAttachment? = null
        var onCapture: (() -> Unit)? = null
        override suspend fun brainVisionFrame() = freshFrame.also { onCapture?.invoke() }
        override fun drainBrainVisionFrame() = pendingFrame.also { pendingFrame = null }
    }

    private val host = FakeHost()
    private var now = System.currentTimeMillis()
    private val brain = Brain(host, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
    private val events = mutableListOf<BrainEvent>()
    private val subscriber: (BrainEvent) -> Unit = { events += it }

    private fun calls(vararg names: String) = LlmResponse(null,
        names.mapIndexed { i, name -> ToolCall("call$i", function = FunctionCall(name, "{}")) }, "tool_calls", null)

    private fun callWith(name: String, json: String) =
        LlmResponse(null, listOf(ToolCall("call0", function = FunctionCall(name, json))), "tool_calls", null)

    private fun text(content: String) = LlmResponse(content, null, "stop", null)

    // +1ms so the wake is newer than the last run
    private fun wake(reason: String, at: Long = now + 1) =
        runBlocking { brain.handleWake("$reason@$at") }

    private fun playerSays(message: String, hint: String? = null) {
        brain.onPlayerMessage("Steve", message, hint)
        wake("player")
    }

    private fun statusNote(request: Int) = host.requests[request].last().content!!

    private fun secondsToNextCheckIn(limitS: Int = 1_000): Int? {
        for (s in 1..limitS) {
            now += 1_000
            repeat(20) { brain.tick() }
            val raw = brain.takePendingWake() ?: continue
            assertTrue(raw.startsWith("checkin@"))
            runBlocking { brain.handleWake(raw) }
            return s
        }
        return null
    }

    @BeforeEach
    fun subscribe() = host.events.subscribe(subscriber)

    @AfterEach
    fun cleanup() {
        host.events.unsubscribe(subscriber)
        brain.shutdown()
    }

    @Test
    fun sayResponseSkipsFallbackDirective() {
        host.script = { listOf(calls("say"), text("done"))[it] }
        playerSays("hi there")
        assertEquals(listOf("say"), host.ran)
        assertTrue(host.directives.isEmpty())
        assertTrue(host.requests[0].any { it.content == "Steve: hi there" })
        assertEquals(ChatMessage("system", "brain system"), host.requests[0].first())
    }

    @Test
    fun textOnlyReplyForwardsRequest() {
        host.script = { text("Sure, I could do that.") }
        playerSays("bring me logs")
        assertEquals(listOf(TaskDirective(objective = "bring me logs")), host.directives)
    }

    @Test
    fun responsivenessGuardSkipsBusyTask() {
        host.isProcessing = true
        host.script = { text("hmm") }
        playerSays("bring me logs")
        assertTrue(host.directives.isEmpty())
    }

    @Test
    fun failedBrainCallFallsBackToTask() {
        host.script = { LlmResponse.error("HTTP 503") }
        playerSays("bring me logs")
        assertEquals(1, host.requests.size)
        assertEquals("bring me logs", host.directives.single().objective)
        assertTrue(events.any { it.type == "brain_error" && "Brain LLM request failed" in it.data["message"].orEmpty() })
        assertTrue(events.none { it.type == "error" })
    }

    @Test
    fun automaticRecoveryCannotParkOrReplaceTheActiveSurvivalGoal() {
        host.behavior.agentMode = AgentMode.HELPER
        host.survival = true
        val goal = host.goalManager.addGoal("get enchanted gear")
        host.script = { calls("pauseGoal", "setGoal", "resumeGoal", "directTask") }
        wake("event")
        assertEquals(listOf("directTask"), host.ran)
        assertFalse("setGoal" in host.advertised.first())
        assertEquals(goal.id, host.goalManager.getActiveGoal()?.id)
        host.script = { calls("setGoal", "wait") }
        playerSays("change the goal")
        assertTrue("setGoal" in host.ran)
    }

    @Test
    fun survivalFocusGuardsTextCallsButStillAllowsPausingASubgoal() {
        host.behavior.agentMode = AgentMode.HELPER
        host.brainNativeToolCalls = false
        host.survival = true
        val goal = host.goalManager.addGoal("get enchanted gear")
        val sub = host.goalManager.addSubGoal(goal.id, "get food")!!
        host.script = { text("!pauseGoal(id=\"${goal.id}\") !pauseGoal(id=\"${sub.id}\") !resumeGoal(id=\"${sub.id}\") !wait()") }
        wake("idle")
        assertEquals(listOf("pauseGoal", "resumeGoal", "wait"), host.ran)
    }

    @Test
    fun helperKeepsBlockerAcrossRecipeLookupAndOnlyOffersNewGoalsWhenNeeded() {
        host.behavior.agentMode = AgentMode.HELPER
        host.goalManager.addGoal("build a base")
        host.blocker = "missing stone"
        host.script = { if (it == 0) calls("planObtain") else calls("wait") }
        wake("task_turn_end")
        assertTrue("missing stone" in statusNote(0))
        assertTrue("missing stone" in statusNote(1))
        assertTrue(host.advertised.all { "directTask" in it && "setGoal" !in it })
        playerSays("start another project")
        assertTrue("setGoal" in host.advertised.last())
        assertFalse("missing stone" in statusNote(2))
    }

    @Test
    fun pausedGoalCanHandOffAfterOneConsultationEvenIfTheModelRepeatsIt() {
        host.limitAdvice = true
        host.script = {
            when (it) {
                0 -> calls("pauseGoal")
                1 -> callWith("planStep", """{"question":"How do I get one more obsidian?"}""")
                2 -> calls("planStep", "directTask")
                else -> calls("planStep", "wait")
            }
        }
        wake("task_turn_end")
        assertEquals(listOf("pauseGoal", "planStep", "directTask"), host.ran)
        assertTrue("planStep" in host.advertised[1])
        assertFalse("planStep" in host.advertised[2])
        assertTrue("directTask" in host.advertised[2] && "planObtain" in host.advertised[2])
        wake("idle")
        val batch = host.requests.last().filter { it.role == "tool" }.takeLast(2)
        assertEquals(listOf("call0", "call1"), batch.map { it.toolCallId })
        assertTrue("Already consulted" in batch.first().content.orEmpty())
        assertTrue("planStep" in host.advertised.last())
        assertEquals(listOf("planStep", "wait"), host.ran.takeLast(2))
    }

    @Test
    fun repeatedAdviceAloneYieldsInsteadOfSpendingAllSixDecisions() {
        host.limitAdvice = true
        host.script = { callWith("planStep", """{"question":"How do I find lava?"}""") }
        wake("task_turn_end")
        assertEquals(listOf("planStep"), host.ran)
        assertEquals(2, host.requests.size)
    }

    @Test
    fun textAdviceIsBoundedEvenInsideOneBatchButPlayerPlanningIsUnrestricted() {
        host.limitAdvice = true
        host.brainNativeToolCalls = false
        host.script = { text("""!planStep("iron") !planStep("coal") !wait()""") }
        wake("idle")
        assertEquals(listOf("planStep", "wait"), host.ran)
        host.ran.clear()
        playerSays("plan both steps")
        assertEquals(listOf("planStep", "planStep", "wait"), host.ran)
        host.ran.clear()
        host.limitAdvice = false
        wake("task_turn_end")
        assertEquals(listOf("planStep", "planStep", "wait"), host.ran)
    }

    @Test
    fun roleplayAndIdleWithoutAnyGoalRetainCreation() {
        host.script = { calls("wait") }
        host.behavior.agentMode = AgentMode.HELPER
        wake("task_turn_end")
        host.behavior.agentMode = AgentMode.RP
        host.goalManager.addGoal("build a base")
        wake("task_turn_end")
        assertEquals(2, host.advertised.size)
        assertTrue(host.advertised.all { "setGoal" in it })
    }

    @Test
    fun terminalToolEndsWake() {
        host.script = { calls("directTask", "say") }
        playerSays("mine iron")
        assertEquals(1, host.requests.size)
        assertEquals(listOf("directTask", "say"), host.ran)
    }

    @Test
    fun recoveryNoteWaitsForTheNextRealEvent() {
        host.recoveryInFlight = true
        host.script = { calls("wait") }
        brain.noteEvent("SYSTEM", "You died. Recovery was assigned.")
        assertNull(brain.takePendingWake())

        brain.onEvent("SYSTEM", "Combat retreat")
        val wake = brain.takePendingWake()!!
        assertTrue(wake.startsWith("event@"))
        runBlocking { brain.handleWake(wake) }
        val messages = host.requests.single()
        assertTrue(messages.any { it.content == "[SYSTEM]: You died. Recovery was assigned." })
        assertTrue(messages.any { it.content == "[SYSTEM]: Combat retreat" })
        assertNull(brain.takePendingWake())
    }

    @Test
    fun delayedDuskOrderCannotCancelShelterAndFreshWorkCanResume() {
        host.script = {
            now += 30_000
            host.actionBusy = true
            host.currentAction = "shelter"
            brain.invalidateAutomaticDecision()
            now += 29_000
            calls("directTask")
        }
        wake("event")
        assertTrue(host.ran.isEmpty())
        assertFalse(brain.isThinking)

        host.actionBusy = false
        host.currentAction = null
        host.script = { calls("directTask") }
        wake("idle")
        assertEquals(listOf("directTask"), host.ran)
    }

    @Test
    fun deathDuringInferenceDiscardsOldRetaskAndPreservesRespawnEvent() {
        brain.restoreSummary("camp near river")
        host.script = {
            brain.invalidateAutomaticDecision()
            brain.onEvent("SYSTEM", "Respawned. Skip nighttime recovery.")
            calls("directTask")
        }
        wake("event")
        assertTrue(host.ran.isEmpty())
        assertFalse(brain.isThinking)
        host.script = { calls("wait") }
        runBlocking { brain.handleWake(requireNotNull(brain.takePendingWake())) }
        assertEquals(listOf("wait"), host.ran)
        val fresh = host.requests.last()
        assertTrue(fresh.any { "camp near river" in it.content.orEmpty() })
        assertTrue(fresh.any { "Skip nighttime recovery" in it.content.orEmpty() })
        assertTrue(fresh.none { it.role == "tool" })
    }

    @Test
    fun deathDuringLookupStopsRemainingAutomaticTools() {
        host.onTool = { brain.invalidateAutomaticDecision() }
        host.script = { calls("recipe", "directTask") }
        wake("event")
        assertEquals(listOf("recipe"), host.ran)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun deathDuringTextLookupStopsTheBatch() {
        host.brainNativeToolCalls = false
        host.onTool = { brain.invalidateAutomaticDecision() }
        host.script = { text("""!recipe("stick") !stopTask()""") }
        wake("idle")
        assertEquals(listOf("recipe"), host.ran)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun deathDoesNotDropAnExplicitPlayerRequest() {
        host.script = {
            brain.invalidateAutomaticDecision()
            calls("directTask")
        }
        playerSays("meet me at spawn")
        assertEquals(listOf("directTask"), host.ran)
    }

    @Test
    fun blocksNonPlayerReTaskDuringDeath() {
        host.recoveryInFlight = true
        host.script = { callWith("directTask", """{"objective":"go back to (150, -60, 150)","briefing":"new coords"}""") }
        wake("event")
        assertEquals(listOf("injectNote"), host.ran)
        val result = events.single { it.type == "brain_tool_result" }.data["result"].orEmpty()
        assertTrue("death recovery is running" in result, result)
        assertTrue(host.directives.isEmpty())
        host.ran.clear()
        host.script = { calls("directTask") }
        wake("task_turn_end")
        assertEquals(listOf("injectNote"), host.ran)
    }

    @Test
    fun allowsPlayerReTaskDuringDeathRecovery() {
        host.recoveryInFlight = true
        host.script = { calls("directTask") }
        playerSays("forget the items, come here")
        assertEquals(listOf("directTask"), host.ran)
    }

    @Test
    fun capsRoundTripsPerWake() {
        host.script = { calls("injectNote") }
        wake("event")
        assertEquals(6, host.requests.size)
    }

    @Test
    fun reportsUnknownBrainTools() {
        host.script = { listOf(calls("fly"), text("ok"))[it] }
        wake("event")
        assertTrue(host.requests[1].any { it.role == "tool" && it.content == "Unknown brain tool: fly" })
        assertTrue(host.ran.isEmpty())
    }

    @Test
    fun parsesTextModeToolCalls() {
        host.script = { listOf(text("""!say("on it")"""), text("ok"))[it] }
        wake("event")
        assertEquals(listOf("say"), host.ran)
    }

    @Test
    fun dropsRoutineWakesOlderThanLastDirective() {
        host.lastDirectiveAt = now
        wake("task_turn_end", at = host.lastDirectiveAt - 1_000)
        wake("checkin", at = host.lastDirectiveAt - 1_000)
        assertTrue(host.requests.isEmpty())
        wake("player", at = host.lastDirectiveAt - 1_000)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun disabledBrainSkipsLLMCalls() {
        host.behavior = BehaviorConfig(brainEnabled = false)
        playerSays("hello")
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun testNoProgressReTaskLoopTriggersCooldown() {
        host.goalManager.addGoal("build a base")
        host.script = { calls("directTask") }
        repeat(9) { wake("task_turn_end") }
        assertEquals(9, host.requests.size)
        assertTrue(events.any { it.type == "brain_cooldown" })

        wake("checkin")
        assertEquals(9, host.requests.size)
        wake("event")
        assertEquals(10, host.requests.size)
        assertTrue(host.requests.last().any { "made no goal progress" in it.content.orEmpty() })
    }

    @Test
    fun fullProgressLogStillDistinguishesRealGainsFromRepeatedDoneReports() {
        val goal = host.goalManager.addGoal("build a base")
        repeat(20) { host.goalManager.updateProgress(goal.id, "old $it") }
        host.script = { calls("directTask") }
        repeat(20) { i ->
            now += 20_000
            host.goalManager.updateProgress(goal.id, "reported $i")
            brain.onTaskTurnEnd("done", "2", progress = true, gained = i < 12)
            runBlocking { brain.handleWake(brain.takePendingWake()!!) }
            assertEquals(i == 19, events.any { it.type == "brain_cooldown" })
        }
    }

    @Test
    fun goalProgressResetsReTaskCooldown() {
        val goal = host.goalManager.addGoal("build a base")
        host.script = { calls("directTask") }
        repeat(12) {
            host.goalManager.updateProgress(goal.id, "step $it")
            wake("task_turn_end")
        }
        assertFalse(events.any { it.type == "brain_cooldown" })
        assertEquals(12, host.requests.size)
    }

    @Test
    fun testMidActionWakeReportsActionAge() {
        host.actionBusy = true
        host.currentAction = "mine"
        host.currentActionAgeMs = 42_000
        host.progressing = true
        host.blocker = "mine: no pickaxe"
        host.script = { calls("wait") }
        wake("checkin")
        val note = statusNote(0)
        assertTrue("Task is MID-ACTION: `mine` (running 42s, making progress)" in note)
        assertTrue("Last action blocker (verbatim): \"mine: no pickaxe\"" in note)
    }

    @Test
    fun testDecisionHintAppliesOnlyToPlayerWake() {
        host.script = { calls("wait") }
        playerSays("stop that", hint = "Intuition: this reads as a stop request.")
        wake("event")
        assertTrue("[SYSTEM]: Intuition: this reads as a stop request." in statusNote(0))
        assertEquals("STATUS", statusNote(1))
    }

    @Test
    fun skipsCheckInsWhenIdle() {
        host.script = { calls("wait") }
        assertEquals(null, secondsToNextCheckIn(limitS = 600))

        host.goalManager.addGoal("build a base")
        host.selfPrompterDormant = true
        assertEquals(null, secondsToNextCheckIn(limitS = 600))
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun keepsCheckInsFiringDuringLongAction() {
        host.actionBusy = true
        host.currentAction = "mine"
        host.currentActionAgeMs = 300_000
        host.script = { calls("wait") }
        assertEquals(60, secondsToNextCheckIn())
        assertTrue("Task is MID-ACTION: `mine` (running 300s" in statusNote(0))
        assertEquals(60, secondsToNextCheckIn())

        host.actionBusy = false
        host.isProcessing = true
        assertEquals(60, secondsToNextCheckIn())
    }

    @Test
    fun waitOnlyCheckIns() {
        val goal = host.goalManager.addGoal("build a base")
        host.script = { calls("wait") }
        wake("task_turn_end")
        val intervals = List(14) { secondsToNextCheckIn() }
        assertEquals(List(3) { 60 } + List(3) { 120 } + List(3) { 240 } + List(3) { 480 } + listOf(900, 900), intervals)

        host.goalManager.updateProgress(goal.id, "walls up")
        assertEquals(900, secondsToNextCheckIn())
        assertEquals(60, secondsToNextCheckIn())

        repeat(3) { secondsToNextCheckIn() }
        assertEquals(120, secondsToNextCheckIn())
        wake("event")
        assertEquals(60, secondsToNextCheckIn())
    }

    @Test
    fun preemptionDropsPendingWorkButKeepsTheWorldSummary() {
        brain.restoreSummary("camp near river")
        brain.onEvent("SYSTEM", "build tower")
        val previous = brain.currentGeneration()
        brain.preempt()
        assertNotEquals(previous, brain.currentGeneration())
        assertNull(brain.takePendingWake())
        assertEquals("camp near river", brain.getSummary())
        brain.reset()
        assertNull(brain.getSummary())
    }

    @Test
    fun resetClearsConversationHistory() {
        host.script = { listOf(calls("say"), text("done"), text("ok"))[it] }
        playerSays("remember the password is PURPLE")
        brain.reset()
        playerSays("hello")
        assertTrue(host.requests.last().none { "PURPLE" in it.content.orEmpty() })
        assertTrue(host.requests.last().any { it.content == "Steve: hello" })
    }

    @Test
    fun historyTrimsInOneCut() {
        host.script = { calls("wait") }
        fun event(i: Int) {
            now += 1_000
            brain.onEvent("SYSTEM", "event $i " + "x".repeat(1_000))
            brain.takePendingWake()
        }
        repeat(30) { event(it) }
        wake("event")
        assertEquals(30, host.requests[0].count { it.content.orEmpty().startsWith("[SYSTEM]: event") })
        for (i in 30..32) {
            event(i)
            wake("event")
        }
        val trimmed = host.requests[1]
        assertTrue(trimmed.size < host.requests[0].size)
        assertEquals(trimmed[1], host.requests[2][1])
        assertEquals(trimmed[1], host.requests[3][1])
    }

    @Test
    fun continueStatusGatesCheck() {
        host.taskStatus = "continue"
        wake("checkin")
        assertTrue(host.requests.isEmpty())
        assertEquals(1, host.statusAsks)
        assertEquals("false", events.single { it.type == "brain_gated" }.data["brain_call"])
    }

    @Test
    fun blockedOrUncertainStatusWakesBrain() {
        host.taskStatus = "blocked"
        wake("checkin")
        assertEquals(1, host.requests.size)
        assertTrue("reads the Task's objective as blocked" in statusNote(0))
        host.taskStatus = null
        now += 60_000
        wake("checkin")
        assertEquals(2, host.requests.size)
        assertTrue("decision model" !in statusNote(1))
    }

    @Test
    fun gatingSkipsAtMostThreeConsecutiveRoutine() {
        host.taskStatus = "continue"
        playerSays("how is it going?")
        assertEquals(1, host.requests.size)
        assertEquals(0, host.statusAsks)
        repeat(3) {
            now += 60_000
            wake("checkin")
        }
        assertEquals(1, host.requests.size)
        now += 60_000
        wake("checkin")
        assertEquals(2, host.requests.size)
    }

    @Test
    fun budgetTurnEndWithProgressContinuesTask() {
        host.taskStatus = "continue"
        brain.onTaskTurnEnd("budget", "10", progress = true)
        val raw = brain.takePendingWake()!!
        assertTrue(raw.startsWith("turn_budget@"))
        runBlocking { brain.handleWake(raw) }
        assertTrue(host.requests.isEmpty())
        assertEquals(1, host.continued.size)

        brain.onTaskTurnEnd("budget", "10", progress = false)
        assertTrue(brain.takePendingWake()!!.startsWith("task_turn_end@"))
    }

    @Test
    fun uncertainBudgetCheckpointFalls() {
        brain.onTaskTurnEnd("budget", "10", progress = true)
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        assertEquals(1, host.requests.size)
        assertTrue(host.continued.isEmpty())
        assertTrue(events.any { it.type == "brain_turn_start" && it.data["reason"] == "task_turn_end" })
    }

    @Test
    fun llmPausedDropsWakesUntilResumed() {
        host.llmPaused = true
        playerSays("mine iron")
        wake("checkin")
        assertTrue(host.requests.isEmpty())
        assertTrue(host.directives.isEmpty())
        host.llmPaused = false
        playerSays("mine iron")
        assertEquals(1, host.requests.size)
    }

    @Test
    fun resetDropsQueued() {
        brain.onEvent("SYSTEM", "a creeper exploded")
        brain.reset()
        assertEquals(null, brain.takePendingWake())
        wake("player", at = now - 1)
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun inFlightReplyDuringResetIsDiscarded() {
        host.script = {
            brain.reset()
            calls("directTask")
        }
        playerSays("mine iron")
        assertTrue(host.ran.isEmpty())
        assertTrue(host.directives.isEmpty())
        assertTrue(events.any { it.type == "brain_turn_end" })
    }

    @Test
    fun turnEndedByReset() {
        brain.start()
        host.events.emit("turn_end", mapOf("commands_run" to "2", "end_reason" to "reset"))
        Thread.sleep(300)
        assertTrue(host.requests.isEmpty())
        host.events.emit("turn_end", mapOf("commands_run" to "2", "end_reason" to "pause"))
        val deadline = System.currentTimeMillis() + 3_000
        while (host.requests.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, host.requests.size)
    }

    @Test
    fun resetDuringBrainToolLeaves() {
        val resetting = object : BrainHost<ToolSpec> by host {
            override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>): String {
                brain2.reset()
                brain2.onEvent("SYSTEM", "the next run started")
                return "ok"
            }
        }
        brain2 = Brain(resetting, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
        host.script = { listOf(calls("injectNote"), text("hi"))[it] }
        runBlocking { brain2.handleWake("event@${now + 1}") }
        brain2.onPlayerMessage("Steve", "hello")
        runBlocking { brain2.handleWake("player@${now + 1}") }
        assertTrue(host.requests.last().none { it.role == "tool" }, "orphaned tool result: ${host.requests.last()}")
        brain2.shutdown()
    }

    private fun reviewDone() {
        brain.onTaskTurnEnd("done", "2")
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
    }

    private val assignment = TaskDirective("mine")
    private fun prepare(budget: Boolean = false, callback: suspend (() -> Boolean) -> Boolean) {
        brain.prepareStep(assignment, budget, callback)
        brain.readyStepFor(assignment, budget)
    }

    @Test fun staleSuccessCannotConsumeTheNewAssignmentsPlan() {
        val replacement = assignment.copy()
        var checked = 0
        brain.prepareStep(replacement) { claim -> checked++; claim() }
        brain.readyStepFor(assignment, false)
        reviewDone()
        assertEquals(0, checked)
        now += 1_000
        brain.readyStepFor(replacement, false)
        reviewDone()
        assertEquals(1, checked)
        assertEquals(1, host.requests.size)
    }

    @Test fun preparedHandoffSkipsOneDecisionAndCannotReplay() {
        var started = 0
        prepare { claim -> claim().also { if (it) started++ } }
        reviewDone()
        assertTrue(host.requests.isEmpty())
        assertEquals(1, started)
        assertTrue(events.any { it.type == "brain_gated" && it.data["status"] == "prepared" })
        now += 1_000
        reviewDone()
        assertEquals(1, started)
        assertEquals(1, host.requests.size)
    }

    @Test fun immediateFailureOfPreparedRecipeWakesTheCoordinator() {
        prepare { claim ->
            assertTrue(claim())
            host.lastDirectiveAt = now
            brain.onTaskTurnEnd("blocked", "1")
            now++
            true
        }
        reviewDone()
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        assertEquals(1, host.requests.size)
    }

    @Test fun oldResultsCannotRevokeReplacementCheckpoint() {
        val old = TaskDirective("mine")
        val replacement = old.copy()
        var continued = false
        brain.prepareStep(replacement, budget = true) { claim -> claim().also { continued = it } }
        brain.discardStepFor(old)
        brain.readyStepFor(replacement, true)
        brain.onTaskTurnEnd("stopped", "2")
        brain.onTaskTurnEnd("budget", "20", progress = true)
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        assertTrue(continued)
        assertTrue(host.requests.isEmpty())
    }

    @Test fun blockedTurnsWithIncidentalPickupsStillTripCooldown() {
        host.goalManager.addGoal("build")
        host.script = { calls("directTask") }
        repeat(9) {
            now += 10_000
            brain.onTaskTurnEnd("blocked", "1", progress = true, gained = true)
            runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        }
        assertTrue(events.any { it.type == "brain_cooldown" })
    }

    @Test fun rejectedHandoffReplansImmediately() {
        prepare { false }
        reviewDone()
        assertEquals(1, host.requests.size)
    }

    @Test fun pendingCorrectionRevokesEvenAnInFlightCheck() {
        var started = false
        prepare { claim ->
            brain.onPlayerMessage("Steve", "Stop mining")
            claim().also { started = it }
        }
        reviewDone()
        assertFalse(started)
        assertTrue(brain.takePendingWake()!!.startsWith("player@"))
    }

    @Test fun preemptionAndBlockersDiscardTheFollowUp() {
        prepare { error("must be revoked") }
        brain.preempt()
        now += 100
        reviewDone()
        val owner = TaskDirective("mine")
        brain.prepareStep(owner) { error("must be revoked") }
        brain.discardStepFor(owner)
        brain.onTaskTurnEnd("blocked", "1")
        brain.takePendingWake()
        now += 100
        reviewDone()
        assertEquals(2, host.requests.size)
    }

    @Test fun preparedCheckpointNeedsProgressAndOnlyRenewsOnce() {
        prepare(budget = true) { error("zero progress") }
        brain.onTaskTurnEnd("budget", "20", progress = false)
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        assertEquals(1, host.requests.size)
        prepare(budget = true) { claim -> claim() }
        repeat(2) {
            now += 10_000
            brain.onTaskTurnEnd("budget", "20", progress = true)
            runBlocking { brain.handleWake(brain.takePendingWake()!!) }
            assertEquals(1 + it, host.requests.size)
        }
    }

    @Test
    fun coalescesRoutineWakesRightAfterReviewedTaskDone() {
        host.script = { calls("wait") }
        reviewDone()
        assertEquals(1, host.requests.size)
        now += 3_000
        wake("task_turn_end")
        wake("checkin")
        wake("idle")
        assertEquals(1, host.requests.size)
        playerSays("thanks!")
        assertEquals(2, host.requests.size)
        now += 10_000
        wake("checkin")
        assertEquals(3, host.requests.size)
    }

    @Test
    fun newDirective() {
        host.script = { calls("wait") }
        reviewDone()
        now += 2_000
        brain.onTaskTurnEnd("done", "1")
        runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        assertEquals(2, host.requests.size)
        host.lastDirectiveAt = now + 1
        now += 2_000
        wake("task_turn_end")
        assertEquals(3, host.requests.size)
    }

    @Test
    fun testSameObjectiveMidActionTurnsIntoInjectNote() {
        host.actionBusy = true
        host.currentObjective = "Mine 64 cobblestone from the stone floor east of you"
        host.script = { listOf(callWith("directTask", """{"objective":"mine 64 cobblestone east of you","briefing":"the floor is at y=-61"}"""), text("ok"))[it] }
        playerSays("keep going")
        assertEquals(listOf("injectNote"), host.ran)
        assertTrue(events.any { it.type == "brain_tool_result" && "mid-action on the same objective" in (it.data["result"] ?: "") })
    }

    @Test
    fun differentObjective() {
        host.actionBusy = true
        host.currentObjective = "Mine 64 cobblestone"
        host.script = { listOf(
            callWith("directTask", """{"objective":"Shelter for the night"}"""),
            callWith("directTask", """{"objective":"Mine 64 cobblestone","tools":"newAction"}"""),
            text("ok"))[it] }
        playerSays("it's getting dark")
        playerSays("use a script")
        assertEquals(listOf("directTask", "directTask"), host.ran)
    }

    @Test
    fun debouncesBurstOfConsecutiveEvents() {
        val debounced = Brain(host, minIntervalMs = 0, eventDebounceMs = 300)
        host.script = { calls("wait") }
        debounced.onEvent("SYSTEM", "Dusk: no bed")
        runBlocking { debounced.handleWake(debounced.takePendingWake()!!) }
        assertEquals(1, host.requests.size)
        debounced.onEvent("SYSTEM", "You died")
        val second = debounced.takePendingWake()!!
        val turn = Thread { runBlocking { debounced.handleWake(second) } }.also { it.start() }
        Thread.sleep(150)
        assertEquals(1, host.requests.size)
        debounced.onEvent("SYSTEM", "Recovery: go back for the drops")
        turn.join(5_000)
        assertEquals(2, host.requests.size)
        assertTrue(host.requests[1].any { it.content == "[SYSTEM]: You died" })
        assertTrue(host.requests[1].any { it.content == "[SYSTEM]: Recovery: go back for the drops" })
        runBlocking { debounced.handleWake(debounced.takePendingWake()!!) }
        assertEquals(2, host.requests.size)
        debounced.shutdown()
    }

    @Test
    fun playerMessageInterruptsEventDebounce() {
        val debounced = Brain(host, minIntervalMs = 0, eventDebounceMs = 5_000)
        host.script = { calls("wait") }
        debounced.onEvent("SYSTEM", "Dusk: no bed")
        runBlocking { debounced.handleWake(debounced.takePendingWake()!!) }
        debounced.onEvent("SYSTEM", "You died")
        val wake = debounced.takePendingWake()!!
        val started = System.currentTimeMillis()
        val turn = Thread { runBlocking { debounced.handleWake(wake) } }.also { it.start() }
        Thread.sleep(200)
        debounced.onPlayerMessage("Steve", "are you ok?")
        turn.join(5_000)
        assertTrue(System.currentTimeMillis() - started < 3_000)
        assertEquals(2, host.requests.size)
        debounced.shutdown()
    }

    @Test
    fun attachesFreshVisionFrame() {
        host.freshFrame = ImageAttachment("fresh")
        host.script = { listOf(calls("injectNote"), text("ok"))[it] }
        wake("event")
        assertEquals(2, host.requests.size)
        host.requests.forEach { assertEquals(listOf(ImageAttachment("fresh")), it.last().images) }
        assertTrue(host.requests.all { r -> r.dropLast(1).all { it.images == null } })
    }

    @Test
    fun usesToolCapturedFrameOnNextRequest() {
        host.freshFrame = ImageAttachment("fresh")
        host.pendingFrame = ImageAttachment("stale")
        host.onTool = { if (it == "injectNote") host.pendingFrame = ImageAttachment("captured") }
        host.script = { listOf(calls("injectNote"), text("ok"))[it] }
        wake("event")
        assertEquals(listOf(ImageAttachment("fresh")), host.requests[0].last().images)
        assertEquals(listOf(ImageAttachment("captured")), host.requests[1].last().images)
    }

    @Test
    fun resetDuringVisionCaptureAbortsTurn() {
        host.freshFrame = ImageAttachment("fresh")
        host.onCapture = { brain.reset() }
        host.script = { calls("directTask") }
        wake("event")
        assertTrue(host.requests.isEmpty())
        assertTrue(host.ran.isEmpty())
    }

    @Test
    fun wakeQueueEnforcesPriorityOrder() {
        val q = WakeQueue()
        q.offer("checkin", 10)
        q.offer("idle", 20)
        q.offer(Brain.TURN_BUDGET, 30)
        q.offer("task_turn_end", 40)
        q.offer("event", 50)
        q.offer("task_error", 60)
        q.offer("player", 70)
        q.offer("checkin", 99)
        q.offer("idle", 100)
        q.offer("player", 85)

        val drained = generateSequence { q.poll() }.toList()
        assertEquals(
            listOf(
                "player@85",
                "task_error@60",
                "event@50",
                "task_turn_end@40",
                "turn_budget@30",
                "idle@100",
                "checkin@99"
            ),
            drained
        )
    }

    @Test
    fun routineWakeAfterPlayerMessage() {
        now += 10
        brain.onPlayerMessage("Steve", "help!")
        now += 10
        brain.onIdle()
        now += 10
        brain.onTaskTurnEnd("done", "1")
        assertTrue(brain.takePendingWake()!!.startsWith("player@"))
        assertTrue(brain.takePendingWake()!!.startsWith("task_turn_end@"))
        assertTrue(brain.takePendingWake()!!.startsWith("idle@"))
        assertNull(brain.takePendingWake())
    }

    @Test
    fun groupsContent() {
        val combined = LlmResponse(
            content = "Looking up recipe and knowledge",
            toolCalls = listOf(
                ToolCall("b1", function = FunctionCall("recipe", """{"item":"iron_pickaxe"}""")),
                ToolCall("b2", function = FunctionCall("knowledge", """{"query":"iron"}"""))
            ),
            finishReason = "tool_calls",
            usage = null
        )
        host.script = { listOf(combined, calls("say"))[it] }
        playerSays("make an iron pickaxe")

        val secondReq = host.requests[1]
        val assistantIdx = secondReq.indexOfFirst { it.role == "assistant" }
        val assistant = secondReq[assistantIdx]
        assertEquals("Looking up recipe and knowledge", assistant.content)
        assertEquals(listOf("b1", "b2"), assistant.toolCalls!!.map { it.id })
        assertEquals("tool", secondReq[assistantIdx + 1].role)
        assertEquals("b1", secondReq[assistantIdx + 1].toolCallId)
        assertEquals("tool", secondReq[assistantIdx + 2].role)
        assertEquals("b2", secondReq[assistantIdx + 2].toolCallId)
        assertTrue(secondReq.zipWithNext().none { (a, b) -> a.role == "assistant" && b.role == "assistant" })
    }

    @Test
    fun playerTurnHittingMAXITERS() {
        host.script = { iter -> if (iter < 6) calls("recipe") else calls("directTask") }
        playerSays("craft something complicated")

        assertEquals(7, host.requests.size)
        assertTrue("research step limit" in statusNote(6), statusNote(6))
        assertTrue("directTask" in host.ran)
        assertTrue(host.directives.isEmpty())
    }

    @Test
    fun playerTurnFalls() {
        host.script = { calls("recipe") }
        playerSays("craft something complicated")

        assertEquals(7, host.requests.size)
        assertEquals(listOf(TaskDirective(objective = "craft something complicated")), host.directives)
    }

    @Test
    fun checkinWakeNoteMatchesNative() {
        host.script = { calls("wait") }
        host.brainNativeToolCalls = true
        wake("checkin")
        assertTrue("call wait()." in statusNote(0), statusNote(0))
        assertFalse("!wait()" in statusNote(0), statusNote(0))

        host.brainNativeToolCalls = false
        now += 60_000
        wake("checkin")
        assertTrue("call !wait()." in statusNote(1), statusNote(1))
    }

    @Test
    fun testStreamsBrainTokenEvents() {
        host.tokenChunks = listOf("Plan", "ning", "...")
        host.script = { calls("wait") }
        wake("event")

        val streamed = events.filter { it.type == "brain_token" }.map { it.data["text"] }
        assertEquals(listOf("Plan", "ning", "..."), streamed)
        assertTrue(host.events.getRecentEvents().none { it.type == "brain_token" })
    }

    @Test
    fun testHistoryCharsCountsSerializedToolCallArguments() {
        val bigBriefing = "x".repeat(2_500)
        host.script = {
            callWith("directTask", """{"objective":"mine iron","briefing":"$bigBriefing"}""")
        }
        playerSays("get iron")
        assertTrue(brain.historyChars() > 2_500, "historyChars=${brain.historyChars()}")
    }

    @Test
    fun compactionTrimsOlderToolResults() {
        var callNum = 0
        host.summaryScript = { LlmResponse("Summary.", null, "stop", null) }
        host.toolOutput = { "Result ${++callNum}\nline two\n" + "z".repeat(1_100) }
        host.script = { iter -> if (iter % 2 == 0) calls("recipe") else calls("wait") }
        repeat(7) {
            now += 1_000
            wake("event")
        }
        now += 1_000
        host.script = { calls("wait") }
        wake("event")

        val toolResults = host.requests.last().filter { it.role == "tool" }.map { it.content!! }
        assertTrue(toolResults.size >= 5, "expected >= 5 tool results in history, got ${toolResults.size}")
        assertTrue(toolResults.dropLast(4).all { "...(older result, trimmed)" in it }, toolResults.toString())
        assertTrue(toolResults.takeLast(4).all { it.endsWith("z".repeat(20)) }, toolResults.toString())
        assertTrue(host.summaryRequests.isNotEmpty(), "Expected compaction to run with eviction, not cache-busting early trim")
    }

    @Test
    fun compactionSummarizesEvictedTurns() {
        host.summaryScript = { LlmResponse("Steve asked for iron gear; task is mining.", null, "stop", null) }
        host.script = { calls("wait") }
        repeat(20) { i ->
            now += 1_000
            brain.onEvent("SYSTEM", "event $i " + "y".repeat(1_000))
            brain.takePendingWake()
        }
        wake("event")

        assertEquals(1, host.summaryRequests.size)
        assertEquals("Steve asked for iron gear; task is mining.", brain.getSummary())
        assertTrue(events.any { it.type == "llm_summary" })

        now += 1_000
        wake("event")
        val nextReq = host.requests.last()
        assertEquals(
            ChatMessage("system", "Previous Brain conversation summary: Steve asked for iron gear; task is mining."),
            nextReq[1]
        )

        brain.restoreSummary("Restored session context")
        assertEquals("Restored session context", brain.getSummary())
        now += 1_000
        wake("event")
        assertEquals(
            ChatMessage("system", "Previous Brain conversation summary: Restored session context"),
            host.requests.last()[1]
        )

        brain.reset()
        assertNull(brain.getSummary())
        now += 1_000
        playerSays("fresh start")
        assertTrue(host.requests.last().none { "Previous Brain conversation summary:" in it.content.orEmpty() })
    }

    @Test
    fun compactionNeverLeavesOrphanedLeadingToolResult() {
        host.summaryScript = { LlmResponse("Summary of earlier turns.", null, "stop", null) }
        host.script = { if (it % 2 == 0) calls("knowledge") else calls("wait") }
        host.toolOutput = { if (it == "knowledge") "k".repeat(3_500) else "ok" }
        repeat(8) { i ->
            now += 1_000
            brain.onEvent("SYSTEM", "event $i")
            runBlocking { brain.handleWake(brain.takePendingWake()!!) }
        }
        now += 1_000
        wake("checkin")
        val historySent = host.requests.last().filter { it.role != "system" }.dropLast(1)
        assertTrue(historySent.isNotEmpty())
        assertTrue(historySent.first().role != "tool", "Retained history must not start with orphaned tool: ${historySent.map { it.role }}")
    }

    @Test
    fun testTextToolModeContinuesLooping() {
        host.brainNativeToolCalls = false
        host.script = { listOf(text("!knowledge(query=\"battery\")"), text("!say(\"Found it!\")\n!wait()"))[it] }
        playerSays("what is a battery box?")
        assertEquals(2, host.requests.size)
        assertEquals(listOf("knowledge", "say", "wait"), host.ran)
    }

    @Test
    fun brainHostDefaultBrainSummarizerDelegatesToBrainLlm() {
        val minimal = object : BrainHost<ToolSpec> {
            override val events = AgentEvents()
            override val behavior = BehaviorConfig()
            override val goalManager = GoalManager()
            override val lastDirectiveAt = 0L
            override val isProcessing = false
            override val selfPrompterDormant = false
            override val recoveryInFlight = false
            override val llmPaused = false
            override val brainLlm = host.brainLlm
            override val brainNativeToolCalls = true
            override fun brainToolSchemas() = emptyList<ToolSchema>()
            override fun findBrainTool(name: String): ToolSpec? = null
            override fun brainSystemPrompt() = ""
            override fun brainStatusNote(wakeNote: String?) = ""
            override val currentObjective: String? = null
            override val currentAction: String? = null
            override val currentActionAgeMs = -1L
            override val actionBusy = false
            override fun madeProgressWithin(ms: Long) = false
            override suspend fun routineTaskStatus(): String? = null
            override fun continueTask(note: String) {}
            override fun consumeLastBlocker(): String? = null
            override suspend fun submitBrainDirective(directive: TaskDirective): String? = null
            override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>) = "ok"
        }
        assertSame(minimal.brainLlm, minimal.brainSummarizer)
    }

    @Test
    fun prepareBrainTurnRefreshesVolatileStateBeforeBrainStatusNote() {
        var pulseVersion = 0
        val seenVersions = mutableListOf<Int>()
        val refreshing = object : BrainHost<ToolSpec> by host {
            override suspend fun prepareBrainTurn() {
                pulseVersion++
            }
            override fun brainStatusNote(wakeNote: String?): String {
                seenVersions += pulseVersion
                return "pulse=$pulseVersion\n${wakeNote.orEmpty()}"
            }
        }
        val b = Brain(refreshing, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
        host.script = { listOf(calls("recipe"), calls("wait"))[it] }
        b.onPlayerMessage("Steve", "craft a table")
        runBlocking { b.handleWake(b.takePendingWake()!!) }
        assertEquals(listOf(1, 2), seenVersions)
        assertTrue(host.requests[0].last().content!!.startsWith("pulse=1"))
        assertTrue(host.requests[1].last().content!!.startsWith("pulse=2"))
        b.shutdown()
    }

    private lateinit var brain2: Brain<ToolSpec>
}
