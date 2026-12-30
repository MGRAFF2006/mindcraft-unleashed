package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionAction
import org.mindcraftce.mindcraftUnleashed.core.api.InterventionResult
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParser
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipException

private val thinkTagRegex = Regex("<think>(.*?)</think>", RegexOption.DOT_MATCHES_ALL)

class TaskLoop<T : ToolSpec>(private val agent: TaskHost<T>) {
    private val logger = LoggerFactory.getLogger("MindcraftAgent")
    private val processing = AtomicBoolean(false)
    private val routine = AtomicReference<TaskRoutine?>()
    internal var onWorkerCheckpoint: (TaskDirective?, Boolean) -> Unit = { _, _ -> }
    internal var onWorkerFailure: (TaskDirective?) -> Unit = {}

    internal fun setRoutine(value: TaskRoutine?) {
        routine.getAndSet(value)?.close?.invoke()
    }

    internal fun ownsRoutine(directive: TaskDirective) = routine.get()?.directive === directive && !stopRequested

    private fun retireRoutine(value: TaskRoutine) {
        if (routine.compareAndSet(value, null)) value.close()
    }

    @Volatile
    var stopRequested = false

    // "done", "blocked", "stopped", "llm_error", "reset" or "paused", cleared each turn
    @Volatile
    var turnHandoff: String? = null

    // directive from the latest request so a handoff retires the right one
    @Volatile
    var turnDirective: TaskDirective? = null
        private set

    val isProcessing: Boolean get() = processing.get()

    private data class Note(val sender: String, val content: String, val continuation: Boolean = false)
    private val pendingSystemNotes = ArrayDeque<Note>()

    private val epoch = AtomicInteger()
    private val stopEpoch = AtomicInteger()
    private data class Refresh(val directive: TaskDirective, val stopEpoch: Int)
    private val refreshRequested = AtomicReference<Refresh?>()

    // Queue a worker-only refresh at the next request boundary. Never interrupt an in-flight tool.
    fun requestContextRefresh(): Boolean {
        val whenRequested = stopEpoch.get()
        val directive = agent.currentDirective ?: return false
        if (stopRequested) return false
        refreshRequested.set(Refresh(directive, whenRequested))
        return whenRequested == stopEpoch.get() && agent.currentDirective === directive
    }

    // aborts the turn and drops any in-flight reply
    fun reset() {
        epoch.incrementAndGet()
        stop()
    }

    // ends the turn as "stopped" without waking the brain
    fun stop() {
        setRoutine(null)
        synchronized(pendingSystemNotes) {
            stopEpoch.incrementAndGet()
            stopRequested = true
            refreshRequested.set(null)
            pendingSystemNotes.clear()
        }
        agent.events.resolveIntervention(InterventionResult(InterventionAction.ABORT))
    }

    fun enqueueNote(sender: String, content: String) = enqueue(Note(sender, content))

    // Only the scheduler can resume an automatic route. An injected Brain note is new guidance.
    internal fun continueDirective(message: String) = enqueue(Note("BRAIN", message, continuation = true))

    private fun enqueue(note: Note) {
        synchronized(pendingSystemNotes) { pendingSystemNotes.addLast(note) }
        if (!processing.get()) agent.scope.launch { run(null, null) }
    }

    fun removeQueuedNotesFrom(sender: String) {
        synchronized(pendingSystemNotes) { pendingSystemNotes.removeAll { it.sender == sender } }
    }

