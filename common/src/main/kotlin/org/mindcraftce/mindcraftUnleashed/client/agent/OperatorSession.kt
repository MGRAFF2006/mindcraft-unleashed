package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.world.level.storage.LevelResource
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import java.security.MessageDigest

/** Dashboard requests are bound to the world where the operator composed them. */
internal class OperatorSession(private val agent: Agent) {
    val scope: String? get() {
        val client = agent.client
        if (agent.disconnected || client.player == null || client.level == null) return null
        val save = client.singleplayerServer?.getWorldPath(LevelResource.ROOT)?.toAbsolutePath()?.normalize()
        return scopeFor(save?.toString(), client.currentServer?.ip)
    }

    fun goalError(scope: String): String? = when {
        scope != this.scope -> "World changed. Review your goal before sending."
        !agent.config.behavior.brainEnabled -> "Enable the Brain to coordinate a goal."
        agent.llmPaused -> "The model budget is exhausted."
        BrainEventBus.pendingIntervention != null -> "Review the pending action first."
        else -> null
    }

    fun snapshot(): String = buildString {
        agent.goalManager.getActiveGoal()?.let { appendLine("Goal: ${it.description.take(600)}") }
        agent.currentDirective?.let { appendLine("Current milestone: ${it.objective.take(400)}") }
        agent.worldPulseSnapshot()?.let {
            appendLine(it.stats.take(400))
            appendLine("Inventory: ${it.inventory.take(800)}")
            appendLine(it.equipment.take(200))
        }
    }

    // Called on the game thread. Invalidate pending decisions before handing over a new goal.
    fun runGoal(message: String) {
        agent.brain.preempt()
        agent.stopTask()
        agent.selfPrompter.stop()
        focus(agent.goalManager, message)
        agent.selfPrompter.start(message)
        agent.selfPrompter.resetBackoff()
        agent.maybeInferPlaystyle(message)
        BrainEventBus.emit("operator_goal", mapOf("goal" to message))
        if (!SurvivalRoutine.start(agent, message)) agent.brain.onGoalRequest(message)
    }

    fun stop() {
        agent.brain.preempt()
        agent.stopTask()
        agent.selfPrompter.stop()
        focus(agent.goalManager, null)
    }

    companion object {
        const val MAX_GOAL_LENGTH = 4000

        internal fun scopeFor(save: String?, server: String?): String? {
            val identity = when {
                !save.isNullOrBlank() -> "save:$save"
                !server.isNullOrBlank() -> "server:$server"
                else -> return null
            }
            return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        // Never delete a partially completed project. Running its exact goal again resumes it.
        internal fun focus(goals: GoalManager, message: String?) = synchronized(goals) {
            val open = goals.getAllGoals().filter { it.status == GoalStatus.ACTIVE || it.status == GoalStatus.PAUSED }
            val selected = open.firstOrNull { it.description == message }
            for (goal in open) {
                if (goal.status == GoalStatus.ACTIVE && goal.id != selected?.id)
                    goals.pauseGoal(goal.id, reason = if (message == null) "Stopped from dashboard" else "Another goal selected")
            }
            if (message != null) {
                if (selected == null) goals.addGoal(message)
                else if (selected.status == GoalStatus.PAUSED) goals.resumeGoal(selected.id)
            }
        }
    }
}
