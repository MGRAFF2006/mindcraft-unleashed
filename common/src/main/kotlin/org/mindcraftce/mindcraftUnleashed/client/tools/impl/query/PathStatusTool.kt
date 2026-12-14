package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object PathStatusTool : Tool {
    override val name = "pathStatus"
    override val description = "Check the current pathing/navigation status"
    override val parameters = emptyList<ToolParameter>()
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (!agent.navigation.isAvailable) return "Baritone not available"

        val status = agent.navigation.getStatus()
        if (!status.isPathing && status.processName == null) return "Not currently pathing"

        return buildString {
            append("Pathing: ${status.isPathing}")
            status.processName?.let { append(" | Process: $it") }
            status.goal?.let { append(" | Goal: $it") }
            status.estimatedSecondsRemaining?.let { append(" | ~${it.fixed(0)}s remaining") }
        }
    }
}
