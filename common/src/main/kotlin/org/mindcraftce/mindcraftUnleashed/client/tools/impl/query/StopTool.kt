package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object StopTool : Tool {
    override val name = "stop"
    override val description = "Stop the current action and all navigation/mining/farming processes"
    override val parameters = emptyList<ToolParameter>()
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        agent.actionManager.interrupt()
        agent.navigation.stopFollowing()
        agent.navigation.stop()
        return "Stopped all actions and navigation"
    }
}
