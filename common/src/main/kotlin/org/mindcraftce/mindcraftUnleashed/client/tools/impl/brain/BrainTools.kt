package org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.agent.MilestonePlanning
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.SleepTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.AddSubGoalTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.AskResearcherTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.EnvironmentTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ForgetTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.GoalCompleteTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.GoalProgressTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.InspectNetworkTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.KnowledgeTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.PauseGoalTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.PlanObtainTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.RecallTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.RecipeTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.RememberTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ReportGapTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ResumeGoalTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ScanAreaTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SetGoalTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SurvivalAssistTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.WebSearchTool
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.BrainToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.WorldMemoryTools
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.doubleArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.core.vision.CaptureViewSpec

object DirectTaskTool : Tool, ToolSpec by BrainToolContracts.DIRECT_TASK {
    override val parameters = BrainToolContracts.DIRECT_TASK.parameters + ToolParameter("then", "string",
        "Optional next step after verified material gains. Use 'smelt N raw_iron' (1-32) or 'craft stone_pickaxe', 'craft iron_pickaxe', 'craft diamond_pickaxe' or 'craft furnace'.", required = false)

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val directive = BrainToolContracts.directive(args) ?: return "directTask needs an 'objective'"
        return MilestonePlanning.dispatch(agent, directive, args.stringArg("then"))
    }
}

object QuickActionTool : Tool, ToolSpec by BrainToolContracts.QUICK_ACTION {
    val QUICK_ACTIONS: Set<String> = BrainToolContracts.QUICK_ACTION_NAMES.toSet()

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val generation = agent.brain.currentGeneration()
        val directive = agent.currentDirective
        return dispatch(
            rawAction = args.stringArg("action"),
            rawArgs = args.stringArg("args"),
            lookup = ToolRegistry::get,
            sleepWouldDisruptWork = {
                directive != null && onMainThread { agent.activeSurvivalHelper() && !SleepTool.hasBed(agent) }
            },
            eatWouldDisruptWork = {
                directive != null && onMainThread { agent.activeSurvivalHelper() && agent.inventoryOps.findFood() == null }
            },
            stillCurrent = {
                !agent.disconnected && agent.brain.currentGeneration() == generation && agent.currentDirective === directive
            },
            preempt = {
                agent.noteActivity()
                if (agent.isProcessing || agent.currentDirective != null || agent.actionManager.isBusy) {
                    agent.stopTask()
                }
            },
            runner = { tool, parsed -> agent.runTool(tool, parsed) }
        )
    }

    internal suspend fun dispatch(
        rawAction: String?,
        rawArgs: String?,
        lookup: (String) -> Tool?,
        preempt: () -> Unit,
        sleepWouldDisruptWork: suspend () -> Boolean = { false },
        eatWouldDisruptWork: suspend () -> Boolean = { false },
        stillCurrent: () -> Boolean = { true },
        runner: suspend (Tool, Map<String, Any?>) -> ToolResult
    ): String {
        val action = rawAction?.let(ToolGrants::normalizeToolName)?.takeIf { it.isNotBlank() }
            ?: return "quickAction needs an 'action' (${QUICK_ACTIONS.joinToString()})."

        if (action !in QUICK_ACTIONS) {
            return "Refused: '$action' is not allowed in quickAction (${QUICK_ACTIONS.joinToString()}). " +
                "Use directTask for multi-step or non-atomic work."
        }

        val parsedArgs = parseJsonObjectArgs(rawArgs)
            ?: return "Invalid quickAction 'args': must be a JSON object string (like '{\"player\":\"Steve\"}')."

        val targetTool = lookup(action)
            ?: return "Action '$action' is not currently registered."

        // validate params before preempting a running task
        val missing = targetTool.parameters.filter { p ->
            if (!p.required) false
            else {
                val v = parsedArgs[p.name]
                v == null || (v is String && v.isBlank())
            }
        }
        if (missing.isNotEmpty()) {
            val expected = targetTool.parameters.joinToString(", ") {
                if (it.required) "${it.name}: ${it.type}" else "${it.name}?: ${it.type}"
            }
            return "quickAction '$action' missing required argument(s): ${missing.joinToString { it.name }} " +
                "(expected args: {$expected})."
        }

        // Stop or a replacement directive may arrive during either main-thread check.
        if (action == "sleep") {
            val noBed = sleepWouldDisruptWork()
            if (!stillCurrent()) return formatResult(ToolResult.cancelled("Task changed while checking for a bed."))
            if (noBed) return "Refused: no bed carried or within 32 blocks. Current task kept. Let it continue if safe."
        } else if (action == "eat") {
            val noFood = eatWouldDisruptWork()
            if (!stillCurrent()) return formatResult(ToolResult.cancelled("Task changed while checking for food."))
            if (noFood) return "Refused: no food fit to eat now. Current task kept. Let it continue if safe."
        }
        preempt()
        val result = runner(targetTool, parsedArgs)
        return formatResult(result)
    }

    private fun parseJsonObjectArgs(rawArgs: String?): Map<String, Any?>? {
        val trimmed = rawArgs?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        val elem = runCatching { LenientJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        if (elem !is JsonObject) return null
        return parseToolArgs(trimmed)
    }

    internal fun formatResult(result: ToolResult): String {
        if (result.succeeded) return result.text
        val codePart = result.code?.let { ", code=$it" } ?: ""
        return "${result.text} [status=${result.status.wire}$codePart]"
    }
}

