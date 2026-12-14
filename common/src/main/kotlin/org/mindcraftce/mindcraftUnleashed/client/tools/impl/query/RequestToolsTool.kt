package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object RequestToolsTool : Tool, ToolSpec by TaskToolContracts.REQUEST_TOOLS {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val names = args.listArg("names") ?: return "requestTools needs 'names'"
        return agent.requestTools(names, args.stringArg("reason").orEmpty())
    }
}