    suspend fun run(sender: String?, message: String?) {
        if (!processing.compareAndSet(false, true)) {
            if (sender != null && message != null) enqueueNote(sender, message)
            return
        }
        try {
            val turnEpoch = epoch.get()
            val turnStopEpoch = stopEpoch.get()
            stopRequested = false
            turnHandoff = null
            turnDirective = null
            agent.drainPendingVisionFrame()
            if (sender != null && message != null) {
                routine.get()?.let(::retireRoutine)
                agent.history.addUserMessage(sender, message)
            }
            val hadNotes = drainSystemNotes(turnStopEpoch)
            if (message == null && !hadNotes) return
            if (stopRequested || stopEpoch.get() != turnStopEpoch) return
            if (agent.currentDirective == null) agent.history.foldIfNeeded()
            var commandsRun = 0
            var iterations = 0
            var selfContinues = 0
            var budget = commandBudget()
            var routineBriefing: Pair<TaskDirective, String>? = null
            var pendingCapturedFrame: ImageAttachment? = null
            val tracker = TurnTracker()
            val inventoryAtStart = agent.inventoryText()
            val progressAtStart = agent.goalManager.lastProgressAtMs
            agent.events.emit("turn_start", mapOf(
                "sender" to (sender ?: "SYSTEM"),
                "message" to (message ?: "(system event)"),
                "budget" to budget.toString(),
                "goal" to (agent.goalManager.getActiveGoal()?.description ?: "")
            ))

            while (true) {
                if (epoch.get() != turnEpoch) {
                    turnHandoff = "reset"
                    break
                }
                budget = maxOf(budget, commandBudget())
                val exhausted = commandsRun >= budget || iterations >= agent.behavior.maxCommandsHardCap
                drainSystemNotes(turnStopEpoch, preserveReplacement = exhausted)
                if (stopRequested || stopEpoch.get() != turnStopEpoch) {
                    if (turnHandoff == null) turnHandoff = "stopped"
                    break
                }
                if (exhausted) break
                iterations++
                if (agent.llmPaused) {
                    turnHandoff = BudgetedLlmClient.PAUSED
                    break
                }
                if (agent.currentDirective == null) agent.history.foldIfNeeded(midTurn = true)

                val refreshFor = refreshRequested.getAndSet(null)
                val directive = agent.currentDirective
                if (directive != null) {
                    val requested = refreshFor != null && refreshFor.directive === directive &&
                        refreshFor.stopEpoch == turnStopEpoch
                    val refreshed = agent.history.refreshWorkerIfNeeded(requested) {
                        agent.currentDirective === directive && !stopRequested && stopEpoch.get() == turnStopEpoch
                    }
                    if (refreshed) {
                        agent.events.emit("worker_context_refreshed", mapOf(
                            "reason" to if (requested) "requested" else "automatic"
                        ))
                    }
                }
                if (stopRequested || stopEpoch.get() != turnStopEpoch || agent.currentDirective !== directive) continue
                turnDirective = directive
                val plan = routine.get()?.takeIf { it.directive === directive }
                if (plan != null) {
                    when (val result = runRoutineStep(plan, turnStopEpoch)) {
                        is RoutineOutcome.Handoff -> {
                            // Internal transition only. Leave the last permitted iteration for the worker.
                            iterations--
                            routineBriefing = plan.directive to result.briefing
                            agent.events.emit("routine_worker_handoff")
                        }
                        RoutineOutcome.Executed -> commandsRun++
                        RoutineOutcome.Finished -> break
                        RoutineOutcome.Aborted -> return
                        RoutineOutcome.Reassess -> Unit
                    }
                    if (turnHandoff != null) break
                    continue
                }
                val selectedTaskLlmConfig = agent.taskLlmConfigFor(directive)
                val selectedTaskLlm = agent.taskLlmFor(directive)
                val selectedTaskModel = agent.taskModelLabelFor(directive)
                val systemPrompt = agent.buildSystemPrompt(directive)
                val directiveMessage = directive?.let { agent.buildDirectiveMessage(it) }?.takeIf { it.isNotBlank() }
                val capturedFrame = pendingCapturedFrame.also { pendingCapturedFrame = null }
                    ?: agent.drainPendingVisionFrame()
                val stepFrame = if (selectedTaskLlmConfig.supportsVision) {
                    capturedFrame ?: agent.autoVisionFrame(selectedTaskLlmConfig)
                } else null
                val fromCaptureTool = capturedFrame != null && stepFrame === capturedFrame
                val messageList = buildList {
                    systemPrompt.forEach { add(ChatMessage("system", it)) }
                    directiveMessage?.let { add(ChatMessage("user", it)) }
                    // A retask can publish its new directive before clearing shared history.
                    // Keep the shopping list local to this turn and its original assignment.
                    routineBriefing?.takeIf { it.first === directive }?.let {
                        add(ChatMessage("user", "[SYSTEM]: ${it.second}"))
                    }
                    // strip images for text-only models and demote summary system msgs to user so there's only one system msg
                    val history = agent.history.getMessages().map { m ->
                        val noImg = if (!selectedTaskLlmConfig.supportsVision && m.images != null) m.copy(images = null) else m
                        if (directiveMessage != null && noImg.role == "system") {
                            ChatMessage("user", "[SYSTEM]: ${noImg.content.orEmpty()}")
                        } else noImg
                    }
                    addAll(history)
                    if (directive != null) {
                        val stateText = if (fromCaptureTool) {
                            agent.buildStateSnapshot() + "\n[Captured first-person view attached.]"
                        } else {
                            agent.buildStateSnapshot()
                        }
                        add(ChatMessage("user", stateText,
                            images = stepFrame?.let { listOf(it) }))
                    } else if (stepFrame != null) {
                        val label = if (fromCaptureTool) "[SYSTEM]: The captured first-person view is attached to this message."
                            else "[SYSTEM]: Current first-person view attached."
                        add(ChatMessage("user", label, images = listOf(stepFrame)))
                    }
                }

                agent.events.emit("llm_request", mapOf(
                    "message_count" to messageList.size.toString(),
                    "has_tools" to selectedTaskLlmConfig.nativeToolCalls.toString(),
                    "model" to selectedTaskModel,
                    "model_id" to (directive?.modelId ?: ""),
                    "provider" to selectedTaskLlmConfig.provider
                ))

                val response = selectedTaskLlm.chatCompletion(
                    messages = messageList,
                    tools = if (selectedTaskLlmConfig.nativeToolCalls) agent.toolSchemas(directive) else null,
                    onToken = { chunk ->
                        agent.events.emit("llm_token", mapOf("text" to chunk))
                    }
                )
                if (response.finishReason == BudgetedLlmClient.PAUSED) {
                    turnHandoff = BudgetedLlmClient.PAUSED
                    break
                }

                agent.events.emit("llm_response", mapOf(
                    "content" to (response.content?.take(200) ?: ""),
                    "finish_reason" to (response.finishReason ?: ""),
                    "has_tool_calls" to (if (response.toolCalls.isNullOrEmpty()) "false" else "true"),
                    "model" to selectedTaskModel,
                    "model_id" to (directive?.modelId ?: ""),
                    "provider" to selectedTaskLlmConfig.provider
                ) + (response.usage ?: Usage()).eventFields())

                if (epoch.get() != turnEpoch) {
                    turnHandoff = "reset"
                    break
                }
                if (stopRequested || stopEpoch.get() != turnStopEpoch) break
                if (directiveReplaced(directive)) {
                    noteDirectiveChanged(response.toolCalls?.size ?: ToolParser.parse(response.content.orEmpty(), agent::findTool).size)
                    if (agent.currentDirective == null) break
                    commandsRun = 0
                    selfContinues = 0
                    pendingCapturedFrame = null
                    agent.drainPendingVisionFrame()
                    tracker.reset()
                    continue
                }

                if (response.isError) {
                    val detail = (response.content ?: "unknown error").lineSequence().first().take(200)
                    logger.error("Task LLM request failed: {}", detail)
                    agent.history.addUserMessage("SYSTEM",
                        "The LLM request failed ($detail) after retries; this turn was cut short.")
                    agent.events.emit("error", mapOf(
                        "message" to "Task LLM request failed: $detail"
                    ))
                    turnHandoff = "llm_error"
                    break
                }

                if (response.finishReason == "length" && response.toolCalls.isNullOrEmpty()) {
                    agent.history.addUserMessage("SYSTEM",
                        "Your last reply reached the output limit before any tool call, so nothing ran. Think briefly and call " +
                            "a tool now; split long content (a program, a file) into smaller pieces or several calls.")
                }

                response.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                    agent.events.emit("thinking", mapOf(
                        "content" to reasoning,
                        "is_parsed_think" to "true"
                    ))
                }

                var responseCommands = 0
                var plannedCommands = 0
                var directiveChanged = false
                var sentDirectChat = false
                val perResponseCap = agent.behavior.maxCommandsPerResponse
                val pendingCircuitNudges = mutableListOf<String>()

                if (response.toolCalls.isNullOrEmpty()) {
                    response.content?.let { text ->
                        agent.history.addAssistantReply(text)
                        emitThinkingEvents(text)

                        val parsed = ToolParser.parse(text, agent::findTool)
                        // with the brain enabled, plain task prose is thinking rather than chat
                        if (parsed.isEmpty() && (directive == null || !agent.behavior.brainEnabled)) {
                            val chatText = text.replace(Regex("![a-zA-Z]+\\([^)]*\\)"), "").trim()
                            val cleanChat = thinkTagRegex.replace(chatText, "").trim()
                            if (cleanChat.isNotBlank()) {
                                agent.sendChatRp(cleanChat, sender, fromTask = true)
                                agent.events.emit("chat_sent", mapOf("message" to cleanChat))
                                sentDirectChat = true
                            }
                        }
                        plannedCommands = parsed.size
                        for (call in parsed) {
                            if (commandsRun >= budget || responseCommands >= perResponseCap || stopRequested || turnHandoff != null) break
                            if (directiveReplaced(directive)) {
                                directiveChanged = true
                                break
                            }
                            val result = when (val outcome = executeToolCallWithIntervention(call.name, call.args, null, tracker, pendingCircuitNudges, turnStopEpoch)) {
                                is ToolOutcome.Ran -> outcome.result
                                ToolOutcome.Aborted -> return
                                is ToolOutcome.Injected -> {
                                    recordDashboardInject(outcome.message)
                                    return
                                }
                            }
                            if (epoch.get() != turnEpoch) {
                                turnHandoff = "reset"
                                break
                            }
                            if (directiveReplaced(directive)) {
                                responseCommands++
                                directiveChanged = true
                                break
                            }
                            agent.history.addToolResult(call.name, result)
                            commandsRun++
                            responseCommands++
                            if (turnHandoff != null) break
                        }
                    }
                } else {
                    response.content?.let(::emitThinkingEvents)
                    plannedCommands = response.toolCalls.size
                    val executedCalls = mutableListOf<Pair<ToolCall, ToolResult>>()
                    var interventionStop: ToolOutcome? = null
                    for (toolCall in response.toolCalls) {
                        if (commandsRun >= budget || responseCommands >= perResponseCap || stopRequested || turnHandoff != null) break
                        if (directiveReplaced(directive)) {
                            directiveChanged = true
                            break
                        }
                        val args = parseToolArgs(toolCall.function.arguments)
                        val result = when (val outcome = executeToolCallWithIntervention(
                            toolCall.function.name, args, toolCall.id, tracker, pendingCircuitNudges, turnStopEpoch
                        )) {
                            is ToolOutcome.Ran -> outcome.result
                            ToolOutcome.Aborted, is ToolOutcome.Injected -> {
                                interventionStop = outcome
                                break
                            }
                        }
                        if (epoch.get() != turnEpoch) {
                            turnHandoff = "reset"
                            break
                        }
                        if (directiveReplaced(directive)) {
                            responseCommands++
                            directiveChanged = true
                            break
                        }
                        executedCalls += toolCall to result
                        commandsRun++
                        responseCommands++
                        if (turnHandoff != null) break
                    }
                    if (epoch.get() == turnEpoch && executedCalls.isNotEmpty() && !directiveChanged) {
                        agent.history.addToolExchange(response.content, executedCalls)
                    }
                    when (val stop = interventionStop) {
                        ToolOutcome.Aborted -> return
                        is ToolOutcome.Injected -> {
                            recordDashboardInject(stop.message)
                            return
                        }
                        else -> {}
                    }
                }

                if (epoch.get() != turnEpoch) {
                    turnHandoff = "reset"
                    break
                }

                if (response.externalToolCalls > 0) {
                    commandsRun += response.externalToolCalls
                    responseCommands += response.externalToolCalls
                    plannedCommands += response.externalToolCalls
                }

                // frame goes in the next state msg, not history
                agent.drainPendingVisionFrame()?.let { frame -> pendingCapturedFrame = frame }

                if (directiveChanged) {
                    noteDirectiveChanged(plannedCommands - responseCommands)
                    if (agent.currentDirective == null) break
                    commandsRun = 0
                    selfContinues = 0
                    pendingCapturedFrame = null
                    tracker.reset()
                    continue
                }

                if (turnHandoff == null) {
                    for (nudge in pendingCircuitNudges) agent.history.addUserMessage("SYSTEM", nudge)
                }

                if (plannedCommands > responseCommands && turnHandoff == null) {
                    agent.history.addUserMessage("SYSTEM", "Only $responseCommands of the $plannedCommands " +
                        "tool calls in your last reply were executed; the rest were not run. " +
                        "Re-issue whatever is still needed.")
                }

                if (responseCommands > 0) selfContinues = 0

                if (turnHandoff != null) break
                if (responseCommands == 0) {
                    val directive = agent.currentDirective
                    if (!sentDirectChat && directive != null && !stopRequested && commandsRun < budget &&
                        selfContinues < agent.behavior.maxSelfContinues) {
                        if (judgePause(directive, response.content, turnStopEpoch)) break
                        selfContinues++
                        agent.history.addUserMessage("SYSTEM",
                            "You stopped without finishing the task. If the objective is complete, call " +
                            "taskDone(summary=...). If you are genuinely stuck on a prerequisite you " +
                            "cannot get, call taskBlocked(reason=...). Otherwise carry out the next " +
                            "concrete step now by calling a tool instead of just describing it.")
                        continue
                    }
                    break
                }
            }

            val goalInProgress = agent.goalManager.getActiveGoal()
            agent.scheduleGoalCheck()
            val inventoryAtEnd = agent.inventoryText()
            val progress = inventoryAtEnd != inventoryAtStart || agent.goalManager.lastProgressAtMs > progressAtStart
            val replacement = agent.currentDirective?.let { it !== turnDirective } == true
            val handoff = turnHandoff
            val end = when {
                handoff == "reset" -> handoff
                replacement || stopRequested || stopEpoch.get() != turnStopEpoch -> "stopped"
                handoff != null -> handoff
                directiveReplaced(turnDirective) -> "stopped"
                commandsRun >= budget -> "budget"
                else -> "pause"
            }
            // An old turn can finish after a replacement has already staged its own recipe.
            if (end == "done" || end == "budget" && progress) onWorkerCheckpoint(turnDirective, end == "budget")
            else onWorkerFailure(turnDirective)
            agent.events.emit("turn_end", mapOf(
                "commands_run" to commandsRun.toString(),
                "budget" to budget.toString(),
                "end_reason" to end,
                "goal_in_progress" to (goalInProgress?.description ?: ""),
                "inventory_gain" to (InventoryDelta.diff(inventoryAtStart, inventoryAtEnd)?.startsWith("+") == true).toString(),
                "progress" to progress.toString()
            ))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onWorkerFailure(turnDirective)
            logger.error("Error handling message", e)
            agent.events.emit("error", mapOf(
                "message" to (e.message ?: "Unknown error"),
                "stacktrace" to e.stackTraceToString().take(500)
            ))
        } finally {
            processing.set(false)
            // Early returns (including an aborted intervention) must hand off a queued replacement too.
            if (synchronized(pendingSystemNotes) { pendingSystemNotes.isNotEmpty() }) {
                agent.scope.launch { run(null, null) }
            }
        }
    }

    private sealed interface RoutineOutcome {
        data object Executed : RoutineOutcome
        data object Finished : RoutineOutcome
        data object Aborted : RoutineOutcome
        data object Reassess : RoutineOutcome
        data class Handoff(val briefing: String) : RoutineOutcome
    }

    private suspend fun runRoutineStep(plan: TaskRoutine, startEpoch: Int): RoutineOutcome {
        fun assigned() = !stopRequested && startEpoch == stopEpoch.get() &&
            routine.get() === plan && agent.currentDirective === plan.directive
        fun current() = assigned() && agent.goalManager.getActiveGoal()?.id == plan.goalId && !agent.llmPaused
        fun completed() = assigned() && agent.goalManager.getGoal(plan.goalId)?.status == GoalStatus.COMPLETED
        fun superseded(): RoutineOutcome {
            val verified = completed()
            retireRoutine(plan)
            if (verified && plan.verify == null) agent.signalTaskComplete("Verified goal in the live world.")
            else if (verified) agent.signalTaskBlocked("Goal changed before the recipe could be verified.")
            return RoutineOutcome.Finished
        }
        if (!current()) return superseded()
        val step = plan.next()
        if (!current()) return superseded()
        if (step !is RoutineStep.Call) {
            retireRoutine(plan)
            when (step) {
                is RoutineStep.ContinueWithWorker -> {
                    // Same assignment, grants and budget. Re-enter the loop for pending stops or corrections.
                    if (agent.goalManager.getActiveGoal()?.id != plan.goalId) return RoutineOutcome.Finished
                    if (agent.currentDirective !== plan.directive) return RoutineOutcome.Finished
                    return RoutineOutcome.Handoff(plan.withAdvice(step.briefing))
                }
                is RoutineStep.Done -> agent.signalTaskComplete(plan.withAdvice(step.summary))
                is RoutineStep.Blocked -> agent.signalTaskBlocked(plan.withAdvice(step.reason))
            }
            return RoutineOutcome.Finished
        }

        // The dashboard, grants, action manager and inventory delta checks are shared with model calls.
        val id = "routine_" + java.util.UUID.randomUUID().toString()
        val outcome = executeToolCallWithIntervention(
            step.name, step.args, id, startEpoch = startEpoch, stillCurrent = ::current,
            dispatch = plan.dispatch, recheck = { plan.recheck(step.name) }
        )
        if (outcome == ToolOutcome.Aborted) {
            if (completed()) return superseded()
            retireRoutine(plan)
            return RoutineOutcome.Aborted
        }
        // The game tick may have already verified the pickup while this tool was finishing.
        val verified = outcome is ToolOutcome.Ran && completed()
        if (!verified && !current()) return superseded()
        if (outcome is ToolOutcome.Injected) {
            retireRoutine(plan)
            recordDashboardInject(outcome.message)
            return RoutineOutcome.Reassess
        }
        val result = (outcome as ToolOutcome.Ran).result
        val call = ToolCall(id, function = FunctionCall(step.name, argsToJson(outcome.actualArgs ?: step.args)))
        agent.history.addToolExchange(null, listOf(call to result))
        if (plan.verify != null) {
            // Possession can complete the goal on the game tick. It cannot prove the recipe ran.
            val receipt = if (result.status == ToolStatus.OK) plan.verify.invoke() else null
            if (!current() && !completed()) return superseded()
            val goalCompleted = completed()
            retireRoutine(plan)
            if (result.status != ToolStatus.OK) agent.signalTaskBlocked("${step.name}: ${result.blocker ?: result.text.take(320)}")
            else if (receipt == null) agent.signalTaskBlocked("Could not verify the materials and output for ${step.name}.")
            else agent.signalTaskComplete(if (goalCompleted) null else receipt)
            return RoutineOutcome.Executed
        }
        if (verified) {
            retireRoutine(plan)
            agent.signalTaskComplete("Verified goal in the live world.")
        } else if (result.status != ToolStatus.OK && !plan.canContinue(result)) {
            retireRoutine(plan)
            agent.signalTaskBlocked(plan.withAdvice("${step.name}: ${result.blocker ?: result.text.take(320)}"))
        }
        return RoutineOutcome.Executed
    }

    private fun directiveReplaced(directive: TaskDirective?) =
        turnHandoff == null && agent.currentDirective !== directive

    private fun noteDirectiveChanged(dropped: Int) {
        agent.history.addUserMessage("SYSTEM", "The directive changed; " +
            (if (dropped > 0) "the $dropped remaining tool call(s) of your last reply were not run. " else "your last reply was not used. ") +
            "Work on the current directive.")
        agent.events.emit("tool_calls_dropped", mapOf("count" to dropped.toString(), "reason" to "directive_changed"))
    }

    private fun drainSystemNotes(turnStopEpoch: Int, preserveReplacement: Boolean = false): Boolean {
        var any = false
        while (true) {
            // A replacement may already have cleared stopRequested and queued its first note.
            // Check the turn's generation atomically with removing each note.
            val (noteSender, noteContent, continuation) = synchronized(pendingSystemNotes) {
                if (stopEpoch.get() != turnStopEpoch) return any
                // A new directive can arrive without stop(). Its startup must survive a spent turn.
                if (preserveReplacement && agent.currentDirective !== turnDirective) return any
                pendingSystemNotes.removeFirstOrNull()
            } ?: break
            if (!continuation) routine.get()?.let(::retireRoutine)
            agent.history.addUserMessage(noteSender, noteContent)
            agent.events.emit("message_received", mapOf("sender" to noteSender, "content" to noteContent))
            any = true
        }
        return any
    }

    private fun commandBudget(): Int {
        val active = agent.goalManager.getActiveGoal() ?: return agent.behavior.maxCommandsPerTurn
        val raw = agent.behavior.maxCommandsPerGoal * (1 + active.subGoals.size)
        return raw.coerceAtMost(agent.behavior.maxCommandsHardCap).coerceAtLeast(1)
    }

    private fun emitThinkingEvents(text: String) {
        val thinkMatches = thinkTagRegex.findAll(text).toList()
        if (thinkMatches.isNotEmpty()) {
            for (match in thinkMatches) {
                val content = match.groupValues[1].trim()
                if (content.isNotBlank()) {
                    agent.events.emit("thinking", mapOf(
                        "content" to content,
                        "is_parsed_think" to "true"
                    ))
                }
            }
            val responseText = thinkTagRegex.replace(text, "").trim()
            if (responseText.isNotBlank()) {
                agent.events.emit("response_text", mapOf("content" to responseText))
            }
        } else if (text.isNotBlank()) {
            agent.events.emit("thinking", mapOf(
                "content" to text,
                "is_parsed_think" to "false"
            ))
        }
    }

    private fun argsToJson(args: Map<String, Any?>): String = buildJsonObject {
        for ((k, v) in args.entries.sortedBy { it.key }) {
            when (v) {
                is String -> put(k, v)
                is Int -> put(k, v)
                is Long -> put(k, v)
                is Double -> put(k, v)
                is Float -> put(k, v.toDouble())
                is Boolean -> put(k, v)
                null -> put(k, JsonNull)
                else -> put(k, v.toString())
            }
        }
    }.toString()

    private data class FailureKey(val tool: String, val args: String, val code: String)

    private class TurnTracker {
        val failureRepeats = HashMap<FailureKey, Int>()
        var consecutiveFailedActions = 0
        var heldTarget: Pair<String, String>? = null
        var heldCount = 0
        val seenActions = HashSet<Pair<String, String>>()

        fun reset() {
            failureRepeats.clear()
            consecutiveFailedActions = 0
            seenActions.clear()
            heldTarget = null
            heldCount = 0
        }
    }

    private fun isActionCall(name: String, args: Map<String, Any?>, tool: T): Boolean {
        if (tool.isAction) return true
        if (name != TaskToolContracts.USE_TOOL.name) return false
        val target = args.stringArg("name")?.let(ToolGrants::normalizeToolName)?.takeIf { it.isNotBlank() } ?: return false
        return agent.findTool(target)?.isAction == true
    }

    private fun effectiveCall(name: String, args: Map<String, Any?>): Pair<String, String> {
        if (name == TaskToolContracts.USE_TOOL.name) {
            val target = args.stringArg("name")?.let(ToolGrants::normalizeToolName)?.takeIf { it.isNotBlank() }
            if (target != null) {
                val rawInner = args.stringArg("args")?.trim().orEmpty()
                if (rawInner.isEmpty()) return target to "{}"
                val parsed = parseToolArgs(rawInner)
                return if (parsed.isEmpty() && rawInner.replace(Regex("\\s+"), "") != "{}") target to rawInner
                else target to argsToJson(parsed)
            }
        }
        return name to argsToJson(args)
    }

    private sealed interface ToolOutcome {
        data class Ran(val result: ToolResult, val actualArgs: Map<String, Any?>? = null) : ToolOutcome
        data object Aborted : ToolOutcome
        data class Injected(val message: String) : ToolOutcome
    }

    private fun recordDashboardInject(msg: String) {
        agent.history.addUserMessage("dashboard", msg)
        agent.events.emit("message_received", mapOf("sender" to "dashboard", "content" to msg))
    }

    // tool calls coming from an acp agent over mcp
    suspend fun runExternalToolCall(name: String, args: Map<String, Any?>): String {
        val result = when (val outcome = executeToolCallWithIntervention(name, args)) {
            is ToolOutcome.Ran -> outcome.result
            ToolOutcome.Aborted -> return "Tool call aborted by dashboard intervention."
            is ToolOutcome.Injected -> {
                recordDashboardInject(outcome.message)
                return "Tool call aborted by dashboard intervention."
            }
        }
        agent.history.addToolResult(name, result)
        return result.text
    }

    private suspend fun executeToolCallWithIntervention(
        name: String,
        args: Map<String, Any?>,
        toolCallId: String? = null,
        tracker: TurnTracker? = null,
        pendingNudges: MutableList<String>? = null,
        startEpoch: Int = stopEpoch.get(),
        stillCurrent: () -> Boolean = { true },
        dispatch: RoutineDispatch? = null,
        recheck: suspend () -> String? = { null }
    ): ToolOutcome {
        fun stopped() = stopRequested || stopEpoch.get() != startEpoch || !stillCurrent()
        if (stopped()) return ToolOutcome.Aborted
        var actualArgs = args

        if (agent.events.isPaused.get()) {
            val argsJson = argsToJson(args)
            val intervention = agent.events.awaitIntervention(name, argsJson, ::stopped)

            when (intervention.action) {
                InterventionAction.ABORT -> {
                    agent.events.emit("turn_end", mapOf(
                        "commands_run" to "aborted", "end_reason" to if (stopped()) "stopped" else "aborted"
                    ))
                    return ToolOutcome.Aborted
                }
                InterventionAction.SKIP -> {
                    val skipped = ToolResult.cancelled("Skipped by user", ToolCodes.SKIPPED)
                    emitToolResult(name, skipped, toolCallId)
                    return ToolOutcome.Ran(skipped)
                }
                InterventionAction.INJECT -> {
                    val msg = intervention.injectedMessage ?: return ToolOutcome.Aborted
                    return ToolOutcome.Injected(msg)
                }
                InterventionAction.EXECUTE -> intervention.modifiedArgs?.let { actualArgs = it }
                InterventionAction.RESUME -> {}
            }
            recheck()?.let { reason ->
                val blocked = ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
                emitToolResult(name, blocked, toolCallId)
                return ToolOutcome.Ran(blocked, actualArgs)
            }
        }

        // A correction may have arrived while awaiting approval. The queued note
        // starts a replacement worker turn in finally, without running the stale action.
        if (stopped()) return ToolOutcome.Aborted
        if (routine.get()?.directive === turnDirective && turnDirective != null &&
            synchronized(pendingSystemNotes) { pendingSystemNotes.any { !it.continuation } }) return ToolOutcome.Aborted
        agent.events.emit("tool_call", mapOf(
            "tool_name" to name,
            "arguments" to argsToJson(actualArgs),
            "tool_call_id" to (toolCallId ?: "")
        ))

        val resolvedTool = agent.findTool(name)
        val isAction = resolvedTool != null && isActionCall(name, actualArgs, resolvedTool)
        val invBefore = if (isAction) agent.inventoryText() else null
        val directiveBefore = turnDirective

        if (stopped()) return ToolOutcome.Aborted
        val exec = executeToolCall(name, actualArgs, resolvedTool, isAction, startEpoch, dispatch)
        val rawResult = exec.result
        val explicitGoalProgressed = exec.explicitGoalProgressed
        val (effectiveName, canonicalArgs) = effectiveCall(name, actualArgs)
        val invDelta = if (invBefore != null) InventoryDelta.diff(invBefore, agent.inventoryText()) else null
        val invChanged = invDelta != null
        val isRepeatedAction = isAction && tracker != null && !tracker.seenActions.add(effectiveName to canonicalArgs)

        val annotatedResult = when {
            invDelta != null -> rawResult.mapText { "$it\n[Δ inv: $invDelta]" }
            isAction && (!rawResult.succeeded || isRepeatedAction) -> rawResult.mapText { "$it\n[Δ inv: no change]" }
            else -> rawResult
        }

        emitToolResult(name, annotatedResult, toolCallId)

        if (tracker != null && turnHandoff == null && !directiveReplaced(directiveBefore)) {
            updateCircuitBreaker(
                tracker, directiveBefore, effectiveName, canonicalArgs, isAction, isRepeatedAction,
                rawResult, invChanged, explicitGoalProgressed, pendingNudges
            )
        }

        return ToolOutcome.Ran(annotatedResult, actualArgs)
    }

    private fun updateCircuitBreaker(
        tracker: TurnTracker,
        directive: TaskDirective?,
        effectiveName: String,
        canonicalArgs: String,
        isAction: Boolean,
        isRepeatedAction: Boolean,
        result: ToolResult,
        invChanged: Boolean,
        explicitGoalProgressed: Boolean,
        pendingNudges: MutableList<String>?
    ) {
        // A satisfied inventory target is a valid success. Repeating it cannot collect more.
        if (isAction) {
            val held = directive != null && result.alreadyHeld(effectiveName) && !invChanged && !explicitGoalProgressed
            val target = if (held) canonicalArgs to result.firstLine() else null
            tracker.heldCount = when {
                target == null -> 0
                tracker.heldTarget == target -> tracker.heldCount + 1
                else -> 1
            }
            tracker.heldTarget = target
            val limit = agent.behavior.maxRepeatedToolFailures
            if (held && limit > 0 && tracker.heldCount >= 2) {
                val reason = "Do not repeat this obtain call. ${result.firstLine()} Use the total required or move to the next step."
                if (tracker.heldCount >= limit) {
                    agent.events.emit("task_circuit_breaker", mapOf(
                        "trigger" to "already_held", "tool_name" to effectiveName, "code" to ToolCodes.NO_PROGRESS,
                        "repeat_count" to tracker.heldCount.toString(), "reason" to reason
                    ))
                    agent.signalTaskBlocked(reason)
                    return
                }
                if (tracker.heldCount == 2) pendingNudges?.add(reason)
            }
        }
        if (isAction && result.succeeded) {
            if (invChanged || explicitGoalProgressed) {
                tracker.failureRepeats.clear()
                tracker.consecutiveFailedActions = 0
                pendingNudges?.clear()
                if (invChanged) tracker.seenActions.remove(effectiveName to canonicalArgs)
            } else if (!isRepeatedAction) {
                tracker.consecutiveFailedActions = 0
            }
            return
        }
        val failed = result.status == ToolStatus.FAILED || result.status == ToolStatus.BLOCKED
        if (!failed) return

        val code = result.code ?: result.status.wire
        val key = FailureKey(effectiveName, canonicalArgs, code)
        val repeatCount = (tracker.failureRepeats[key] ?: 0) + 1
        tracker.failureRepeats[key] = repeatCount

        if (isAction) {
            if (invChanged || explicitGoalProgressed) tracker.consecutiveFailedActions = 0
            else tracker.consecutiveFailedActions++
        }

        val repeatLimit = agent.behavior.maxRepeatedToolFailures
        val consecutiveLimit = agent.behavior.maxConsecutiveFailedActions
        val tripRepeat = repeatLimit > 0 && repeatCount >= repeatLimit
        val tripConsecutive = repeatLimit > 0 && consecutiveLimit > 0 && tracker.consecutiveFailedActions >= consecutiveLimit

        if (directive != null && (tripRepeat || tripConsecutive)) {
            val detail = result.blocker ?: result.firstLine().take(200)
            val trigger = if (tripRepeat) "repeat_failure" else "consecutive_failed_actions"
            val reason = if (tripRepeat) {
                "Circuit breaker: '$effectiveName' failed ${repeatCount}x with identical arguments ($code): $detail"
            } else {
                "Circuit breaker: ${tracker.consecutiveFailedActions} consecutive failed actions without progress (last: '$effectiveName' $code): $detail"
            }
            agent.events.emit("task_circuit_breaker", mapOf(
                "trigger" to trigger,
                "tool_name" to effectiveName,
                "code" to code,
                "repeat_count" to repeatCount.toString(),
                "consecutive_failed_actions" to tracker.consecutiveFailedActions.toString(),
                "reason" to reason
            ))
            agent.signalTaskBlocked(reason)
            return
        }

        if (directive != null && repeatLimit > 0 && repeatCount == 2 && repeatCount < repeatLimit) {
            pendingNudges?.add(
                "Repeat failure (2x) on $effectiveName with identical arguments. " +
                    "Do not repeat the same call; change approach, position, or tool, or call taskBlocked(reason=...)."
            )
        }
    }

    private fun ToolResult.alreadyHeld(name: String) =
        name == "obtain" && status == ToolStatus.OK && code == ToolCodes.NO_PROGRESS

    private data class ExecutionResult(val result: ToolResult, val explicitGoalProgressed: Boolean = false)

    private fun emitToolResult(name: String, result: ToolResult, toolCallId: String?) {
        if (result.status != ToolStatus.OK) onWorkerFailure(turnDirective)
        agent.events.emit("tool_result", mapOf(
            "tool_name" to name,
            "result" to result.text,
            "status" to result.status.wire,
            "code" to (result.code ?: ""),
            "tool_call_id" to (toolCallId ?: "")
        ))
    }

    private suspend fun executeToolCall(
        name: String,
        args: Map<String, Any?>,
        resolvedTool: T?,
        isAction: Boolean,
        startEpoch: Int,
        dispatch: RoutineDispatch?
    ): ExecutionResult {
        val tool = resolvedTool
            ?: return ExecutionResult(ToolResult.failed(
                "Unknown tool: $name. Call findTools(query=...) to discover specialist, mod, or skill tools, then call useTool(name=..., args=...).",
                ToolCodes.UNKNOWN_TOOL
            ))
        val directive = turnDirective
        if (directive != null && agent.behavior.brainEnabled) {
            val brainGranted = directive.allowedTools.orEmpty()
            if (name in ToolGrants.BRAIN_ONLY && name !in brainGranted) {
                return ExecutionResult(ToolResult.failed(
                    "'$name' is not granted for this task and only the Brain grants it; if the objective needs it, call taskBlocked(reason=\"need $name: ...\").",
                    ToolCodes.NOT_GRANTED
                ))
            }
            if (name in ToolGrants.BRAIN_OWNED && name !in brainGranted) {
                return ExecutionResult(ToolResult.failed(
                    "The Brain owns chat and goals; call taskDone or taskBlocked instead.",
                    ToolCodes.NOT_GRANTED
                ))
            }
        }
        agent.availableTools(directive)?.let { available ->
            if (name !in available) return ExecutionResult(ToolResult.failed(if (name in ToolGrants.BRAIN_ONLY)
                "'$name' is not granted for this task and only the Brain grants it; if the objective needs it, call taskBlocked(reason=\"need $name: ...\")."
            else "'$name' is not granted for this task. Call findTools/useTool or requestTools(names=\"$name\", reason=...).", ToolCodes.NOT_GRANTED))
        }
        val label = if (name == TaskToolContracts.USE_TOOL.name) {
            args.stringArg("name")?.let(ToolGrants::normalizeToolName)?.takeIf { it.isNotBlank() } ?: name
        } else name
        val goalId = agent.goalManager.getActiveGoal()?.id
        val goalProgressBefore = agent.goalManager.lastProgressAtMs
        return try {
            val result = dispatch?.invoke(tool, args) ?: agent.runTaskTool(tool, args)
            val explicitGoalProgressed = agent.goalManager.lastProgressAtMs > goalProgressBefore
            if (isAction && stopEpoch.get() == startEpoch && !stopRequested &&
                goalId == agent.goalManager.getActiveGoal()?.id && directive === agent.currentDirective) {
                if (result.succeeded && !result.alreadyHeld(label) && goalId != null) {
                    agent.goalManager.updateProgress(goalId, "$label: ${result.text.lineSequence().first().take(160)}")
                }
                result.blocker?.let { agent.noteBlocker("$label: $it") }
            }
            ExecutionResult(result, explicitGoalProgressed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Tool '$name' failed", e)
            val chain = generateSequence<Throwable>(e) { it.cause }.take(12).toList()
            val root = chain.last()
            ExecutionResult(ToolResult.failed(when {
                chain.any { it is ZipException } ->
                    "Error executing '$name': the mod jar changed on disk while the game was " +
                        "running (${root::class.simpleName}: ${root.message}). Fully quit Minecraft " +
                        "and relaunch after rebuilding; Fabric cannot hot-reload a swapped jar."
                root !== e ->
                    "Error executing '$name': ${e.message} (caused by ${root::class.simpleName}: ${root.message})"
                else ->
                    "Error executing '$name': ${e.message}"
            }, ToolCodes.ERROR))
        }
    }

    private suspend fun judgePause(directive: TaskDirective, lastReply: String?, startEpoch: Int): Boolean {
        val decisions = agent.decisions
        if (!decisions.enabled) return false
        val recent = agent.history.recentOutcomes(6).map { it.describe() }
        val status = decisions.taskStatus(
            directive.objective,
            thinkTagRegex.replace(lastReply.orEmpty(), "").trim().take(400),
            recent,
            agent.inventoryText(),
            agent.decisionFrame()
        )
        if (stopRequested || stopEpoch.get() != startEpoch || directive !== agent.currentDirective) return true
        if (status == null || !decisions.isConfident(status)) return false
        val evidence = recent.lastOrNull() ?: lastReply?.lineSequence()?.firstOrNull()?.take(200) ?: "no actions"
        when (status.choice) {
            DecisionService.STATUS_DONE -> agent.signalTaskComplete("judged complete by the decision model (last: $evidence)")
            DecisionService.STATUS_BLOCKED -> agent.signalTaskBlocked("judged blocked by the decision model (last: $evidence)")
            else -> return false
        }
        agent.history.addUserMessage("SYSTEM", "The decision model judged the objective ${status.choice}; control returned to the Brain.")
        return true
    }
}
