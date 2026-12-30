package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.*
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParser
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private val brainThinkRegex = Regex("<think>(.*?)</think>", RegexOption.DOT_MATCHES_ALL)

// wakes on player messages, events, task turns and check-ins, steers the task through BrainHost
class Brain<T : ToolSpec>(
    private val agent: BrainHost<T>,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val doneCoalesceMs: Long = DONE_COALESCE_MS,
    private val eventDebounceMs: Long = EVENT_DEBOUNCE_MS
) {
    private val logger = LoggerFactory.getLogger("MindcraftBrain")
    private val llm get() = agent.brainLlm

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val started = AtomicBoolean(false)
    private val wakeQueue = WakeQueue()

    // One conditional continuation, installed with the assignment. Claim on the game
    // thread only after checking live state. Any newer instruction can revoke it.
    private class Prepared(val owner: TaskDirective, val budget: Boolean, val start: suspend (() -> Boolean) -> Boolean) {
        @Volatile var ready = false
    }
    private val prepared = AtomicReference<Prepared?>()

    internal fun prepareStep(owner: TaskDirective, budget: Boolean = false, start: suspend (() -> Boolean) -> Boolean) {
        prepared.set(Prepared(owner, budget, start))
    }

    internal fun discardStep() { prepared.set(null) }

    // Only the owning turn can make its preparation eligible. A delayed wake is just
    // a notification and must never consume the next assignment's work.
    internal fun readyStepFor(owner: TaskDirective?, budget: Boolean) {
        val step = prepared.get() ?: return
        if (step.owner === owner && step.budget == budget) step.ready = true
    }

    internal fun discardStepFor(owner: TaskDirective?) {
        val step = prepared.get() ?: return
        if (step.owner === owner) prepared.compareAndSet(step, null)
    }

    private suspend fun tryPrepared(budget: Boolean, wakeGen: Int): Boolean {
        val step = prepared.get() ?: return false
        if (!step.ready || step.budget != budget) return false
        try {
            return step.start {
                generation.get() == wakeGen && !agent.llmPaused && !agent.recoveryInFlight &&
                    prepared.compareAndSet(step, null)
            }
        } finally {
            prepared.compareAndSet(step, null)
        }
    }

    private val history = mutableListOf<ChatMessage>()
    private val historyCharBudget = 16_000 // ~4k tokens
    private val historyMinMessages = 6
    private var summary: String? = null
    private var historyTrimCount = 0
    private val summarizing = AtomicBoolean(false)

    @Volatile private var lastPlayerMessage: String? = null
    @Volatile private var lastEventAt = 0L
    @Volatile private var previousEventAt = 0L
    @Volatile private var lastPlayerAt = 0L
    @Volatile private var playerHint: String? = null
    @Volatile private var lastRunAt = 0L
    @Volatile var lastDecidedAt = 0L
        private set
    private var checkInTicks = 0
    private var idleCheckIns = 0
    @Volatile private var checkInMultiplier = 1
    private var checkInFingerprint: String? = null

    private var consecutiveRetasks = 0
    private var lastProgressFingerprint: String? = null
    // Once the 20-entry goal journal rolls over its size no longer proves progress.
    private val productiveTurns = AtomicInteger()
    @Volatile private var cooldownUntil = 0L

    @Volatile private var pendingDoneAt = 0L
    @Volatile private var doneReviewedAt = 0L

    private var gatedInARow = 0
    @Volatile private var gateHint: String? = null

    private val generation = AtomicInteger()
    @Volatile private var automaticDecisionToken = Any()
    @Volatile private var resetAt = 0L
    @Volatile var isThinking = false
        private set
    private val pendingDriveThought = AtomicReference<String?>(null)
    private val recentSocialLog = ArrayDeque<String>()

    fun currentGeneration(): Int = generation.get()

    companion object {
        private const val MIN_INTERVAL_MS = 2_000L
        private const val CHECKIN_SKIP_WINDOW_MS = 15_000L
        private const val MAX_ITERS = 6
        private const val RETASK_LIMIT = 8
        private const val COOLDOWN_MS = 120_000L
        private const val DONE_COALESCE_MS = 10_000L
        private const val EVENT_DEBOUNCE_MS = 5_000L
        private const val EVENT_DEBOUNCE_MAX_MS = 15_000L
        private const val IDLE_CHECKINS_PER_BACKOFF = 3
        private const val MAX_CHECKIN_INTERVAL_S = 900
        private const val HISTORY_TRIM_TO = 0.6
        private const val FULL_TOOL_RESULTS = 4
        private const val TRIMMED_TOOL_LINES = 2
        private const val TRIMMED_TOOL_CHARS = 240
        private const val TRIMMED_TOOL_SUFFIX = " ...(older result, trimmed)"
        internal const val TURN_BUDGET = "turn_budget"
        private const val MAX_GATED_IN_A_ROW = 3
        private val TERMINAL_TOOLS = setOf("wait", "directTask", "stopTask")
        private val HANDLED_PLAYER_TOOLS = setOf("say", "directTask", "quickAction", "wait", "stopTask")
        private val HANDOFFS = setOf("done", "blocked")
        private const val PLAN_STEP = "planStep"
        private val LOOKUPS = setOf("planObtain", PLAN_STEP, "recipe", "knowledge", "recall", "scanArea", "environment")
        private const val DIRECT_TASK = "directTask"
        private const val INJECT_NOTE = "injectNote"
        private const val QUICK_ACTION = "quickAction"
        private const val MAX_PENDING_SOCIAL_NOTES = 8
        private const val COMPLEX_PLAYER_MSG_LEN = 100
        private val COMPLEX_PLAYER_REGEX = Regex(
            """\b(build|construct|house|base|farm|automate|automation|redstone|script|code|mod|modded|nether|end|dragon|wither|raid|enchant|brew|villager|trading|plan|strategy|debug|fix|stuck|blocked|why|explain|organize|sort|complex|multi)\b""",
            RegexOption.IGNORE_CASE
        )

        internal fun classifyDemand(
            reason: String,
            iteration: Int,
            closing: Boolean,
            hasBlocker: Boolean,
            recoveryInFlight: Boolean,
            taskBusy: Boolean,
            hasVisionFrame: Boolean,
            consecutiveRetasks: Int,
            lastPlayerMessage: String?
        ): ModelDemand {
            val msg = lastPlayerMessage?.trim().orEmpty()
            return when {
                reason == "task_error" || reason == "event" || hasBlocker || recoveryInFlight ||
                    consecutiveRetasks >= 1 || iteration >= 2 || closing || hasVisionFrame -> ModelDemand.FULL
                reason == "checkin" || reason == "idle" || reason == "drive" -> ModelDemand.LIGHT
                reason == "task_turn_end" && taskBusy -> ModelDemand.LIGHT
                reason == "player" && (msg.length >= COMPLEX_PLAYER_MSG_LEN || COMPLEX_PLAYER_REGEX.containsMatchIn(msg)) -> ModelDemand.FULL
                else -> ModelDemand.BALANCED
            }
        }
    }

    private val onEvent: (BrainEvent) -> Unit = { event ->
        when (event.type) {
            "turn_end" -> onTaskTurnEnd(event.data["end_reason"], event.data["commands_run"], event.data["progress"] == "true",
                event.data["inventory_gain"] == "true")
            "error" -> wake("task_error")
            "message_received" -> if (event.data["sender"] != "BRAIN") discardStep()
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        agent.events.subscribe(onEvent)
        scope.launch { loop() }
        logger.info("Brain started (model: ${llm.providerName})")
    }

    fun shutdown() {
        agent.events.unsubscribe(onEvent)
        scope.cancel()
    }

    internal fun onTaskTurnEnd(endReason: String?, commandsRun: String?, progress: Boolean = false, gained: Boolean = false) {
        if (endReason == "reset" || endReason == "stopped" || (commandsRun == "0" && endReason !in HANDOFFS)) return
        if (gained && endReason in setOf("done", "budget")) productiveTurns.incrementAndGet()
        if (endReason == "done") pendingDoneAt = clock()
        wake(if (endReason == "budget" && progress) TURN_BUDGET else "task_turn_end")
    }

    fun getSummary(): String? = synchronized(history) { summary }

    fun restoreSummary(s: String) {
        synchronized(history) { summary = s.trim().takeIf { it.isNotEmpty() } }
    }

    fun reset() = clearDecisionState(keepSummary = false)

    internal fun preempt() = clearDecisionState(keepSummary = true)

    // Death and the night fallback can supersede an automatic turn during inference.
    // Keep player requests, queued wakes, memory and the current safety action intact.
    internal fun invalidateAutomaticDecision() {
        discardStep()
        automaticDecisionToken = Any()
    }

    private fun clearDecisionState(keepSummary: Boolean) {
        discardStep()
        generation.incrementAndGet()
        resetAt = clock()
        wakeQueue.clear()
        pendingDriveThought.set(null)
        synchronized(history) {
            history.clear()
            recentSocialLog.clear()
            if (!keepSummary) summary = null
            historyTrimCount++
        }
        lastPlayerMessage = null
        playerHint = null
        lastEventAt = 0L
        previousEventAt = 0L
        lastPlayerAt = 0L
        checkInTicks = 0
        idleCheckIns = 0
        checkInMultiplier = 1
        checkInFingerprint = null
        consecutiveRetasks = 0
        lastProgressFingerprint = null
        cooldownUntil = 0L
        pendingDoneAt = 0L
        doneReviewedAt = 0L
        gatedInARow = 0
        gateHint = null
    }

    fun onPlayerMessage(sender: String, message: String, hint: String? = null) {
        discardStep()
        lastPlayerMessage = message
        playerHint = hint
        lastPlayerAt = clock()
        addUser("$sender: $message")
        wake("player")
    }

    // social reply already sent, shown in later wake notes instead of history
    fun noteSocialExchange(sender: String, message: String, reply: String, expectedGeneration: Int? = null) {
        val msg = message.trim()
        val ans = reply.trim()
        if (msg.isEmpty() || ans.isEmpty()) return
        val line = "$sender: \"$msg\" -> you replied: \"$ans\""
        synchronized(history) {
            if (expectedGeneration != null && generation.get() != expectedGeneration) return
            recentSocialLog.addLast(line)
            while (recentSocialLog.size > MAX_PENDING_SOCIAL_NOTES) recentSocialLog.removeFirst()
        }
    }

    fun onDrive(thought: String) {
        val trimmed = thought.trim()
        if (trimmed.isEmpty()) return
        pendingDriveThought.set(trimmed)
        wake("drive")
    }

    // Record context for the next decision without waking the Brain or extending event debounce.
    fun noteEvent(sender: String, content: String) {
        addUser("[$sender]: $content")
    }

    fun onEvent(sender: String, content: String) {
        discardStep()
        noteEvent(sender, content)
        previousEventAt = lastEventAt
        lastEventAt = clock()
        wake("event")
    }

    fun onIdle() = wake("idle")

    fun ranWithinMs(ms: Long): Boolean = clock() - lastRunAt < ms

    fun onGoalRequest(goal: String) {
        discardStep()
        addUser("[SYSTEM]: The operator already set this active goal: \"$goal\". Skip setGoal. Assign one achievable milestone with directTask.")
        wake("event")
    }

    fun tick() {
        val interval = agent.behavior.brainCheckInSeconds
        if (interval <= 0) return
        val liveWork = agent.isProcessing || agent.actionBusy ||
            (agent.goalManager.getActiveGoal() != null && !agent.selfPrompterDormant)
        if (!liveWork) {
            checkInTicks = 0
            return
        }
        checkInTicks++
        if (checkInTicks >= checkInIntervalSeconds(interval) * 20) {
            checkInTicks = 0
            if (clock() - lastRunAt >= CHECKIN_SKIP_WINDOW_MS) wake("checkin")
        }
    }

    private fun checkInIntervalSeconds(base: Int): Int =
        (base * checkInMultiplier).coerceAtMost(maxOf(base, MAX_CHECKIN_INTERVAL_S))

    private fun wake(reason: String) {
        wakeQueue.offer(reason, clock())
    }

    internal fun takePendingWake(): String? = wakeQueue.poll()

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            handleWake(wakeQueue.receive())
        }
    }

    internal suspend fun handleWake(raw: String) {
        val reason = raw.substringBefore('@')
        val wakeGen = generation.get()
        try {
            val enqueuedAt = raw.substringAfter('@', "").toLongOrNull() ?: Long.MAX_VALUE
            if (enqueuedAt < resetAt) return
            if (agent.llmPaused) {
                logger.debug("LLM budget used up; dropping wake (reason=$reason)")
                return
            }
            val urgent = reason == "player" || reason == "event"
            val droppable = reason == "idle" || reason == "checkin" || reason == "task_turn_end" || reason == TURN_BUDGET || reason == "drive"
            if (droppable && enqueuedAt < maxOf(lastRunAt, agent.lastDirectiveAt)) {
                logger.debug("Dropping stale wake (reason=$reason)")
                return
            }
            if (reason == "drive" && driveBlocked()) {
                logger.debug("Dropping drive wake: drives off, busy, goal or directive active, or recovering")
                return
            }
            if (reason == "task_error" && enqueuedAt < maxOf(lastDecidedAt, agent.lastDirectiveAt)) {
                logger.debug("Dropping stale task_error wake")
                return
            }
            if (!urgent && clock() < cooldownUntil) {
                logger.debug("Brain cooling down after re-task loop; dropping wake (reason=$reason)")
                return
            }
            if (reason == "event" && enqueuedAt < lastDecidedAt) return
            if (reason == "event") {
                awaitEventsQuiet()
                if (generation.get() != wakeGen || enqueuedAt < resetAt) return
            }
            if (reason != "player" && reason != "task_error") {
                val held = doneCoalesceLeftMs(reason, enqueuedAt)
                if (held > 0) {
                    if (reason != "event") {
                        logger.debug("Coalescing wake after a reviewed taskDone (reason=$reason)")
                        return
                    }
                    val start = clock()
                    val deadline = start + held
                    while (clock() < deadline) {
                        if (generation.get() != wakeGen || enqueuedAt < resetAt) return
                        if (lastPlayerAt > start) break
                        delay(minOf(deadline - clock(), 200L))
                    }
                    if (generation.get() != wakeGen || enqueuedAt < resetAt) return
                }
            }
            val done = reason == "task_turn_end" && pendingDoneAt > 0
            // A new task may finish before the client-thread dispatch returns. Coalesce
            // only the previous decision and keep even a same-tick failure wake.
            val startedAt = clock()
            if (done) pendingDoneAt = 0L
            if ((done || reason == TURN_BUDGET) && tryPrepared(reason == TURN_BUDGET, wakeGen)) {
                lastRunAt = startedAt
                doneReviewedAt = 0L
                agent.events.emit("brain_gated", mapOf("reason" to reason, "status" to "prepared", "brain_call" to "false"))
                return
            }
            if (generation.get() != wakeGen || enqueuedAt < resetAt) return
            if ((reason == "checkin" || reason == TURN_BUDGET) && passesGate(reason, wakeGen)) return
            if (generation.get() != wakeGen || enqueuedAt < resetAt) return
            val turnReason = if (reason == TURN_BUDGET) "task_turn_end" else reason
            val since = clock() - lastRunAt
            if (!urgent && since < minIntervalMs) delay(minIntervalMs - since)
            if (generation.get() != wakeGen || enqueuedAt < resetAt) return
            if (reason == "drive") {
                if (driveBlocked()) return
                val thought = pendingDriveThought.getAndSet(null) ?: return
                addUser("[INNER THOUGHT]: $thought")
            }
            lastRunAt = clock()
            if (done) doneReviewedAt = lastRunAt
            runDecisionTurn(turnReason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Brain decision turn failed (reason=$reason)", e)
            agent.events.emit("brain_error", mapOf("message" to (e.message ?: "unknown")))
            if (generation.get() == wakeGen) fallback(reason)
        }
    }

    private fun driveBlocked(): Boolean {
        val activeGoal = agent.goalManager.getActiveGoal() != null && !agent.selfPrompterDormant
        val blocked = !agent.behavior.effectiveAutonomousDrives || agent.recoveryInFlight ||
            agent.isProcessing || agent.actionBusy || agent.currentObjective != null || activeGoal
        if (blocked) pendingDriveThought.set(null)
        return blocked
    }

    private suspend fun passesGate(reason: String, wakeGen: Int): Boolean {
        if (gatedInARow >= MAX_GATED_IN_A_ROW) return false
        val status = agent.routineTaskStatus() ?: return false
        if (generation.get() != wakeGen) return true
        val pass = status == DecisionService.STATUS_CONTINUE
        agent.events.emit("brain_gated", mapOf("reason" to reason, "status" to status, "brain_call" to (!pass).toString()))
        if (!pass) {
            gateHint = "[SYSTEM]: The decision model reads the Task's objective as $status."
            return false
        }
        gatedInARow++
        if (reason == TURN_BUDGET) agent.continueTask("Checkpoint: you are making progress; carry on.")
        else trackCheckInBackoff(reason, listOf("wait"))
        return true
    }

    // let a burst of events (death, respawn, dusk) settle first
    private suspend fun awaitEventsQuiet() {
        if (previousEventAt == 0L || lastEventAt - previousEventAt >= eventDebounceMs) return
        val start = clock()
        while (true) {
            if (lastPlayerAt > start) return
            val quietFor = clock() - lastEventAt
            if (quietFor >= eventDebounceMs || clock() - start >= EVENT_DEBOUNCE_MAX_MS) return
            delay(minOf(eventDebounceMs - quietFor, 200L))
        }
    }

    private fun doneCoalesceLeftMs(reason: String, enqueuedAt: Long): Long {
        val reviewed = doneReviewedAt
        if (reviewed == 0L || enqueuedAt < reviewed || agent.lastDirectiveAt >= reviewed) return 0
        if (reason == "task_turn_end" && pendingDoneAt > reviewed) return 0
        return reviewed + doneCoalesceMs - clock()
    }

    private fun continuingGoal(reason: String) =
        (reason == "task_turn_end" || reason == "idle") &&
            agent.behavior.agentMode == AgentMode.HELPER && agent.goalManager.getActiveGoal() != null

    // The client registers this capability only for an unpublished survival helper.
    // Recovery work belongs under the current goal. Player requests can still redirect it.
    private fun isDescendant(goal: Goal, id: String): Boolean = synchronized(agent.goalManager) {
        goal.subGoals.any { it.id == id || isDescendant(it, id) }
    }

    private fun survivalFocus(reason: String): Goal? {
        if (reason == "player" || agent.behavior.agentMode != AgentMode.HELPER ||
            agent.findBrainTool("survivalAssist") == null) return null
        return agent.goalManager.getActiveGoal()
    }

    // Keep creation available for player requests. A routine handoff already owns a goal.
    private fun decisionTools(reason: String, adviceSpent: Boolean) = agent.brainToolSchemas().let { tools ->
        val focused = survivalFocus(reason) != null
        val continuing = continuingGoal(reason) || focused
        tools.filterNot {
            (continuing && it.function.name == "setGoal") ||
                (adviceSpent && it.function.name == PLAN_STEP)
        }
    }

    private suspend fun runDecisionTurn(reason: String) {
        if (!agent.behavior.brainEnabled) return
        val turnGeneration = generation.get()
        val decisionToken = automaticDecisionToken
        fun obsolete() = generation.get() != turnGeneration || (reason != "player" && automaticDecisionToken !== decisionToken)
        val turnStartedAt = clock()
        val startedInRecovery = agent.recoveryInFlight
        isThinking = true
        try {
        gatedInARow = 0
        val wakeInfo = buildWakeNote(reason)
        val wakeNote = wakeInfo.text
        val hasBlocker = wakeInfo.hasBlocker
        val taskBusyAtStart = agent.isProcessing || agent.actionBusy
        val playerMsgAtStart = lastPlayerMessage
        var answered = false
        var lastDemand = ModelDemand.BALANCED
        var lastModelId: String? = null

        agent.events.emit("brain_turn_start", mapOf("reason" to reason))
        val executed = mutableListOf<String>()
        var playerHandled = false
        var llmCalls = 0
        val usages = mutableListOf<Usage>()
        var discarded = false

        agent.drainBrainVisionFrame() // drop leftover frame from an earlier turn
        var iters = 0
        var closing = false
        var adviceSpent = false
        while (true) {
            if (iters >= MAX_ITERS) {
                if (!closing && reason == "player" && executed.isNotEmpty() &&
                    !playerHandled && executed.none { it in TERMINAL_TOOLS }) {
                    closing = true
                } else {
                    break
                }
            }
            iters++
            agent.prepareBrainTurn()
            val systemPrompt = agent.brainSystemPrompt()
            val frame = agent.drainBrainVisionFrame() ?: agent.brainVisionFrame()
            if (obsolete()) {
                discarded = true
                break
            }
            val iterNote = when {
                closing -> closingNudge()
                iters == 1 -> wakeNote
                adviceSpent -> listOfNotNull(
                    wakeInfo.blocker?.takeIf { executed.all { it in LOOKUPS } },
                    "No more planStep this turn. Check the advice against current conditions and assign one safe step or wait."
                ).joinToString("\n")
                // A lookup should not erase the reason for this handoff. Do not replay old
                // player instructions or repeat a blocker after a world-changing action.
                executed.all { it in LOOKUPS } -> wakeInfo.blocker
                else -> null
            }
            val messages = buildList {
                add(ChatMessage("system", systemPrompt))
                getSummary()?.let { add(ChatMessage("system", "Previous Brain conversation summary: $it")) }
                addAll(snapshotHistory())
                add(ChatMessage("user", agent.brainStatusNote(iterNote),
                    images = frame?.let(::listOf)))
            }

            val demand = classifyDemand(
                reason = reason,
                iteration = iters,
                closing = closing,
                hasBlocker = hasBlocker,
                recoveryInFlight = startedInRecovery || agent.recoveryInFlight,
                taskBusy = taskBusyAtStart,
                hasVisionFrame = frame != null,
                consecutiveRetasks = consecutiveRetasks,
                lastPlayerMessage = playerMsgAtStart
            )
            val hasFrame = frame != null
            var activeDemand = demand
            var activeModelId = agent.brainModelIdFor(demand, hasVisionFrame = hasFrame)
            var activeLlm = agent.brainLlmFor(demand, hasVisionFrame = hasFrame)
            var useNativeTools = agent.brainNativeToolCallsFor(demand, hasVisionFrame = hasFrame)
            val onToken: (String) -> Unit = { agent.events.emit("brain_token", mapOf("text" to it), replay = false) }
            var response = activeLlm.chatCompletion(messages, tools = if (useNativeTools) decisionTools(reason, adviceSpent) else null, onToken = onToken)
            if (!obsolete() && response.isError && response.finishReason != BudgetedLlmClient.PAUSED && activeDemand != ModelDemand.FULL) {
                val excluded = setOfNotNull(activeModelId)
                val escalatedId = agent.brainModelIdFor(ModelDemand.FULL, hasVisionFrame = hasFrame, excludeModelIds = excluded)
                if (escalatedId != null && escalatedId != activeModelId) {
                    logger.warn(
                        "Brain {} model '{}' failed ({}); escalating turn to '{}'",
                        activeDemand.name.lowercase(),
                        activeModelId,
                        (response.content ?: "unknown").lineSequence().first().take(120),
                        escalatedId
                    )
                    activeDemand = ModelDemand.FULL
                    activeModelId = escalatedId
                    activeLlm = agent.brainLlmFor(ModelDemand.FULL, hasVisionFrame = hasFrame, excludeModelIds = excluded)
                    useNativeTools = agent.brainNativeToolCallsFor(ModelDemand.FULL, hasVisionFrame = hasFrame, excludeModelIds = excluded)
                    response = activeLlm.chatCompletion(messages, tools = if (useNativeTools) decisionTools(reason, adviceSpent) else null, onToken = onToken)
                }
            }
            lastDemand = activeDemand
            lastModelId = activeModelId
            if (response.finishReason == BudgetedLlmClient.PAUSED) break

            llmCalls++
            response.usage?.let { usages += it }
            if (obsolete()) {
                discarded = true
                break
            }

            if (response.isError) {
                val detail = (response.content ?: "unknown error").lineSequence().first().take(200)
                logger.error("Brain LLM request failed: {}", detail)
                // brain_error not error, an "error" event would wake the brain again
                agent.events.emit("brain_error", mapOf("message" to "Brain LLM request failed: $detail"))
                break
            }
            answered = true

            response.reasoning?.takeIf { it.isNotBlank() }?.let {
                agent.events.emit("brain_thinking", mapOf("content" to it))
            }

            var actedTool = false
            var preemptedMidTurn = false

            // The model can still emit a hidden tool by name, or batch two calls in one reply.
            // Record an answer for each call ID, but a reply of only refusals should yield.
            suspend fun runTool(name: String, args: Map<String, Any?>): String? {
                if (obsolete()) {
                    discarded = true
                    return null
                }
                if (name == PLAN_STEP && adviceSpent) return "Already consulted this turn. Use the earlier result."
                if (name == "setGoal" || name == "resumeGoal" || name == "pauseGoal") {
                    val root = survivalFocus(reason)
                    val id = args.stringArg("id")?.trim().orEmpty()
                    if (root != null && (name == "setGoal" || id.isEmpty() || !isDescendant(root, id))) {
                        return "Keep [${root.id}] active. Handle the blocker with directTask or addSubGoal, then " +
                            "continue the original goal. If unsafe, report the blocker and wait."
                    }
                }
                val result = execBrainTool(name, args, reason, turnStartedAt)
                if (name == PLAN_STEP && (reason == "task_turn_end" || reason == "idle")) {
                    adviceSpent = agent.limitStepAdvice()
                }
                executed += name
                actedTool = true
                if (obsolete()) {
                    discarded = true
                    return null
                }
                return result
            }

            if (response.toolCalls.isNullOrEmpty()) {
                response.content?.let { text ->
                    if (!addAssistantReply(text, expectedGeneration = turnGeneration)) {
                        discarded = true
                        return@let
                    }
                    emitBrainThink(text)
                    for (call in ToolParser.parse(text, agent::findBrainTool)) {
                        val result = runTool(call.name, call.args) ?: break
                        if (!addToolResult(call.name, result, expectedGeneration = turnGeneration)) {
                            discarded = true
                            break
                        }
                        if (isPlayerHandled(call.name, result)) playerHandled = true
                        if (call.name == QUICK_ACTION && shouldYieldAfterQuickAction(result, turnStartedAt, startedInRecovery)) {
                            preemptedMidTurn = true
                            break
                        }
                    }
                }
            } else {
                response.content?.let(::emitBrainThink)
                val executedCalls = mutableListOf<Pair<ToolCall, String>>()
                for (tc in response.toolCalls) {
                    val args = parseToolArgs(tc.function.arguments)
                    val result = runTool(tc.function.name, args) ?: break
                    executedCalls += tc to result
                    if (isPlayerHandled(tc.function.name, result)) playerHandled = true
                    if (tc.function.name == QUICK_ACTION && shouldYieldAfterQuickAction(result, turnStartedAt, startedInRecovery)) {
                        preemptedMidTurn = true
                        break
                    }
                }
                if (!discarded && executedCalls.isNotEmpty() &&
                    !recordToolExchange(response.content, executedCalls, turnGeneration)) {
                    discarded = true
                }
            }

            if (discarded || !actedTool || closing || preemptedMidTurn) break
            if (executed.any { it in TERMINAL_TOOLS }) break
        }

        if (!discarded && !obsolete()) {
            if (reason == "player" && !playerHandled && !agent.isProcessing) {
                if (lastPlayerAt <= turnStartedAt) {
                    lastPlayerMessage?.let { agent.submitBrainDirective(TaskDirective(objective = it)) }
                    lastPlayerMessage = null
                }
            }
            trackRetaskLoop(reason, executed)
            trackCheckInBackoff(reason, executed)
            if (answered) lastDecidedAt = turnStartedAt
        }
        if (!obsolete()) compactHistory()
        agent.events.emit("brain_turn_end", mapOf(
            "reason" to reason,
            "demand" to lastDemand.name.lowercase(),
            "model" to (lastModelId ?: ""),
            "tools" to executed.joinToString(","),
            "llm_calls" to llmCalls.toString(),
            "latencies_ms" to usages.joinToString(",") { it.latencyMs.toString() }
        ) + (usages.reduceOrNull(Usage::plus) ?: Usage()).eventFields())
        } finally {
            isThinking = false
        }
    }

    private fun closingNudge(): String {
        val sayCall = if (agent.brainNativeToolCalls) "say(...)" else "!say(...)"
        val directCall = if (agent.brainNativeToolCalls) "directTask(...)" else "!directTask(...)"
        return "[SYSTEM]: You hit the research step limit for this turn. Answer the player now with $sayCall " +
            "and/or hand work over with $directCall. No more lookups."
    }

    private data class WakeNote(val text: String?, val hasBlocker: Boolean, val blocker: String?)

    private fun buildWakeNote(reason: String): WakeNote {
        val routine = reason == "task_turn_end" || reason == "checkin" || reason == "idle"
        val waitCall = if (agent.brainNativeToolCalls) "wait()" else "!wait()"
        val base = if (routine && (agent.isProcessing || agent.actionBusy)) {
            val action = agent.currentAction
            if (action != null) {
                val ageS = agent.currentActionAgeMs.coerceAtLeast(0) / 1000
                val progress = if (agent.madeProgressWithin(5_000)) "making progress"
                    else "no pathing progress in the last 5s"
                "[SYSTEM]: Task is MID-ACTION: `$action` (running ${ageS}s, $progress). " +
                    "Call $waitCall unless it is clearly stuck."
            } else {
                "[SYSTEM]: The Task is between actions. Call $waitCall unless it is clearly stuck."
            }
        } else when (reason) {
            "task_turn_end" -> "[SYSTEM]: The Task finished a turn. Check the status and goals, then continue " +
                "with directTask, complete a goal, or stop."
            "task_error" -> "[SYSTEM]: The Task hit an error. Check the status and recover."
            "checkin" -> "[SYSTEM]: Check-in. Step in only if the Task is stuck or off track, otherwise call $waitCall."
            "idle" -> "[SYSTEM]: The Task is idle but a goal is active. Continue it (directTask) or stop."
            "drive" -> {
                val quickHint = if (agent.findBrainTool(QUICK_ACTION) != null) "quickAction, " else ""
                "[SYSTEM]: You had a thought while idle. Act on it (${quickHint}directTask, setGoal or say) " +
                    "if it fits, or call $waitCall."
            }
            "player" -> playerHint?.let { "[SYSTEM]: $it" }
            else -> null
        }
        if (reason == "player") playerHint = null
        val continuation = if (continuingGoal(reason) && !agent.isProcessing && !agent.actionBusy)
            "Continue the active goal. Check inventory first. If the next step is clear, assign it directly. Skip lookups for items already held."
        else null
        val gate = gateHint.also { gateHint = null }
        val rawBlocker = agent.consumeLastBlocker()
        val blocker = rawBlocker?.let { "Last action blocker (verbatim): \"$it\". Re-plan from this blocker." }
        val hasBlocker = rawBlocker != null || (gate != null && "blocked" in gate.lowercase())
        val social = synchronized(history) {
            if (recentSocialLog.isEmpty()) null
            else "[RECENT SOCIAL CHAT (already answered by your social voice; do not repeat)]:\n" +
                recentSocialLog.joinToString("\n")
        }
        return WakeNote(
            text = listOfNotNull(social, base, continuation, gate, blocker).joinToString("\n").ifEmpty { null },
            hasBlocker = hasBlocker,
            blocker = blocker
        )
    }

    private fun trackRetaskLoop(reason: String, executed: List<String>) {
        if (reason == "player" || reason == "event") {
            consecutiveRetasks = 0
            return
        }
        val fingerprint = progressFingerprint()
        val progressed = fingerprint != lastProgressFingerprint
        lastProgressFingerprint = fingerprint
        if (!progressed && "directTask" in executed) {
            consecutiveRetasks++
            if (consecutiveRetasks >= RETASK_LIMIT) {
                consecutiveRetasks = 0
                cooldownUntil = clock() + COOLDOWN_MS
                logger.warn("Brain re-tasked $RETASK_LIMIT times with no goal progress; pausing non-urgent wakes for ${COOLDOWN_MS / 1000}s")
                addUser("[SYSTEM]: $RETASK_LIMIT directTask calls in a row made no goal progress. " +
                    "Wakes are paused for ${COOLDOWN_MS / 1000}s. Then re-plan: split the goal differently, " +
                    "pause it with pauseGoal and the blocker, or wait. Don't repeat the same directive.")
                agent.events.emit("brain_cooldown", mapOf("seconds" to (COOLDOWN_MS / 1000).toString()))
            }
        } else {
            consecutiveRetasks = 0
        }
    }

    private fun trackCheckInBackoff(reason: String, executed: List<String>) {
        val fingerprint = progressFingerprint()
        val idle = reason == "checkin" && executed.all { it == "wait" } && fingerprint == checkInFingerprint
        checkInFingerprint = fingerprint
        if (!idle) {
            idleCheckIns = 0
            checkInMultiplier = 1
            return
        }
        if (++idleCheckIns >= IDLE_CHECKINS_PER_BACKOFF) {
            idleCheckIns = 0
            if (agent.behavior.brainCheckInSeconds * checkInMultiplier < MAX_CHECKIN_INTERVAL_S) checkInMultiplier *= 2
        }
    }

    private fun progressFingerprint(): String =
        agent.goalManager.getAllGoals().joinToString("|", prefix = "${productiveTurns.get()}:") { g ->
            "${g.id}:${g.status}:${g.progressLog.size}:${g.subGoals.joinToString(",") { "${it.id}=${it.status}" }}"
        }

    private suspend fun execBrainTool(name: String, args: Map<String, Any?>, reason: String, turnStartedAt: Long): String {
        val tool = agent.findBrainTool(name) ?: return "Unknown brain tool: $name"
        val argsPreview = args.entries.joinToString(", ") { (k, v) -> "$k=${v?.toString()?.take(160) ?: ""}" }
        agent.events.emit("brain_tool_call", mapOf("tool_name" to name, "arguments" to argsPreview))
        val asNote = if (name == DIRECT_TASK) directTaskAsNote(args, reason) else null
        val result = try {
            if (name == QUICK_ACTION && reason != "player" && agent.recoveryInFlight) {
                "Refused: a death recovery is running; let it finish or use injectNote instead of quickAction."
            } else if (asNote != null) {
                val note = listOf("objective", "briefing", "approach").mapNotNull { args.stringArg(it)?.takeIf(String::isNotBlank) }
                    .joinToString(" - ").ifEmpty { "(empty directTask)" }
                "$asNote, so this directTask went to the Task as a note instead (no re-task): " +
                    (agent.findBrainTool(INJECT_NOTE)?.let { agent.runBrainTool(it, mapOf("note" to note)) } ?: "No note tool available")
            } else agent.runBrainTool(tool, args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Brain tool '$name' failed", e)
            "Error executing '$name': ${e.message}"
        }
        agent.events.emit("brain_tool_result", mapOf("tool_name" to name, "result" to result))
        if (isPlayerHandled(name, result) && lastPlayerAt <= turnStartedAt) lastPlayerMessage = null
        return result
    }

    private fun isPlayerHandled(toolName: String, result: String): Boolean {
        if (toolName !in HANDLED_PLAYER_TOOLS) return false
        if (toolName == QUICK_ACTION) {
            if (result.startsWith("Refused:") ||
                result.startsWith("quickAction needs") ||
                result.startsWith("quickAction '") ||
                result.startsWith("Invalid quickAction") ||
                result.startsWith("Unknown quickAction") ||
                "[status=cancelled" in result
            ) return false
        }
        return true
    }

    private fun shouldYieldAfterQuickAction(result: String, turnStartedAt: Long, startedInRecovery: Boolean): Boolean =
        lastPlayerAt > turnStartedAt ||
            "[status=cancelled" in result ||
            (!startedInRecovery && agent.recoveryInFlight)

    private fun directTaskAsNote(args: Map<String, Any?>, reason: String): String? {
        if (reason != "player" && agent.recoveryInFlight) return "A death recovery is running"
        val current = agent.currentObjective ?: return null
        val objective = args.stringArg("objective") ?: return null
        val sameGrant = args.stringArg("tools").isNullOrBlank() && args.stringArg("model").isNullOrBlank()
        if (agent.actionBusy && sameGrant && Objectives.nearIdentical(current, objective)) {
            return "The Task is mid-action on the same objective (\"$current\")"
        }
        return null
    }

    private suspend fun fallback(reason: String) {
        if (reason == "player" && !agent.isProcessing) {
            lastPlayerMessage?.let { agent.submitBrainDirective(TaskDirective(objective = it)) }
            lastPlayerMessage = null
        }
    }

    // history is shared with game and network threads, everything locks it
    private fun snapshotHistory(): List<ChatMessage> = synchronized(history) { history.toList() }
    private fun addUser(text: String) = synchronized(history) {
        history.add(ChatMessage("user", text))
        if (historyCharsLocked() > 2 * historyCharBudget) {
            trimOldToolResultsLocked()
            if (historyCharsLocked() > 2 * historyCharBudget) trimLocked()
        }
    }
    private fun addAssistantReply(content: String?, toolCalls: List<ToolCall>? = null, expectedGeneration: Int): Boolean {
        val text = content?.takeIf { it.isNotBlank() }
        val calls = toolCalls?.takeIf { it.isNotEmpty() }
        if (text == null && calls == null) return generation.get() == expectedGeneration
        return synchronized(history) {
            if (generation.get() != expectedGeneration) return@synchronized false
            history.add(ChatMessage("assistant", content = text, toolCalls = calls))
            true
        }
    }
    private fun recordToolExchange(content: String?, executedCalls: List<Pair<ToolCall, String>>, expectedGeneration: Int): Boolean =
        synchronized(history) {
            if (generation.get() != expectedGeneration) return@synchronized false
            val text = content?.takeIf { it.isNotBlank() }
            val calls = executedCalls.map { it.first }.takeIf { it.isNotEmpty() }
            if (text != null || calls != null) {
                history.add(ChatMessage("assistant", content = text, toolCalls = calls))
            }
            for ((tc, result) in executedCalls) {
                history.add(ChatMessage("tool", result, toolCallId = tc.id, name = tc.function.name))
            }
            true
        }
    private fun addToolResult(name: String, result: String, id: String? = null, expectedGeneration: Int): Boolean =
        synchronized(history) {
            if (generation.get() != expectedGeneration) return@synchronized false
            history.add(ChatMessage("tool", result, toolCallId = id, name = name))
            true
        }

    internal fun historyChars(): Int = synchronized(history) { historyCharsLocked() }

    private fun historyCharsLocked(): Int = history.sumOf(::messageChars)

    private fun messageChars(m: ChatMessage): Int {
        val contentLen = m.content?.length ?: 0
        val callsLen = m.toolCalls?.sumOf { tc -> tc.function.name.length + tc.function.arguments.length + 24 } ?: 0
        return maxOf(contentLen + callsLen, 40)
    }

    private fun trimOldToolResultsLocked() {
        val results = history.indices.filter { history[it].role == "tool" }
        for (i in results.dropLast(FULL_TOOL_RESULTS)) {
            val text = history[i].content ?: continue
            val short = text.lineSequence().take(TRIMMED_TOOL_LINES).joinToString("\n").take(TRIMMED_TOOL_CHARS)
            if (short.length + TRIMMED_TOOL_SUFFIX.length < text.length) {
                history[i] = history[i].copy(content = "$short$TRIMMED_TOOL_SUFFIX")
            }
        }
    }

    private fun evictionCutoffLocked(): Int {
        var chars = historyCharsLocked()
        var cutoff = 0
        val target = historyCharBudget * HISTORY_TRIM_TO
        while (chars > target && history.size - cutoff > historyMinMessages) {
            chars -= messageChars(history[cutoff])
            cutoff++
        }
        while (cutoff < history.size && history[cutoff].role == "tool") cutoff++
        // some openai compatible templates reject [system, assistant, ...]
        if (cutoff < history.size && history[cutoff].role == "assistant" &&
            history.subList(cutoff, history.size).any { it.role == "user" }
        ) {
            while (cutoff < history.size && history[cutoff].role != "user") cutoff++
        }
        return cutoff
    }

    private fun trimLocked() {
        val cutoff = evictionCutoffLocked()
        if (cutoff <= 0) return
        repeat(minOf(cutoff, history.size)) { history.removeAt(0) }
        while (history.isNotEmpty() && history.first().role == "tool") history.removeAt(0)
        historyTrimCount++
    }

    private suspend fun compactHistory() {
        val snapshot = synchronized(history) {
            if (historyCharsLocked() <= historyCharBudget) return
            val cutoff = evictionCutoffLocked()
            if (cutoff <= 0) return
            Triple(history.subList(0, cutoff).toList(), cutoff, summary) to (generation.get() to historyTrimCount)
        }
        if (!summarizing.compareAndSet(false, true)) return
        try {
            val (evictData, tokens) = snapshot
            val (evicted, cutoff, priorSummary) = evictData
            val (startGen, startTrim) = tokens
            val folded = summarizeEvicted(evicted, priorSummary)
            synchronized(history) {
                if (generation.get() != startGen) return
                if (folded != null) summary = folded
                if (historyTrimCount == startTrim) {
                    repeat(minOf(cutoff, history.size)) { history.removeAt(0) }
                    while (history.isNotEmpty() && history.first().role == "tool") history.removeAt(0)
                    trimOldToolResultsLocked()
                    historyTrimCount++
                } else {
                    trimOldToolResultsLocked()
                    trimLocked()
                }
            }
        } finally {
            summarizing.set(false)
        }
    }

    private suspend fun summarizeEvicted(evicted: List<ChatMessage>, priorSummary: String?): String? {
        if (agent.llmPaused) return null
        val prompt = buildString {
            appendLine("Summarize this conversation in under 250 words: player requests, decisions, plans,")
            appendLine("blockers and outcomes. Merge the previous summary in; output only the summary.")
            if (priorSummary != null) {
                appendLine("Previous summary:")
                appendLine(priorSummary)
            }
            appendLine("New messages:")
            append(evicted.joinToString("\n", transform = ::formatForSummary))
        }
        return try {
            val response = agent.brainSummarizer.chatCompletion(
                listOf(ChatMessage("user", prompt)),
                maxTokens = 500
            )
            if (response.finishReason == BudgetedLlmClient.PAUSED) return null
            agent.events.emit("llm_summary", (response.usage ?: Usage()).eventFields())
            if (response.isError) return null
            response.content?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Brain history summarization failed: {}", e.message)
            null
        }
    }

    private fun formatForSummary(m: ChatMessage): String = buildString {
        append(m.role)
        m.name?.let { append("($it)") }
        append(": ")
        m.content?.takeIf { it.isNotBlank() }?.let { append(it.take(600)) }
        m.toolCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            if (!m.content.isNullOrBlank()) append(" ")
            append(calls.joinToString(", ") { "${it.function.name}(${it.function.arguments.take(200)})" })
        }
    }

    private fun emitBrainThink(text: String) {
        brainThinkRegex.findAll(text).forEach { m ->
            val c = m.groupValues[1].trim()
            if (c.isNotBlank()) agent.events.emit("brain_thinking", mapOf("content" to c))
        }
    }
}
