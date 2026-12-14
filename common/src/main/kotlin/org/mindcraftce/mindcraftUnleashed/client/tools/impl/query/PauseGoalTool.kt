package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

object PauseGoalTool : Tool, ToolSpec by GoalTools.PAUSE_GOAL {
    override val description: String =
        "Pause a goal or sub-goal while waiting on a blocker, pack fix, or research answer. " +
            "If no ID is given, pauses the current active goal. When waitingOn matches a gap id, " +
            "research question id, or mod id, the goal resumes automatically once resolved."

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        GoalTools.run(name, agent.goalManager, args) { agent.selfPrompter.resetIdleTimers() }!!
}