object InjectNoteTool : Tool, ToolSpec by BrainToolContracts.INJECT_NOTE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val note = args.stringArg("note")?.takeIf { it.isNotBlank() } ?: return "injectNote needs a 'note'"
        // without a directive the note would start an unbriefed all-tools turn
        if (!agent.resumeLastDirective()) return "No active task to take the note; assign work with directTask."
        agent.injectTaskNote("BRAIN", note)
        return "Injected note into Task: $note"
    }
}

object StopTaskTool : Tool, ToolSpec by BrainToolContracts.STOP_TASK {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        // don't interrupt an action that just started or is making progress, unless forced
        if (!args.boolArg("force")) {
            val action = agent.actionManager.currentAction
            val ageMs = agent.actionManager.currentActionAgeMs
            if (action != null && ageMs >= 0) {
                val progressing = agent.navigation.madeProgressWithin(5_000)
                if (ageMs < 10_000 || progressing) {
                    val state = if (progressing) "actively making progress" else "just getting started"
                    return "Refused: `$action` started ${ageMs / 1000}s ago and is $state; " +
                        "call wait(), or stopTask(force=true) if you are certain."
                }
            }
        }
        agent.stopTask()
        return "Task stopped."
    }
}

object SayTool : Tool, ToolSpec by BrainToolContracts.SAY {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val message = args.stringArg("message")?.takeIf { it.isNotBlank() } ?: return "say needs a 'message'"
        val target = args.stringArg("target")?.takeIf { it.isNotBlank() }
        val voice = args.boolArg("voice")
        agent.repeatOf(message, target)?.let { last ->
            return "Not said: it repeats what you told ${target ?: "everyone"} " +
                "${(System.currentTimeMillis() - last.at) / 1000}s ago (\"${last.sent}\")."
        }
        agent.speak(message, target, voice = voice)
        return "Said to ${target ?: "everyone"}" + (if (voice && agent.voice.canSpeak) " out loud" else "") + ": $message"
    }
}

object AdjustTrustTool : Tool, ToolSpec by BrainToolContracts.ADJUST_TRUST {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val player = args.stringArg("player")?.takeIf { it.isNotBlank() } ?: return "adjustTrust needs a 'player'"
        val delta = args.intArg("delta") ?: return "adjustTrust needs an integer 'delta'"
        val reason = args.stringArg("reason")?.takeIf { it.isNotBlank() }
        agent.relationships.adjustTrust(player, delta, reason)
        val rel = agent.relationships.get(player)
        return "Trust for $player is now ${rel?.trustLevel ?: "?"}/100 (${rel?.disposition})" +
            (reason?.let { " ($it)" } ?: "")
    }
}

object WaitTool : Tool, ToolSpec by BrainToolContracts.WAIT {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String = "Waiting; no action taken."
}

object SetPlaystyleTool : Tool, ToolSpec by BrainToolContracts.SET_PLAYSTYLE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val result = WorldMemoryTools.run(
            name = name,
            args = args,
            memory = agent.memoryBank.world,
            playstyle = agent.playstyle,
            playstylePreference = agent.config.behavior.playstyle
        ) ?: "Unable to update playstyle"
        val snap = agent.playstyle.snapshot(agent.config.behavior.playstyle)
        BrainEventBus.emit("playstyle", mapOf("style" to snap.posture.wire, "source" to snap.source, "reason" to snap.reason))
        return result
    }
}

object BasePlanTool : Tool, ToolSpec by BrainToolContracts.BASE_PLAN {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        WorldMemoryTools.run(
            name = name,
            args = args,
            memory = agent.memoryBank.world,
            currentPos = { agent.currentWorldPos() },
            onWaypointSaved = { wpName, _ ->
                agent.navigation.isAvailable && agent.navigation.setWaypoint(wpName)
            },
            freeSlots = { agent.worldPulseSnapshot()?.worldSense?.freeSlots ?: 24 }
        ) ?: "Unable to execute basePlan"
}

