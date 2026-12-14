package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.WorldMemoryTools

object RememberTool : Tool, ToolSpec by WorldMemoryTools.REMEMBER {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        WorldMemoryTools.run(
            name = name,
            args = args,
            memory = agent.memoryBank.world,
            currentPos = { agent.currentWorldPos() },
            onWaypointSaved = { wpName, _ ->
                agent.navigation.isAvailable && agent.navigation.setWaypoint(wpName)
            }
        ) ?: "Unable to save memory"
}
