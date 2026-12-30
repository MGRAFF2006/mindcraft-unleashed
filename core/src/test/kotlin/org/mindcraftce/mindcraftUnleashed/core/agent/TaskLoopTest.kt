package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionAction
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionResult
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionClient
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionResult
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSchemas
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TaskLoopTest {

    private class FakeTool(override val name: String, override val isAction: Boolean, vararg params: String) : ToolSpec {
        override val description = "test tool"
        override val parameters = params.map { ToolParameter(it, "string", it) }
    }

    private class FakeHost(
        override val events: AgentEvents,
        override val behavior: BehaviorConfig = BehaviorConfig(),
        val llmConfig: LlmConfig = LlmConfig(),
        override val decisions: DecisionService = DecisionService(DecisionConfig(), null, events),
        var directive: TaskDirective? = TaskDirective("collect oak logs")
    ) : TaskHost<ToolSpec> {
        val loop = TaskLoop(this).also { it.onWorkerFailure = { owner -> revoked += owner } }
        var script: (Int) -> LlmResponse = { LlmResponse("idle", null, "stop", null) }
        var onTool: (String, Map<String, Any?>) -> String = { name, _ -> "ok: $name" }
        var onTypedTool: ((String, Map<String, Any?>) -> ToolResult)? = null
        var directiveMessageProvider: ((TaskDirective) -> String?)? = null
        var restrictTools: Boolean = true
        var inventory: String = "empty"
        var pendingFrame: ImageAttachment? = null
        var autoFrame: ImageAttachment? = null
        val requests = mutableListOf<List<ChatMessage>>()
        val schemaNames = mutableListOf<List<String>>()
        val grants = ToolGrants()
        val ran = mutableListOf<Pair<String, Map<String, Any?>>>()
        val chats = mutableListOf<String>()
        val revoked = mutableListOf<TaskDirective?>()
        var completed: String? = null
        var blocker: String? = null

        private val llm = object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                requests += messages
                schemaNames += tools.orEmpty().map { it.function.name }
                return script(requests.size - 1)
            }
        }
        private val tools = listOf(
            FakeTool("mine", true, "block", "count"),
            FakeTool("craft", true, "item", "count"),
            FakeTool("obtain", true, "item", "count"),
            FakeTool("look", false),
            FakeTool("taskDone", false, "summary"),
            FakeTool("requestTools", false, "names", "reason"),
            FakeTool("useTool", false, "name", "args"),
            FakeTool("trade", true, "item"),
            FakeTool("travelToDimension", true, "dimension"),
            FakeTool("chat", false, "message"),
            FakeTool("setGoal", false, "goal")
        ).associateBy { it.name }

        override val scope = CoroutineScope(SupervisorJob())
        override val history = History({ 1_000 }, events) { llm }
        override val goalManager = GoalManager()
        override val currentDirective get() = directive
        override var llmPaused = false

        override fun taskLlmConfigFor(directive: TaskDirective?) = llmConfig
        override fun taskLlmFor(directive: TaskDirective?) = llm
        override fun taskModelLabelFor(directive: TaskDirective?) = "fake"
        override fun buildSystemPrompt(directive: TaskDirective?) = listOf("system")
        override fun buildDirectiveMessage(directive: TaskDirective): String? = directiveMessageProvider?.invoke(directive)
        override fun buildStateSnapshot() = "state"
        override fun inventoryText() = inventory
        override suspend fun autoVisionFrame(config: LlmConfig): ImageAttachment? = autoFrame
        override fun drainPendingVisionFrame(): ImageAttachment? = pendingFrame.also { pendingFrame = null }
        override suspend fun decisionFrame(): ImageAttachment? = null
        override fun toolSchemas(directive: TaskDirective?): List<ToolSchema> {
            val available = availableTools(directive)
            return ToolSchemas.schemasFor(tools.values.filter { available == null || it.name in available })
        }
        override fun availableTools(directive: TaskDirective?): Set<String>? =
            if (!restrictTools) null
            else directive?.let { setOf("mine", "craft", "look", "taskDone", "requestTools", "useTool") + grants.of(it) }
        override fun findTool(name: String) = tools[name]
        override suspend fun runTaskTool(tool: ToolSpec, args: Map<String, Any?>): ToolResult {
            ran += tool.name to args
            if (tool.name == "taskDone") signalTaskComplete(args["summary"]?.toString() ?: "")
            if (tool.name == "requestTools") {
                val d = loop.turnDirective!!
                return ToolResult.fromText(grants.request(d, args.listArg("names")!!, args.stringArg("reason").orEmpty(), availableTools(d)!!) { it in tools })
            }
            if (tool.name == "useTool") {
                val targetName = ToolGrants.normalizeToolName(args.stringArg("name").orEmpty())
                val target = tools[targetName] ?: return ToolResult.failed("Unknown tool: $targetName", ToolCodes.UNKNOWN_TOOL)
                val innerArgs = parseToolArgs(args.stringArg("args").orEmpty())
                return onTypedTool?.invoke(target.name, innerArgs) ?: ToolResult.fromText(onTool(target.name, innerArgs))
            }
            return onTypedTool?.invoke(tool.name, args) ?: ToolResult.fromText(onTool(tool.name, args))
        }
        override fun noteBlocker(text: String) {
            blocker = text
        }
        override fun signalTaskComplete(summary: String?) {
            loop.turnHandoff = "done"
            completed = summary
        }
        override fun signalTaskBlocked(reason: String) {
            loop.turnHandoff = "blocked"
            blocker = reason
        }
        override fun scheduleGoalCheck() {}
        override suspend fun sendChatRp(message: String, targetPlayer: String?, fromTask: Boolean): Boolean {
            chats += message
            return true
        }

        fun run(message: String = "go") = runBlocking { loop.run("Steve", message) }
        fun historyText() = history.getMessages().mapNotNull { it.content }
    }

    private fun calls(vararg calls: Pair<String, String>) = LlmResponse(null,
        calls.mapIndexed { i, (name, args) -> ToolCall("call$i", function = FunctionCall(name, args)) }, "tool_calls", null)

    private fun text(content: String) = LlmResponse(content, null, "stop", null)

    private val mineLog = "mine" to """{"block":"oak_log","count":1}"""
    private val done = "taskDone" to """{"summary":"got logs"}"""

    private val turnEnds = mutableListOf<BrainEvent>()
    private val toolResults = mutableListOf<BrainEvent>()
    private val circuitBreakers = mutableListOf<BrainEvent>()
    private val subscriber: (BrainEvent) -> Unit = {
        if (it.type == "turn_end") turnEnds += it
        if (it.type == "tool_result") toolResults += it
        if (it.type == "task_circuit_breaker") circuitBreakers += it
    }
    private val hosts = mutableListOf<FakeHost>()
    private val events = AgentEvents()

    private fun host(
        behavior: BehaviorConfig = BehaviorConfig(),
        llmConfig: LlmConfig = LlmConfig(),
        decisions: DecisionService = DecisionService(DecisionConfig(), null, events),
        directive: TaskDirective? = TaskDirective("collect oak logs")
    ) = FakeHost(events, behavior, llmConfig, decisions, directive).also { hosts += it }

    private val endReason get() = turnEnds.single().data["end_reason"]

    @BeforeEach
    fun subscribe() {
        events.subscribe(subscriber)
    }

    @AfterEach
    fun unsubscribe() {
        events.unsubscribe(subscriber)
        hosts.forEach { it.scope.cancel() }
    }

    private fun FakeHost.startRoutine(close: () -> Unit = {}, next: suspend () -> RoutineStep) {
        val goal = goalManager.addGoal("Get iron_pickaxe")
        loop.setRoutine(TaskRoutine(directive!!, goal.id, close, advice = { "Check the furnace." }, next = next))
        runBlocking { loop.run(null, "Begin the assigned task.") }
    }

    @Test fun supersededRoutineCannotRevokeANewAssignmentAfterProgress() {
        val h = host()
        val previous = h.directive
        val replacement = TaskDirective("smelt iron")
        h.onTool = { _, _ ->
            if (h.ran.size == 2) {
                h.directive = replacement
                h.loop.setRoutine(null)
            }
            "ok"
        }
        h.startRoutine { RoutineStep.Call("mine", mapOf("block" to "stone")) }
        assertEquals(2, h.ran.size)
        assertEquals("stopped", endReason)
        assertTrue(previous === h.revoked.single())
    }

    @Test fun automaticPossessionCannotStandInForARecipeReceipt() {
        for (status in listOf(ToolStatus.OK, ToolStatus.PARTIAL, ToolStatus.FAILED)) {
            turnEnds.clear()
            val h = host()
            val goal = h.goalManager.addGoal("Get iron_pickaxe")
            h.onTypedTool = { _, _ ->
                h.goalManager.completeGoal(goal.id)
                ToolResult(status, "recipe result")
            }
            h.loop.setRoutine(TaskRoutine(h.directive!!, goal.id, verify = { null }) {
                RoutineStep.Call("craft", mapOf("item" to "iron_pickaxe"))
            })
            runBlocking { h.loop.run(null, "start") }
            assertEquals("blocked", endReason)
            assertNull(h.completed)
            assertEquals(1, h.ran.size)
        }
    }

    @Test fun terminalReceiptIsVerifiedEvenWithOneCommandLeft() {
        for (receipt in listOf(null, "verified")) {
            turnEnds.clear()
            val h = host(behavior = BehaviorConfig(maxCommandsPerGoal = 1, maxCommandsHardCap = 1))
            val goal = h.goalManager.addGoal("Get iron_pickaxe")
            h.loop.setRoutine(TaskRoutine(h.directive!!, goal.id, verify = { receipt }) {
                RoutineStep.Call("craft", mapOf("item" to "iron_pickaxe"))
            })
            runBlocking { h.loop.run(null, "Begin the assigned task.") }
            assertEquals(listOf("craft"), h.ran.map { it.first })
            assertEquals(if (receipt == null) "blocked" else "done", endReason)
            assertEquals(receipt, h.completed)
            assertTrue(h.requests.isEmpty())
        }
    }

    @Test fun routineUsesTheWorkerPipelineWithoutWaitingForTheModel() {
        val h = host()
        var closed = false
        h.startRoutine(close = { closed = true }) {
            when (h.ran.size) {
                0 -> RoutineStep.Call("mine", mapOf("block" to "stone"))
                1 -> RoutineStep.Call("craft", mapOf("item" to "stone_pickaxe"))
                else -> RoutineStep.Done("Stone pickaxe verified")
            }
        }
        assertEquals(listOf("mine", "craft"), h.ran.map { it.first })
        assertEquals(2, toolResults.size)
        assertTrue(h.requests.isEmpty())
        assertTrue(h.completed!!.contains("Check the furnace."))
        assertTrue(closed)
        assertEquals("done", endReason)
    }

    @Test fun knownSuppliesContinueInTheSameWorkerTurnWithoutABlocker() {
        val h = host(behavior = BehaviorConfig(maxCommandsHardCap = 1))
        val assignment = h.directive
        var closed = false
        h.script = { calls(done) }
        h.startRoutine(close = { closed = true }) { RoutineStep.ContinueWithWorker("Gather 4 obsidian.") }
        assertTrue(closed)
        assertTrue(assignment === h.directive)
        assertNull(h.blocker)
        assertTrue(h.requests.single().any {
            it.content.orEmpty().contains("Gather 4 obsidian.") && it.content.orEmpty().contains("Check the furnace.")
        })
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        assertEquals("done", endReason)
    }

    @Test fun retaskDuringCloseDoesNotLeakSuppliesIntoNewHistory() {
        val h = host()
        h.startRoutine(close = {
            h.directive = TaskDirective("Return home")
            h.history.compactForRetask("Gather supplies")
        }) { RoutineStep.ContinueWithWorker("Find cane.") }
        assertTrue(h.requests.isEmpty())
        assertTrue(h.history.getMessages().none { it.content.orEmpty().contains("Find cane.") })
    }

    @Test fun retaskAfterHandoffCannotReadTheOldBriefingBeforeCompaction() {
        val h = host()
        events.subscribe {
            if (it.type == "routine_worker_handoff") h.directive = TaskDirective("Return home")
        }
        h.script = { calls(done) }
        h.startRoutine { RoutineStep.ContinueWithWorker("Find cane.") }
        assertTrue(h.requests.single().none { it.content.orEmpty().contains("Find cane.") })
    }

    @Test fun staleRoutineCannotHandOffToTheWorker() {
        val stopped = host()
        stopped.startRoutine {
            stopped.loop.stop()
            RoutineStep.ContinueWithWorker("Find cane.")
        }
        assertTrue(stopped.requests.isEmpty())
        val changed = host()
        changed.startRoutine {
            changed.goalManager.addGoal("Return home", priority = 10)
            RoutineStep.ContinueWithWorker("Find cane.")
        }
        assertTrue(changed.requests.isEmpty())
    }

    @Test fun inventoryCheckDuringPickupKeepsTheLastAction() {
        val h = host()
        h.onTool = { _, _ ->
            h.goalManager.completeCurrentGoal()
            "Mined one stone"
        }
        h.startRoutine { RoutineStep.Call("mine", mapOf("block" to "stone")) }
        assertEquals("mine", h.history.recentOutcomes(1).single().name)
        assertEquals("1", turnEnds.single().data["commands_run"])
        assertEquals("done", endReason)
    }

    @Test fun firstBlockerEndsRoutineAndPreservesTheReason() {
        val h = host()
        h.onTypedTool = { _, _ -> ToolResult.blocked("No path", "Lava in route", ToolCodes.BLOCKED) }
        h.startRoutine { RoutineStep.Call("mine", mapOf("block" to "iron_ore")) }
        assertEquals(1, h.ran.size)
        assertTrue(h.blocker!!.contains("Lava in route"))
        assertEquals("blocked", endReason)
    }

    @Test fun routineRespectsGrants() {
        val h = host()
        h.startRoutine { RoutineStep.Call("trade", emptyMap()) }
        assertTrue(h.ran.isEmpty())
        assertEquals("blocked", endReason)
    }

    @Test fun routineCannotRunAfterAStopOrGoalChange() {
        val stopped = host()
        stopped.startRoutine {
            stopped.loop.stop()
            RoutineStep.Call("mine", emptyMap())
        }
        assertTrue(stopped.ran.isEmpty())
        val changed = host()
        changed.startRoutine {
            changed.goalManager.addGoal("Return home", priority = 10)
            RoutineStep.Call("mine", emptyMap())
        }
        assertTrue(changed.ran.isEmpty())
        assertNull(changed.completed)
    }

    @Test fun brainCorrectionInterruptsAutomaticExecution() {
        val h = host()
        h.onTool = { name, _ ->
            if (name == "mine") h.loop.enqueueNote("BRAIN", "Stop mining this vein")
            "Mined one stone"
        }
        h.script = { calls(done) }
        h.startRoutine { RoutineStep.Call("mine", mapOf("block" to "stone")) }
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertTrue(h.requests.single().any { it.content?.contains("Stop mining this vein") == true })
    }

    @Test fun correctionWhilePausedPreventsThePendingMine() {
        val h = host()
        val finished = CountDownLatch(1)
        events.isPaused.set(true)
        events.subscribe {
            if (it.type == "paused") {
                h.loop.enqueueNote("BRAIN", "Do not mine")
                events.isPaused.set(false)
                events.resolveIntervention(InterventionResult(InterventionAction.RESUME))
            }
            if (it.type == "turn_end" && it.data["end_reason"] == "done") finished.countDown()
        }
        h.script = { calls(done) }
        h.startRoutine { RoutineStep.Call("mine", emptyMap()) }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
    }

    @Test fun retiredRoutineNeverFallsThroughToAnOrdinaryTool() {
        val h = host()
        val goal = h.goalManager.addGoal("Get iron_pickaxe")
        var guarded = false
        h.loop.setRoutine(TaskRoutine(h.directive!!, goal.id, dispatch = { _, _ ->
            h.loop.stop()
            guarded = true
            ToolResult.cancelled("Recovery was replaced.")
        }) { RoutineStep.Call("mine", emptyMap()) })
        runBlocking { h.loop.run(null, "start") }
        assertTrue(guarded)
        assertTrue(h.ran.isEmpty())
    }

    @Test fun routineRechecksSafetyAfterApproval() {
        val h = host()
        val goal = h.goalManager.addGoal("Get iron_pickaxe")
        events.isPaused.set(true)
        events.subscribe {
            if (it.type == "paused") events.resolveIntervention(InterventionResult(InterventionAction.RESUME))
        }
        h.loop.setRoutine(TaskRoutine(h.directive!!, goal.id, recheck = { "Player left survival" }) {
            RoutineStep.Call("mine", emptyMap())
        })
        runBlocking { h.loop.run(null, "start") }
        assertTrue(h.ran.isEmpty())
        assertTrue(h.blocker!!.contains("Player left survival"))
    }

    @Test fun routineHonorsDashboardIntervention() {
        val h = host()
        events.isPaused.set(true)
        events.subscribe { if (it.type == "paused") h.loop.stop() }
        h.startRoutine { RoutineStep.Call("mine", emptyMap()) }
        assertTrue(h.ran.isEmpty())
        assertEquals("stopped", endReason)
    }

    @Test
    fun stoppingWhileWaitingForApprovalAbortsWithoutRunningTool() {
        val h = host()
        events.isPaused.set(true)
        events.subscribe { if (it.type == "paused") h.loop.stop() }
        h.script = { calls(mineLog) }
        h.run()
        assertTrue(h.ran.isEmpty())
        assertNull(events.pendingIntervention)
        assertEquals("stopped", endReason)
    }

    @Test
    fun runsToolCallsUntilTaskDone() {
        val h = host()
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertEquals("oak_log", h.ran[0].second["block"])
        assertEquals("got logs", h.completed)
        assertEquals(2, h.requests.size)
        assertEquals("done", endReason)
        val toolResults = h.history.getMessages().filter { it.role == "tool" }
        assertEquals(listOf("call0", "call0"), toolResults.map { it.toolCallId })
    }

    @Test
    fun anOldActionCannotReportProgressOnTheReplacementGoal() {
        val h = host()
        h.goalManager.addGoal("get logs")
        h.script = { calls(mineLog) }
        h.onTool = { _, _ ->
            h.loop.stop()
            h.goalManager.clear()
            h.goalManager.addGoal("find shelter")
            "Mined an oak log"
        }
        h.run()
        assertTrue(h.goalManager.getActiveGoal()!!.progressLog.isEmpty())
    }

    @Test
    fun budgetEndReportsTurnProgress() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 1, maxCommandsPerGoal = 1))
        h.script = { calls(mineLog) }
        h.run()
        assertEquals("budget" to "false", turnEnds.last().data.let { it["end_reason"] to it["progress"] })

        h.goalManager.addGoal("collect logs")
        h.run()
        assertEquals("budget" to "true", turnEnds.last().data.let { it["end_reason"] to it["progress"] })
    }

    @Test
    fun llmPausedEndsTurnBeforeNextCall() {
        val h = host()
        h.script = {
            h.llmPaused = true
            calls(mineLog)
        }
        h.run()
        assertEquals(1, h.requests.size)
        assertEquals(listOf("mine"), h.ran.map { it.first })
        assertEquals("budget_paused", turnEnds.last().data["end_reason"])
    }

    @Test
    fun requestIncludesSystemPrompt() {
        val h = host()
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run("get wood")
        val second = h.requests[1]
        assertEquals(ChatMessage("system", "system"), second.first())
        assertEquals("state", second.last().content)
        assertTrue(second.any { it.content == "[Steve]: get wood" })
        assertTrue(second.any { it.role == "tool" && it.content == "ok: mine" })
    }

    @Test
    fun turnBudgetCapsCommandsAcrossResponses() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 3))
        h.script = { calls(mineLog) }
        h.run()
        assertEquals(3, h.ran.size)
        assertEquals(3, h.requests.size)
        assertEquals("budget", endReason)
    }

    @Test
    fun activeGoalScalesCommandBudget() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 1, maxCommandsPerGoal = 2, maxCommandsHardCap = 50))
        h.goalManager.addGoal("build a base").also { h.goalManager.addSubGoal(it.id, "gather wood") }
        h.script = { calls(mineLog) }
        h.run()
        assertEquals(4, h.ran.size)
        assertEquals("budget", endReason)
        assertTrue(h.goalManager.getActiveGoal()!!.progressLog.all { it.startsWith("mine: ok: mine") })
    }

    @Test
    fun perResponseCapRunsPrefix() {
        val h = host(BehaviorConfig(maxCommandsPerResponse = 2), directive = null)
        h.script = { listOf(calls(mineLog, mineLog, mineLog, mineLog), text("ok"))[it] }
        h.run()
        assertEquals(2, h.ran.size)
        assertTrue(h.historyText().any { "Only 2 of the 4 tool calls" in it })
        assertEquals("pause", endReason)
    }

    @Test
    fun nudgesMidDirectivePausesUpToMaxSelfContinues() {
        val h = host(BehaviorConfig(maxSelfContinues = 2))
        h.script = { text("I should probably mine some logs.") }
        h.run()
        assertEquals(3, h.requests.size)
        assertEquals(2, h.historyText().count { "You stopped without finishing the task" in it })
        assertTrue(h.chats.isEmpty())
        assertEquals("pause", endReason)
    }

    @Test
    fun toolExecutionResetsSelfContinueCounter() {
        val h = host(BehaviorConfig(maxSelfContinues = 1))
        h.script = { listOf(text("hmm"), calls(mineLog), text("hmm"), text("hmm"))[it] }
        h.run()
        assertEquals(4, h.requests.size)
        assertEquals(1, h.ran.size)
    }

    @Test
    fun testStopsAtFirstPauseWithoutDirective() {
        val h = host(directive = null)
        h.script = { text("hello there") }
        h.run()
        assertEquals(1, h.requests.size)
        assertEquals(listOf("hello there"), h.chats)
    }

    @Test
    fun testParsesAndRunsTextModeToolCalls() {
        val h = host(llmConfig = LlmConfig(nativeToolCalls = false))
        h.script = { listOf(text("""!mine("oak_log", 3)"""), text("""!taskDone("got logs")"""))[it] }
        h.run()
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertEquals("oak_log", h.ran[0].second["block"])
        assertEquals("3", h.ran[0].second["count"].toString())
        assertTrue(h.chats.isEmpty())
        assertEquals("done", endReason)
    }

    @Test
    fun llmTransportErrorEndsTurnWithoutChat() {
        val h = host()
        h.script = { LlmResponse.error("HTTP 500") }
        h.run()
        assertEquals(1, h.requests.size)
        assertTrue(h.chats.isEmpty())
        assertTrue(h.historyText().last().contains("The LLM request failed (Error: HTTP 500)"))
        assertEquals("llm_error", endReason)
    }

    @Test
    fun replacementDuringPauseJudgmentCannotCompleteTheNewGoal() {
        lateinit var h: FakeHost
        val judge = DecisionClient {
            h.loop.stop()
            h.directive = TaskDirective("build shelter")
            h.loop.stopRequested = false
            DecisionResult(mapOf("status" to Answer.Choice("done", mapOf("done" to 0.95), 0.95)), model = "fake")
        }
        h = host(decisions = DecisionService(DecisionConfig(enabled = true), judge, events))
        h.script = { text("I have the logs.") }
        h.run()
        assertNull(h.completed)
        assertEquals("stopped", endReason)
    }

    @Test
    fun decisionModelMarksPauseAsDone() {
        val judge = DecisionClient {
            DecisionResult(mapOf("status" to Answer.Choice("done", mapOf("done" to 0.95), 0.95)), model = "fake")
        }
        val h = host(decisions = DecisionService(DecisionConfig(enabled = true), judge, events))
        h.script = { text("I have the logs.") }
        h.run()
        assertEquals(1, h.requests.size)
        assertTrue(h.completed!!.startsWith("judged complete by the decision model"))
        assertTrue(h.historyText().none { "You stopped without finishing" in it })
        assertEquals("done", endReason)
    }

    @Test
    fun lowConfidenceDecisionFallsBackToNudge() {
        val judge = DecisionClient {
            DecisionResult(mapOf("status" to Answer.Choice("done", mapOf("done" to 0.5), 0.3)), model = "fake")
        }
        val h = host(BehaviorConfig(maxSelfContinues = 1), decisions = DecisionService(DecisionConfig(enabled = true), judge, events))
        h.script = { text("I have the logs.") }
        h.run()
        assertEquals(2, h.requests.size)
        assertEquals(null, h.completed)
    }

    @Test
    fun recordsUnknownTools() {
        val h = host()
        h.onTool = { name, _ -> if (name == "mine") "Failed to mine.\nBlocker: no pickaxe" else "ok" }
        h.script = { listOf(calls("fly" to "{}"), calls(mineLog), calls("look" to "{}"), calls(done))[it] }
        h.run()
        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content }
        assertTrue(results[0]!!.startsWith("Unknown tool: fly."))
        assertEquals("mine: no pickaxe", h.blocker)
        assertEquals(listOf("mine", "look", "taskDone"), h.ran.map { it.first })
    }

    @Test
    fun refusesUngrantedTool() {
        val h = host()
        h.script = { listOf(calls("trade" to "{}"), calls(done))[it] }
        h.run()
        assertTrue(h.ran.none { it.first == "trade" })
        val result = h.history.getMessages().first { it.role == "tool" }.content!!
        assertTrue("requestTools(names=\"trade\"" in result, result)
    }

    @Test
    fun requestToolsGrantsToolForCurrentDirective() {
        val h = host()
        h.script = { listOf(calls("requestTools" to """{"names":"trade","reason":"buy bread"}"""), calls("trade" to "{}"), calls(done))[it] }
        h.run()
        assertTrue("trade" !in h.schemaNames[0])
        assertTrue("trade" in h.schemaNames[1])
        assertEquals(listOf("requestTools", "trade", "taskDone"), h.ran.map { it.first })
        assertEquals("Task self-granted: trade, reason: buy bread", h.grants.describe(h.directive!!))
        h.directive = TaskDirective("next job")
        assertTrue("trade" !in h.toolSchemas(h.directive).map { it.function.name })
    }

    @Test
    fun refusesSelfGrantForBrainOnlyTools() {
        val h = host()
        h.script = { listOf(calls("requestTools" to """{"names":"travelToDimension,fly"}"""), calls("travelToDimension" to "{}"), calls(done))[it] }
        h.run()
        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertTrue("Only the Brain grants travelToDimension" in results[0], results[0])
        assertTrue("No such tool: fly" in results[0], results[0])
        assertTrue("only the Brain grants it" in results[1], results[1])
        assertTrue(h.ran.none { it.first == "travelToDimension" })
    }

    @Test
    fun toolExceptionReturnsErrorResult() {
        val h = host()
        h.onTool = { name, _ -> if (name == "mine") throw IllegalStateException("boom") else "ok" }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content }
        assertEquals("Error executing 'mine': boom\n[Δ inv: no change]", results[0])
        assertEquals("done", endReason)
    }

    @Test
    fun midTurnNotesAppearInNextRequest() {
        val h = host()
        h.onTool = { name, _ ->
            if (name == "mine") h.loop.enqueueNote("BRAIN", "switch to birch")
            "ok"
        }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        assertTrue(h.requests[1].any { it.content == "[BRAIN]: switch to birch" })
    }

    @Test
    fun stopRequestHaltsTurnAfterActiveTool() {
        val h = host()
        h.onTool = { _, _ ->
            h.loop.stopRequested = true
            "ok"
        }
        h.script = { calls(mineLog) }
        h.run()
        assertEquals(1, h.ran.size)
        assertEquals(1, h.requests.size)
    }

    @Test
    fun stopDuringLLMCallSkipsReturnedTool() {
        val h = host()
        h.script = {
            h.loop.stopRequested = true
            calls(mineLog, mineLog)
        }
        h.run()
        assertTrue(h.ran.isEmpty())
        assertTrue(h.history.getMessages().none { it.role == "tool" || !it.toolCalls.isNullOrEmpty() })
    }

    @Test
    fun stopAfterFirstToolSkipsRemainingCalls() {
        val h = host()
        h.onTool = { _, _ ->
            h.loop.stopRequested = true
            "ok"
        }
        h.script = { calls(mineLog, mineLog, mineLog) }
        h.run()
        assertEquals(1, h.ran.size)
    }

    @Test
    fun replacementStartsAfterStoppedModelReturns() {
        val h = host()
        val finished = CountDownLatch(1)
        events.subscribe { if (it.type == "turn_end" && it.data["end_reason"] == "done") finished.countDown() }
        h.directiveMessageProvider = { it.objective }
        h.script = {
            if (it == 0) {
                // The operator replaces the goal while the old model is still generating.
                h.loop.stop()
                h.history.compactForRetask(h.directive!!.objective)
                h.directive = TaskDirective("craft sticks")
                h.loop.stopRequested = false
                h.loop.enqueueNote("BRAIN", "Begin the assigned task.")
                calls(mineLog)
            } else calls(done)
        }
        h.run()
        assertTrue(finished.await(2, TimeUnit.SECONDS), "The replacement never started")
        assertEquals(listOf("stopped", "done"), turnEnds.map { it.data["end_reason"] })
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        val replacement = h.requests[1]
        assertTrue(replacement.any { it.content == "craft sticks" })
        assertEquals(1, replacement.count { it.content == "[BRAIN]: Begin the assigned task." })
    }

    @Test fun finalCommandLeavesReplacementStartupForTheNextTurnWithoutStop() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 1, maxCommandsHardCap = 1))
        val finished = CountDownLatch(1)
        events.subscribe {
            if (it.type == "message_received" && it.data["content"] == "first note") {
                h.directive = TaskDirective("craft sticks")
                h.loop.continueDirective("Begin the assigned task.")
            }
            if (it.type == "turn_end" && it.data["end_reason"] == "done") finished.countDown()
        }
        h.script = {
            if (it == 0) {
                h.loop.enqueueNote("BRAIN", "first note")
                calls(mineLog)
            } else calls(done)
        }
        h.run()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertTrue(h.requests.last().any { "Begin the assigned task." in it.content.orEmpty() })
    }

    @Test
    fun replacementQueuedDuringNoteDrainBelongsToTheNextTurn() {
        val h = host()
        val finished = CountDownLatch(1)
        events.subscribe {
            if (it.type == "message_received" && it.data["content"] == "first note") {
                h.loop.stop()
                h.directive = TaskDirective("craft sticks")
                h.loop.stopRequested = false
                h.loop.enqueueNote("BRAIN", "Begin the assigned task.")
            }
            if (it.type == "turn_end" && it.data["end_reason"] == "done") finished.countDown()
        }
        h.script = {
            if (it == 0) {
                h.loop.enqueueNote("BRAIN", "first note")
                calls(mineLog)
            } else calls(done)
        }
        h.run()
        assertTrue(finished.await(2, TimeUnit.SECONDS), "The previous note drain took the replacement's wake-up")
        assertEquals(listOf("stopped", "done"), turnEnds.map { it.data["end_reason"] })
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
    }

    @Test
    fun directiveSwapDuringLLMCallDiscards() {
        val h = host()
        h.script = {
            if (it == 0) {
                h.directive = TaskDirective("recover the drops")
                calls(mineLog, mineLog)
            } else {
                calls(done)
            }
        }
        h.run()
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        assertEquals(2, h.requests.size)
        assertTrue(h.requests[1].any { "The directive changed" in (it.content ?: "") })
        assertEquals("done", endReason)
    }

    @Test
    fun directiveSwapDuringToolSkipsRemainingCalls() {
        val h = host()
        h.onTool = { name, _ ->
            if (name == "mine") h.directive = TaskDirective("recover the drops")
            "ok"
        }
        h.script = { listOf(calls(mineLog, mineLog, mineLog), calls(done))[it] }
        h.run()
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertTrue(h.historyText().any { "the 2 remaining tool call(s) of your last reply were not run" in it })
        assertTrue(h.historyText().none { "Only 1 of the 3" in it })
    }

    @Test
    fun directiveSwapDropsTextModeCalls() {
        val h = host(llmConfig = LlmConfig(nativeToolCalls = false))
        h.script = {
            if (it == 0) {
                h.directive = TaskDirective("recover the drops")
                text("on it!\n!mine(\"oak_log\", 3)")
            } else {
                text("""!taskDone("got logs")""")
            }
        }
        h.run()
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        assertTrue(h.chats.isEmpty())
    }

    @Test
    fun retiringDirectiveDuringLLMCallEndsTurn() {
        val h = host()
        h.script = {
            h.directive = null
            calls(mineLog)
        }
        h.run()
        assertTrue(h.ran.isEmpty())
        assertEquals(1, h.requests.size)
    }

    @Test
    fun testBusyLoopQueuesIncomingMessage() {
        val h = host()
        h.onTool = { name, _ ->
            if (name == "mine") runBlocking { h.loop.run("Alex", "come here") }
            "ok"
        }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals(1, turnEnds.size)
        assertTrue(h.requests[1].any { it.content == "[Alex]: come here" })
    }

    @Test
    fun resetDuringLLMCallDiscardsReply() {
        val h = host()
        h.script = {
            h.loop.reset()
            calls(mineLog)
        }
        h.run()
        assertTrue(h.ran.isEmpty())
        assertEquals("reset", endReason)
        assertTrue(h.history.getMessages().none { it.role == "tool" })
    }

    @Test
    fun resetClearsQueuedNotesBeforeNextTurn() {
        val h = host()
        h.script = {
            h.loop.enqueueNote("BRAIN", "switch to birch")
            h.loop.reset()
            calls(mineLog)
        }
        h.run()
        Thread.sleep(200)
        assertEquals(1, h.requests.size)
        h.script = { calls(done) }
        h.run()
        assertEquals(listOf("reset", "done"), turnEnds.map { it.data["end_reason"] })
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        assertTrue(h.historyText().none { "switch to birch" in it })
    }

    @Test
    fun testTypedBlockerSetsHostBlocker() {
        val h = host()
        h.onTypedTool = { name, _ -> if (name == "mine") ToolResult.blocked("Could not finish.", "no pickaxe", ToolCodes.MISSING_TOOL) else ToolResult.ok("ok") }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals("mine: no pickaxe", h.blocker)
        assertEquals("Could not finish.\n[Δ inv: no change]", h.history.getMessages().first { it.role == "tool" }.content)
        val mine = toolResults.first { it.data["tool_name"] == "mine" }
        assertEquals("blocked", mine.data["status"])
        assertEquals("missing_tool", mine.data["code"])
    }

    @Test
    fun onlyPartial() {
        val h = host()
        h.goalManager.addGoal("collect logs")
        val results = ArrayDeque(listOf(
            ToolResult.failed("No reachable oak_log nearby", ToolCodes.NOT_FOUND),
            ToolResult.partial("Mining timed out (2 oak_log so far)", ToolCodes.TIMEOUT),
            ToolResult.ok("Mined from oak_log: 3 oak_log"),
        ))
        h.onTypedTool = { name, _ -> if (name == "mine") results.removeFirst() else ToolResult.ok("ok") }
        h.script = { listOf(calls(mineLog), calls(mineLog), calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals(listOf("mine: Mining timed out (2 oak_log so far)", "mine: Mined from oak_log: 3 oak_log"),
            h.goalManager.getActiveGoal()!!.progressLog)
    }

    @Test
    fun testLegacyTextResultsMapToStatus() {
        val h = host()
        h.onTool = { name, _ -> if (name == "mine") "Error executing 'mine': boom" else "ok" }
        h.script = { listOf(calls(mineLog), calls("fly" to "{}"), calls(done))[it] }
        h.run()
        assertEquals(listOf("failed" to "error", "failed" to "unknown_tool", "ok" to ""),
            toolResults.map { it.data["status"] to it.data["code"] })
    }

    @Test
    fun pauseJudgeReceivesActionResultStatus() {
        var seen: List<String> = emptyList()
        val judge = DecisionClient { req ->
            seen = req.state.jsonObject["recent_action_results"]!!.jsonArray.map { it.jsonPrimitive.content }
            DecisionResult(mapOf("status" to Answer.Choice("blocked", mapOf("blocked" to 0.95), 0.95)), model = "fake")
        }
        val h = host(decisions = DecisionService(DecisionConfig(enabled = true), judge, events))
        h.onTypedTool = { _, _ -> ToolResult.failed("Cannot mine oak_log: it needs an axe", ToolCodes.MISSING_TOOL) }
        h.script = { listOf(calls(mineLog), text("I can't."))[it] }
        h.run()
        assertEquals(listOf("mine (failed, missing_tool): Cannot mine oak_log: it needs an axe"), seen)
        assertTrue(h.blocker!!.startsWith("judged blocked by the decision model (last: mine (failed, missing_tool)"))
    }

    @Test
    fun groupsContent() {
        val h = host()
        val multi = LlmResponse(
            content = "Looking around then mining",
            toolCalls = listOf(
                ToolCall("c1", function = FunctionCall("look", "{}")),
                ToolCall("c2", function = FunctionCall("mine", """{"block":"oak_log","count":1}"""))
            ),
            finishReason = "tool_calls",
            usage = null
        )
        h.script = { listOf(multi, calls(done))[it] }
        h.run("get wood")

        val msgs = h.history.getMessages()
        val assistantIdx = msgs.indexOfFirst { it.role == "assistant" }
        val assistant = msgs[assistantIdx]
        assertEquals("Looking around then mining", assistant.content)
        assertEquals(listOf("c1", "c2"), assistant.toolCalls!!.map { it.id })
        assertEquals("tool", msgs[assistantIdx + 1].role)
        assertEquals("c1", msgs[assistantIdx + 1].toolCallId)
        assertEquals("tool", msgs[assistantIdx + 2].role)
        assertEquals("c2", msgs[assistantIdx + 2].toolCallId)
        assertTrue(msgs.zipWithNext().none { (a, b) -> a.role == "assistant" && b.role == "assistant" })
    }

    @Test
    fun partialBatchExecutionRecords() {
        val h = host(BehaviorConfig(maxCommandsPerResponse = 2), directive = null)
        val four = LlmResponse(
            content = "Doing four steps",
            toolCalls = (0..3).map { ToolCall("c$it", function = FunctionCall("mine", """{"block":"oak_log","count":1}""")) },
            finishReason = "tool_calls",
            usage = null
        )
        h.script = { listOf(four, text("done"))[it] }
        h.run()

        val msgs = h.history.getMessages()
        val firstAssistant = msgs.first { it.role == "assistant" }
        assertEquals("Doing four steps", firstAssistant.content)
        assertEquals(listOf("c0", "c1"), firstAssistant.toolCalls!!.map { it.id })
        val toolIds = msgs.filter { it.role == "tool" }.map { it.toolCallId }
        assertEquals(listOf("c0", "c1"), toolIds)
    }

    @Test
    fun taskDoneStopsRemainingToolCalls() {
        val h = host()
        h.script = { calls(done, mineLog, mineLog) }
        h.run()
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        assertEquals("done", endReason)
        val assistant = h.history.getMessages().single { it.role == "assistant" }
        assertEquals(listOf("taskDone"), assistant.toolCalls!!.map { it.function.name })
    }

    @Test
    fun directiveSwapResetsCommandBudget() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 1))
        h.onTool = { name, _ ->
            if (name == "mine") h.directive = TaskDirective("replacement task")
            "ok"
        }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals(listOf("mine", "taskDone"), h.ran.map { it.first })
        assertEquals("done", endReason)
    }

    @Test
    fun partialBatchStoppedByStopRequested() {
        val h = host()
        h.onTool = { _, _ ->
            h.loop.stopRequested = true
            "ok"
        }
        h.script = {
            LlmResponse(
                content = "Running three",
                toolCalls = listOf(
                    ToolCall("s0", function = FunctionCall("mine", """{"block":"oak_log","count":1}""")),
                    ToolCall("s1", function = FunctionCall("look", "{}")),
                    ToolCall("s2", function = FunctionCall("mine", """{"block":"oak_log","count":1}"""))
                ),
                finishReason = "tool_calls",
                usage = null
            )
        }
        h.run()
        val msgs = h.history.getMessages()
        val assistant = msgs.single { it.role == "assistant" }
        assertEquals("Running three", assistant.content)
        assertEquals(listOf("s0"), assistant.toolCalls!!.map { it.id })
        assertEquals(listOf("s0"), msgs.filter { it.role == "tool" }.map { it.toolCallId })
    }

    @Test
    fun testDirectiveMessageFollowsSystemPrompt() {
        val h = host(directive = TaskDirective("collect oak logs", briefing = "use axe"))
        h.directiveMessageProvider = { d -> "=== YOUR CURRENT TASK ===\n${d.objective}\n${d.briefing}" }
        h.script = { listOf(calls(mineLog), calls(done))[it] }
        h.run("Begin the assigned task.")

        val first = h.requests[0]
        assertEquals(ChatMessage("system", "system"), first[0])
        assertEquals("user", first[1].role)
        assertEquals("=== YOUR CURRENT TASK ===\ncollect oak logs\nuse axe", first[1].content)
        assertEquals("[Steve]: Begin the assigned task.", first[2].content)
        assertEquals("state", first.last().content)

        h.directive = TaskDirective("smelt iron ore")
        h.script = { calls(done) }
        h.run("Begin the assigned task.")
        val next = h.requests.last()
        assertEquals(first[0], next[0])
        assertEquals("user", next[1].role)
        assertTrue("smelt iron ore" in next[1].content!!)
    }

    @Test
    fun captureViewFrameGoesInStateMessage() {
        val captured = ImageAttachment("image/jpeg", "CAPTURED_FRAME")
        val auto = ImageAttachment("image/jpeg", "AUTO_FRAME")
        val h = host(llmConfig = LlmConfig(supportsVision = true))
        h.autoFrame = auto
        h.onTool = { name, _ ->
            if (name == "look") h.pendingFrame = captured
            "ok"
        }
        h.script = { listOf(calls("look" to "{}"), calls(mineLog), calls(done))[it] }
        h.run("inspect then mine")

        assertEquals(listOf(auto), h.requests[0].last().images)
        assertEquals(listOf(captured), h.requests[1].last().images)
        assertTrue("[Captured first-person view attached.]" in h.requests[1].last().content!!)
        assertEquals(listOf(auto), h.requests[2].last().images)
        assertTrue(h.history.getMessages().all { it.images == null })
    }

    @Test
    fun refusesBrainOwnedTools() {
        val h = host(directive = TaskDirective("gather logs"))
        h.restrictTools = false
        h.script = { listOf(calls("chat" to """{"message":"hi"}""", "setGoal" to """{"goal":"x"}"""), calls(done))[it] }
        h.run()
        assertEquals(listOf("taskDone"), h.ran.map { it.first })
        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertTrue(results[0].contains("The Brain owns chat and goals"), results[0])
        assertTrue(results[1].contains("The Brain owns chat and goals"), results[1])

        val h2 = host(directive = TaskDirective("say hi", allowedTools = setOf("chat")))
        h2.restrictTools = false
        h2.script = { listOf(calls("chat" to """{"message":"hi"}"""), calls(done))[it] }
        h2.run()
        assertEquals(listOf("chat", "taskDone"), h2.ran.map { it.first })

        val h3 = host(directive = null)
        h3.restrictTools = false
        h3.script = { listOf(calls("chat" to """{"message":"hi"}"""), text("ok"))[it] }
        h3.run()
        assertEquals(listOf("chat"), h3.ran.map { it.first })
    }

    @Test
    fun allowsDirectSpecialistExecution() {
        val h = host(directive = TaskDirective("buy bread"))
        h.restrictTools = false
        h.script = { listOf(calls("trade" to """{"item":"bread"}""", "travelToDimension" to """{"dimension":"nether"}"""), calls(done))[it] }
        h.run()
        assertEquals(listOf("trade", "taskDone"), h.ran.map { it.first })
        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertTrue("only the Brain grants it" in results[1], results[1])

        val h2 = host(directive = TaskDirective("go nether", allowedTools = setOf("travelToDimension")))
        h2.restrictTools = false
        h2.script = { listOf(calls("travelToDimension" to """{"dimension":"nether"}"""), calls(done))[it] }
        h2.run()
        assertEquals(listOf("travelToDimension", "taskDone"), h2.ran.map { it.first })
    }

    @Test
    fun inventoryDeltaParsesVanilla() {
        assertEquals(
            "+4 oak_log",
            InventoryDelta.diff("Empty inventory", "oak_log x4")
        )
        assertEquals(
            "+1 iron_pickaxe, -3 iron_ingot, -2 stick",
            InventoryDelta.diff("iron_ingot x5, stick x4", "iron_pickaxe (250/250), iron_ingot x2, stick x2")
        )
        assertEquals(
            "+2 sample_mod:su \"Power, Unit\"",
            InventoryDelta.diff("(empty)", """sample_mod:su "Power, Unit" x2""")
        )
        assertEquals(
            null,
            InventoryDelta.diff("iron_pickaxe (250/250)", "iron_pickaxe (246/250)")
        )
    }

    @Test
    fun appendsObservedInventoryDeltas() {
        val h = host()
        h.goalManager.addGoal("stock food")
        h.inventory = "emerald x4"
        h.onTypedTool = { name, _ ->
            when (name) {
                "trade" -> {
                    h.inventory = "emerald x2, bread x6"
                    ToolResult.ok("Traded for 6 bread.")
                }
                "mine" -> ToolResult.blocked("No pickaxe.", "need iron_pickaxe", ToolCodes.MISSING_TOOL)
                else -> ToolResult.ok("ok")
            }
        }
        h.script = {
            listOf(
                calls("useTool" to """{"name":"trade","args":"{\"item\":\"bread\"}"}"""),
                calls("useTool" to """{"name":"mine","args":"{\"block\":\"iron_ore\"}"}"""),
                calls(done)
            )[it]
        }
        h.run()

        val results = h.history.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertEquals("Traded for 6 bread.\n[Δ inv: +6 bread, -2 emerald]", results[0])
        assertEquals("No pickaxe.\n[Δ inv: no change]", results[1])
        assertEquals("mine: need iron_pickaxe", h.blocker)
        assertTrue(h.goalManager.getActiveGoal()!!.progressLog.any { it.startsWith("trade: Traded for 6 bread.") })
    }

    private val oneObsidian = "obtain" to """{"item":"obsidian","count":1}"""
    private val heldObsidian = ToolResult.ok("Already holding 3. For one more use count=4.", ToolCodes.NO_PROGRESS)

    @Test
    fun repeatedSatisfiedTotalsReturnTheCorrectionToTheBrainWithoutLoggingProgress() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 3))
        h.restrictTools = false
        h.goalManager.addGoal("Craft enchanting table")
        h.inventory = "obsidian x3"
        h.onTypedTool = { _, _ -> heldObsidian }
        val wrapped = "useTool" to """{"name":"obtain","args":"{\"count\":1,\"item\":\"obsidian\"}"}"""
        h.script = { listOf(calls(oneObsidian), calls(wrapped), calls(oneObsidian), calls(done))[it] }
        h.run()

        assertEquals(3, h.requests.size)
        assertEquals("blocked", endReason)
        assertEquals("already_held", circuitBreakers.single().data["trigger"])
        assertTrue("count=4" in h.blocker!!)
        assertTrue(h.historyText().any { "Do not repeat" in it && "count=4" in it })
        assertTrue(h.goalManager.getActiveGoal()!!.progressLog.none { "Already holding" in it })
    }

    @Test
    fun aCorrectedTotalResetsTheAlreadyHeldLoop() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 2))
        h.restrictTools = false
        h.inventory = "obsidian x3"
        h.onTypedTool = { _, args ->
            if (args["count"].toString() == "4") {
                h.inventory = "obsidian x4"
                ToolResult.ok("Gathered one obsidian")
            } else heldObsidian
        }
        val four = "obtain" to """{"item":"obsidian","count":4}"""
        h.script = { listOf(calls(oneObsidian), calls(four), calls(oneObsidian), calls(done))[it] }
        h.run()
        assertEquals("done", endReason)
        assertTrue(circuitBreakers.isEmpty())
    }

    @Test
    fun unmarkedSuccessAndDisabledRepeatLimitAllowRepeatedTotals() {
        for (limit in listOf(0, 2)) {
            val h = host(BehaviorConfig(maxRepeatedToolFailures = limit))
            h.restrictTools = false
            h.onTypedTool = { _, _ -> if (limit == 0) heldObsidian else ToolResult.ok(heldObsidian.text) }
            h.script = { if (it < 3) calls(oneObsidian) else calls(done) }
            h.run()
            assertEquals("done", turnEnds.last().data["end_reason"])
        }
        assertTrue(circuitBreakers.isEmpty())
    }

    @Test
    fun testCircuitBreakerNudgesOn2xRepeatFailure() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 3, maxConsecutiveFailedActions = 5))
        h.onTypedTool = { _, _ -> ToolResult.failed("No reachable oak_log nearby", ToolCodes.NOT_FOUND) }
        val mineA = "mine" to """{"block":"oak_log","count":4}"""
        val mineB = "mine" to """{"count":4,"block":"oak_log"}"""
        val mineViaUseTool = "useTool" to """{"name":"mine","args":"{\"block\":\"oak_log\",\"count\":4}"}"""
        h.script = { listOf(calls(mineA), calls(mineB), calls(mineViaUseTool), calls(done))[it] }
        h.run()

        assertEquals(3, h.requests.size)
        assertEquals("blocked", endReason)
        assertTrue(h.blocker!!.startsWith("Circuit breaker:"), h.blocker)
        assertTrue("No reachable oak_log nearby" in h.blocker!!, h.blocker)
        assertTrue(h.historyText().any { "Repeat failure (2x) on mine with identical arguments" in it }, h.historyText().toString())
        assertEquals(1, circuitBreakers.size)
        assertEquals("repeat_failure", circuitBreakers.single().data["trigger"])
        assertEquals("mine", circuitBreakers.single().data["tool_name"])
    }

    @Test
    fun circuitBreakerTripsOnConsecutiveFailedActions() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 3, maxConsecutiveFailedActions = 5))
        h.onTypedTool = { _, _ -> ToolResult.failed("Blocked path", ToolCodes.UNREACHABLE) }
        h.script = { i -> calls("mine" to """{"block":"ore_$i","count":1}""") }
        h.run()

        assertEquals(5, h.requests.size)
        assertEquals("blocked", endReason)
        assertTrue(h.blocker!!.startsWith("Circuit breaker: 5 consecutive failed actions"), h.blocker)
        assertEquals("consecutive_failed_actions", circuitBreakers.last().data["trigger"])

        circuitBreakers.clear()
        val h2 = host(BehaviorConfig(maxRepeatedToolFailures = 3, maxConsecutiveFailedActions = 5))
        var step = 0
        h2.onTypedTool = { name, _ ->
            if (name == "mine") {
                step++
                if (step == 3) {
                    h2.inventory = "oak_log x2"
                    ToolResult.ok("Mined 2 oak_log")
                } else {
                    ToolResult.failed("No oak_log", ToolCodes.NOT_FOUND)
                }
            } else ToolResult.ok("ok")
        }
        h2.script = {
            listOf(
                calls(mineLog), calls(mineLog),
                calls("mine" to """{"block":"birch_log","count":1}"""),
                calls(mineLog), calls(mineLog),
                calls(done)
            )[it]
        }
        h2.run()
        assertEquals("done", turnEnds.last().data["end_reason"])
        assertTrue(circuitBreakers.isEmpty())

        val h3 = host(BehaviorConfig(maxRepeatedToolFailures = 3, maxConsecutiveFailedActions = 5))
        var callsSeen = 0
        h3.onTypedTool = { name, _ ->
            if (name == "mine") {
                callsSeen++
                if (callsSeen == 2) h3.directive = TaskDirective("new directive")
                ToolResult.failed("No oak_log", ToolCodes.NOT_FOUND)
            } else ToolResult.ok("ok")
        }
        h3.script = { listOf(calls(mineLog), calls(mineLog), calls(mineLog), calls(mineLog), calls(done))[it] }
        h3.run()
        assertEquals("done", turnEnds.last().data["end_reason"])
        assertTrue(circuitBreakers.isEmpty())
    }

    @Test
    fun circuitBreakerStillTrips() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 3, maxConsecutiveFailedActions = 5))
        h.goalManager.addGoal("gather iron")
        h.onTypedTool = { name, args ->
            if (name == "mine") ToolResult.failed("No oak_log", ToolCodes.NOT_FOUND)
            else ToolResult.ok("Moved to ${args["x"] ?: 0}")
        }
        val noopMove = "craft" to """{"item":"stick","count":1}"""
        // no-progress actions between failures shouldn't reset the repeat counter
        h.script = {
            listOf(
                calls(mineLog),
                calls(noopMove),
                calls(mineLog),
                calls(noopMove),
                calls(mineLog)
            )[it]
        }
        h.run()
        assertEquals("blocked", endReason)
        assertTrue(h.blocker!!.startsWith("Circuit breaker: 'mine' failed 3x"), h.blocker)
        assertTrue(h.historyText().any { "[Δ inv: no change]" in it && "Moved to" in it }, h.historyText().toString())
    }

    @Test
    fun requestedRefreshWaitsForToolAndKeepsDirectiveAndFailureBudget() {
        val h = host(directive = TaskDirective("collect wood", briefing = "Do not touch the house"))
        h.directiveMessageProvider = { "${it.objective}. ${it.briefing}" }
        h.script = { calls(mineLog) }
        h.onTypedTool = { _, _ ->
            if (h.ran.size == 2) {
                assertTrue(h.loop.requestContextRefresh())
                assertTrue(events.getRecentEvents().none { it.type == "worker_context_refreshed" })
                h.loop.enqueueNote("BRAIN", "Stay on dry land")
            }
            ToolResult.blocked("No drops", "The target is inside a wall", ToolCodes.BLOCKED)
        }
        h.run()
        assertEquals("blocked", endReason)
        assertEquals(3, h.ran.size)
        val refreshed = h.requests.last()
        assertTrue(refreshed.none { it.role == "assistant" || it.role == "tool" })
        assertTrue(refreshed.any { "collect wood. Do not touch the house" in it.content.orEmpty() })
        assertTrue(refreshed.any { "The target is inside a wall" in it.content.orEmpty() })
        assertTrue(refreshed.any { "Stay on dry land" in it.content.orEmpty() })
        assertEquals("state", refreshed.last().content)
        val event = events.getRecentEvents().single { it.type == "worker_context_refreshed" }
        assertEquals(mapOf("reason" to "requested"), event.data)
    }

    @Test
    fun periodicWorkerRefreshStaysWithinCommandBudgetAndDoesNotCallSummarizer() {
        val h = host(BehaviorConfig(maxCommandsPerTurn = 21))
        h.script = { calls(mineLog) }
        h.run()
        assertEquals("budget", endReason)
        assertEquals(21, h.requests.size)
        assertTrue(h.requests.all { request -> request.count { it.role == "assistant" } < 8 })
        assertTrue(h.requests.all { request -> request.count { "[Task checkpoint]" in it.content.orEmpty() } <= 1 })
        assertTrue(events.getRecentEvents().count { it.type == "worker_context_refreshed" && it.data["reason"] == "automatic" } >= 2)
    }

    @Test
    fun refreshCannotLeakAcrossIdenticalRetaskOrStopOrIntoDirectChat() {
        val h = host()
        h.script = { calls(done) }
        assertTrue(h.loop.requestContextRefresh())
        h.directive = h.directive!!.copy()
        h.run()
        assertTrue(h.loop.requestContextRefresh())
        h.loop.stop()
        assertTrue(!h.loop.requestContextRefresh())
        h.run()
        assertTrue(h.loop.requestContextRefresh())
        h.loop.reset()
        h.run()
        val chat = host(directive = null)
        assertTrue(!chat.loop.requestContextRefresh())
        chat.run()
        assertTrue(events.getRecentEvents().none { it.type == "worker_context_refreshed" })
    }

    @Test
    fun historySummaryBecomesUserMessageAfterDirective() {
        val h = host()
        h.directiveMessageProvider = { d -> "=== YOUR CURRENT TASK ===\n${d.objective}" }
        h.history.restoreSummary("Earlier work summary")
        h.script = { calls(done) }
        h.run()
        val sent = h.requests.first()
        assertEquals(1, sent.count { it.role == "system" }, "only the system prompt should be system: ${sent.map { it.role }}")
        assertEquals("system", sent[0].role)
        assertEquals("user", sent[1].role)
        assertTrue("YOUR CURRENT TASK" in sent[1].content.orEmpty())
        assertEquals("user", sent[2].role)
        assertTrue("Earlier work summary" in sent[2].content.orEmpty())
    }

    @Test
    fun testBrainDisabledHostWithDirectiveCan() {
        val h = host(BehaviorConfig(brainEnabled = false), directive = TaskDirective("say hello"))
        h.restrictTools = false
        h.script = { listOf(calls("chat" to """{"message":"hello!"}"""), calls(done))[it] }
        h.run()
        assertTrue(h.ran.any { it.first == "chat" }, "ServerBot-like host with brainEnabled=false must allow chat: ${h.ran}")
        assertEquals("done", endReason)
    }

    @Test
    fun brainDisabledHostDeliversPlainProseChat() {
        val direct = host(BehaviorConfig(brainEnabled = false, maxSelfContinues = 2), directive = TaskDirective("hi there"))
        direct.script = { text("Hey! Doing great, what do you need?") }
        direct.run()
        assertEquals(listOf("Hey! Doing great, what do you need?"), direct.chats)
        assertEquals(1, direct.requests.size)
        assertTrue(direct.historyText().none { "You stopped without finishing" in it })

        val supervised = host(BehaviorConfig(brainEnabled = true, maxSelfContinues = 1), directive = TaskDirective("hi there"))
        supervised.script = { text("Internal thought only") }
        supervised.run()
        assertTrue(supervised.chats.isEmpty())
        assertEquals(2, supervised.requests.size)
    }

    @Test
    fun testInventoryDeltaIgnoresNotConnectedSentinel() {
        assertNull(InventoryDelta.diff("oak_log x12", "Not connected"))
        assertNull(InventoryDelta.diff("Not connected", "oak_log x12"))
    }

    @Test
    fun circuitBreakerDisabledWhenMaxRepeatedToolFailuresIsZero() {
        val h = host(BehaviorConfig(maxRepeatedToolFailures = 0, maxConsecutiveFailedActions = 2))
        h.onTypedTool = { _, _ -> ToolResult.failed("No oak_log", ToolCodes.NOT_FOUND) }
        h.script = { listOf(calls(mineLog), calls(mineLog), calls(mineLog), calls(done))[it] }
        h.run()
        assertEquals("done", endReason)
        assertTrue(circuitBreakers.isEmpty())
        assertTrue(h.historyText().none { "Repeat failure (2x)" in it }, "Nudge must not fire when circuit breaker is disabled")
    }
}
