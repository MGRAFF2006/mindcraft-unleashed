package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

object ResumeGoalTool : Tool, ToolSpec by GoalTools.RESUME_GOAL {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        GoalTools.run(name, agent.goalManager, args) { agent.selfPrompter.resetBackoff() }!!
}
