package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object FleeTool : Tool {
    override val name = "flee"
    override val description = "Run away from the nearest entity of a given type to a safe distance"
    override val parameters = listOf(
        ToolParameter("entityType", "string", "Entity type to flee from, like 'creeper', 'zombie', or a player name"),
        ToolParameter("distance", "integer", "How many blocks to put between you and it", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val entityType = args.stringArg("entityType") ?: return "No entity type provided"
        val distance = args.intArg("distance") ?: 16
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return "No '$entityType' found nearby"
        return agent.combat.flee(entity, distance)
    }
}