// first-person frame for the brain's next request, separate from task vision
object BrainCaptureViewTool : Tool, ToolSpec by CaptureViewSpec {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (!agent.config.vision.enabled || agent.config.vision.llmAttach == "off") {
            return "Vision is disabled for LLM attachment."
        }
        if (!agent.llmConfig.supportsVision) {
            return "The Brain model endpoint is not marked vision-capable (llm.supportsVision=false), so no frame was captured."
        }
        val rawYaw = args.doubleArg("yaw")
        val rawPitch = args.doubleArg("pitch")
        if (rawYaw?.isFinite() == false || rawPitch?.isFinite() == false) {
            return "Yaw and pitch must be finite numbers."
        }
        val yaw = rawYaw?.toFloat()
        val pitch = rawPitch?.toFloat()
        var keptFacing = false
        if (yaw != null || pitch != null) {
            if (agent.actionManager.isBusy) {
                keptFacing = true
            } else {
                val rotated = onMainThread {
                    if (agent.actionManager.isBusy) return@onMainThread false
                    val player = agent.client.player ?: return@onMainThread false
                    yaw?.let { player.yRot = it }
                    pitch?.let { player.xRot = it.coerceIn(-90f, 90f) }
                    true
                }
                if (rotated) delay(150) else keptFacing = true
            }
        }
        val frame = agent.vision.captureNow(maxAgeMs = 0)
            ?: return "Could not render a frame (no world loaded?)."
        agent.vision.noteConsumed()
        agent.stashBrainVisionFrame(agent.vision.toAttachment(frame))
        val facingNote = if (keptFacing) " (kept current facing while Task is mid-action)" else ""
        return "View captured (${frame.width}x${frame.height}, source=${frame.source})$facingNote. " +
            "The image is attached to the next message."
    }
}

object BrainToolRegistry {
    private val tools = LinkedHashMap<String, Tool>()

    init {
        listOf(
            DirectTaskTool, QuickActionTool, InjectNoteTool, StopTaskTool, SayTool, AdjustTrustTool, WaitTool,
            SetPlaystyleTool, BasePlanTool, SurvivalAssistTool,
            SetGoalTool, AddSubGoalTool, GoalCompleteTool, GoalProgressTool, PauseGoalTool, ResumeGoalTool,
            EnvironmentTool, WebSearchTool, ScanAreaTool, InspectNetworkTool,
            ReportGapTool, KnowledgeTool, AskResearcherTool, RecipeTool, RememberTool, RecallTool, ForgetTool, PlanObtainTool, PlanStepTool,
            BrainCaptureViewTool
        ).forEach { tools[it.name] = it }
    }

    fun get(
        name: String,
        includeCaptureView: Boolean = false,
        includeQuickAction: Boolean = true,
        includeTrust: Boolean = true,
        includeModelParameter: Boolean = true,
        includeFollowUp: Boolean = false
    ): Tool? = tools[name]?.takeIf { usable(it, includeCaptureView, includeQuickAction, includeTrust) }
        ?.let { advertised(it, includeModelParameter, includeFollowUp) }

    fun all(
        includeCaptureView: Boolean = false,
        includeQuickAction: Boolean = true,
        includeTrust: Boolean = true
    ): Collection<Tool> = tools.values.filter { usable(it, includeCaptureView, includeQuickAction, includeTrust) }

    private fun usable(
        t: Tool,
        includeCaptureView: Boolean,
        includeQuickAction: Boolean,
        includeTrust: Boolean
    ) = when (t) {
        is WebSearchTool -> ToolRegistry.get(t.name) != null
        is SurvivalAssistTool -> ToolRegistry.get(t.name) === t
        is BrainCaptureViewTool -> includeCaptureView
        is QuickActionTool -> includeQuickAction
        is AdjustTrustTool -> includeTrust
        else -> true
    }

    fun schemas(
        includeModelParameter: Boolean = true,
        includeCaptureView: Boolean = false,
        includeQuickAction: Boolean = true,
        includeTrust: Boolean = true,
        includeFollowUp: Boolean = false
    ): List<ToolSchema> =
        ToolRegistry.schemasFor(advertisedTools(includeModelParameter, includeCaptureView, includeQuickAction, includeTrust, includeFollowUp))

    fun signatureLines(
        includeModelParameter: Boolean = true,
        includeCaptureView: Boolean = false,
        includeQuickAction: Boolean = true,
        includeTrust: Boolean = true,
        includeFollowUp: Boolean = false
    ): String =
        ToolRegistry.signatureLines(advertisedTools(includeModelParameter, includeCaptureView, includeQuickAction, includeTrust, includeFollowUp))

    private fun advertisedTools(
        includeModelParameter: Boolean,
        includeCaptureView: Boolean,
        includeQuickAction: Boolean,
        includeTrust: Boolean,
        includeFollowUp: Boolean
    ): Collection<Tool> {
        val active = all(includeCaptureView, includeQuickAction, includeTrust)
        return active.map { advertised(it, includeModelParameter, includeFollowUp) }
    }

    // Positional text calls must bind against the same ordered parameters as the prompt.
    private fun advertised(tool: Tool, includeModelParameter: Boolean, includeFollowUp: Boolean): Tool {
        if (tool !== DirectTaskTool || (includeModelParameter && includeFollowUp)) return tool
        return object : Tool by tool {
            override val parameters = tool.parameters.filterNot {
                (!includeModelParameter && it.name == "model") || (!includeFollowUp && it.name == "then")
            }
        }
    }
}
