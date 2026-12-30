package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.PlanStepTool
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode

internal object MilestonePlanning {
    // Don't put another model call in front of immediate responses or single, concrete actions.
    private val urgent = Regex("""\b(flee|escape|retreat|defend|eat|heal|rescue|recover|emergency|immediately|urgent)\b""", RegexOption.IGNORE_CASE)
    private val simple = Regex("""(craft|obtain|mine|smelt|collect|equip|sleep|follow|pick up)\s+(?:\d+\s+|an?\s+)?[\w:-]+[.!]?""", RegexOption.IGNORE_CASE)

    internal fun needsPlan(objective: String, health: Float, recovering: Boolean): Boolean =
        health > 8f && !recovering && !urgent.containsMatchIn(objective) && !simple.matches(objective.trim())

    // A concrete briefing plus an approach already gives the local worker its next step.
    internal fun alreadyBriefed(task: TaskDirective, compactWorker: Boolean, modelSelection: Boolean): Boolean =
        !modelSelection && compactWorker && task.briefing.isNotBlank() && task.directive.isNotBlank()

    internal fun withAdvice(task: TaskDirective, advice: String?): TaskDirective {
        if (advice.isNullOrBlank()) return task
        val note = "Optional plan. Verify it against the current world and choose your own tactics.\n$advice"
        return task.copy(briefing = listOf(task.briefing, note).filter(String::isNotBlank).joinToString("\n"))
    }

    /** The worker never waits for a new plan in the middle of an action. */
    suspend fun dispatch(agent: Agent, task: TaskDirective, then: String? = null): String {
        val generation = agent.brain.currentGeneration()
        val previous = agent.currentDirective
        val last = agent.lastDirective
        val goal = agent.goalManager.getActiveGoal()?.id
        val level = agent.client.level
        val plan = goal != null && agent.config.behavior.agentMode == AgentMode.HELPER &&
            !agent.isProcessing && !agent.actionBusy &&
            needsPlan(task.objective, agent.client.player?.health ?: 0f, agent.recoveryInFlight) &&
            !(agent.config.behavior.fastMacros && agent.client.singleplayerServer?.isPublished == false &&
                alreadyBriefed(task, CoreTools.useCompactSchema(agent.taskLlmConfig), agent.config.modelSelection.enabled))
        val advice = if (plan) {
            BrainEventBus.emit("milestone_planning")
            val constraints = listOf(task.directive, task.briefing).filter(String::isNotBlank).joinToString("\n")
            PlanStepTool.brief(agent, task.objective, constraints)
        } else null

        // Stopping, reassigning or switching worlds while the adviser was busy invalidates its answer.
        return onMainThread {
            if (agent.disconnected || generation != agent.brain.currentGeneration() || level == null || level !== agent.client.level ||
                agent.client.player?.isAlive != true || agent.llmPaused || previous !== agent.currentDirective ||
                last !== agent.lastDirective || goal != agent.goalManager.getActiveGoal()?.id ||
                (plan && (agent.recoveryInFlight || agent.actionBusy || agent.isProcessing))) {
                return@onMainThread "Assignment skipped because the task or world changed. Check current status."
            }
            val warning = agent.submitRoutine(withAdvice(task, advice)) { assigned ->
                if (then != null) PreparedRecipe.stage(agent, assigned, then)
                null
            }
            if (plan) BrainEventBus.emit("milestone_ready", mapOf("advised" to (advice != null).toString()))
            (warning?.let { "WARNING: $it\n" } ?: "") +
                "Task assigned: ${task.objective} (model: ${agent.taskModelLabelFor(agent.currentDirective)})" +
                (task.allowedTools?.let { " (tools: ${it.joinToString()})" } ?: "")
        }
    }
}
