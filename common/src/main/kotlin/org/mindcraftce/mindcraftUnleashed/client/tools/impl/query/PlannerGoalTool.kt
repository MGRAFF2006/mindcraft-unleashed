package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

/** Only Brain calls have a verified wake reason. A worker grant or script cannot replace that decision. */
interface PlannerGoalTool : TypedTool {
    suspend fun runAsPlanner(agent: Agent, args: Map<String, Any?>): String

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult =
        workerResult(onMainThread { agent.privateAssists() }) { runAsPlanner(agent, args) }

    suspend fun workerResult(privateHelper: Boolean, run: suspend () -> String): ToolResult =
        if (privateHelper) ToolResult.failed(
            "Refused: leave project changes to the Brain. Report progress or a blocker.", ToolCodes.NOT_GRANTED
        ) else ToolResult.fromText(run())
}
