package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus

class SelfPrompter(private val agent: Agent) {
    var currentGoal: String? = null
        private set
    @Volatile private var idleTicks = 0
    @Volatile private var promptCount = 0

    // restored goals stay dormant until the brain gives a directive for them
    @Volatile
    var dormant = false

    // starts at 30s, backs off up to 4 min between nudges
    private val idleThreshold: Int get() = 600 + minOf(promptCount * 600, 4200)

    fun start(goal: String) {
        currentGoal = goal
        idleTicks = 0
        promptCount = 0
        if (agent.goalManager.getActiveGoal() == null) {
            agent.goalManager.addGoal(goal, priority = 0)
        }
    }

    fun stop() {
        currentGoal = null
        idleTicks = 0
        promptCount = 0
    }

    fun tick() {
        val activeGoal = agent.goalManager.getActiveGoal()
        currentGoal = activeGoal?.description

        if (currentGoal == null) {
            idleTicks = 0
            promptCount = 0
            return
        }
        if (dormant) return
        if (agent.isProcessing || agent.actionManager.isBusy) {
            idleTicks = 0
            return
        }

        idleTicks++
        if (idleTicks < idleThreshold) return
        idleTicks = 0
        val brain = agent.config.behavior.brainEnabled
        if (brain && agent.brain.ranWithinMs(20_000)) return
        promptCount++
        BrainEventBus.emit("self_prompt", mapOf("goal" to currentGoal!!, "prompt_count" to promptCount.toString()))
        if (brain) agent.brain.onIdle()
        else agent.onChatMessage(agent.profile.name, buildSelfPrompt(activeGoal!!))
    }

    fun resetIdleTimers() {
        promptCount = 0
        idleTicks = 0
    }

    fun resetBackoff() {
        promptCount = 0
        idleTicks = 0
        dormant = false
    }

    private fun buildSelfPrompt(goal: Goal): String {
        val sb = StringBuilder()
        sb.append("I should continue working on my goal: ${goal.description}")

        val activeSubs = goal.subGoals.filter { it.status == GoalStatus.ACTIVE }
        val completedSubs = goal.subGoals.filter { it.status == GoalStatus.COMPLETED }

        if (activeSubs.isNotEmpty()) {
            sb.append("\nNext sub-task: ${activeSubs.first().description}")
        }
        if (completedSubs.isNotEmpty()) {
            sb.append("\nAlready done: ${completedSubs.joinToString(", ") { it.description }}")
        }
        if (goal.progressLog.isNotEmpty()) {
            sb.append("\nLast progress: ${goal.progressLog.last()}")
        }

        val recent = agent.history.recentToolResults(5)
        if (recent.isNotEmpty()) {
            sb.append("\nRecent action results:")
            recent.forEach { (name, res) ->
                sb.append("\n  - $name -> ${res.replace('\n', ' ').take(160)}")
            }
            val repeated = recent.groupingBy { it.first }.eachCount().filterValues { it >= 3 }
            if (repeated.isNotEmpty()) {
                sb.append("\nYou have called ${repeated.keys.joinToString()} ${repeated.values.maxOrNull() ?: 3}+ times in a row " +
                    "with little to show for it. Stop repeating it and try a genuinely different approach.")
            }
        }

        if (promptCount > 2) {
            sb.append("\nI've been idle for a while. Let me reassess what I need to do next.")
        }

        return sb.toString()
    }
}
