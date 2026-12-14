package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool

object TaskDoneTool : Tool, ToolSpec by TaskToolContracts.TASK_DONE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val summary = args.stringArg("summary")?.takeIf { it.isNotBlank() }
        agent.signalTaskComplete(summary)
        return "Objective marked done. Control returns to the Brain." + (summary?.let { " ($it)" } ?: "")
    }
}

object TaskBlockedTool : Tool, ToolSpec by TaskToolContracts.TASK_BLOCKED {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val reason = args.stringArg("reason")?.takeIf { it.isNotBlank() }
            ?: return "taskBlocked needs a 'reason'"
        agent.signalTaskBlocked(reason)
        return "Reported blocker. Control returns to the Brain to re-plan."
    }
}
