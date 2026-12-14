package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.WorldMemoryTools

object ForgetTool : Tool, ToolSpec by WorldMemoryTools.FORGET {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String =
        WorldMemoryTools.run(
            name = name,
            args = args,
            memory = agent.memoryBank.world
        ) ?: "Unable to forget memory"
}
