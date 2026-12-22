package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool

object GoalCompleteTool : Tool, ToolSpec by GoalTools.GOAL_COMPLETE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val generation = agent.brain.currentGeneration()
        val goals = agent.goalManager
        val activeId = goals.getActiveGoal()?.id
        return onMainThread {
            synchronized(goals) {
                if (agent.disconnected || generation != agent.brain.currentGeneration() ||
                    activeId != goals.getActiveGoal()?.id) {
                    return@synchronized "Error: Goal changed. Check the current goal before completing it."
                }
                GoalTools.run(name, goals, args) {
                    agent.selfPrompter.resetBackoff()
                    agent.onGoalCompleted()
                }!!
            }
        }
    }
}
