package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool

/** Only Brain calls have a verified wake reason. A worker grant or script cannot replace that decision. */
interface PlannerGoalTool : Tool {
    suspend fun runAsPlanner(agent: Agent, args: Map<String, Any?>): String

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        if (onMainThread { agent.privateAssists() }) "Refused: leave project changes to the Brain. Report progress or a blocker."
        else runAsPlanner(agent, args)
}
