package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool

object GoalCompleteTool : Tool, ToolSpec by GoalTools.GOAL_COMPLETE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        onMainThread {
            GoalTools.run(name, agent.goalManager, args) {
                agent.selfPrompter.resetBackoff()
                agent.onGoalCompleted()
            }!!
        }
}
