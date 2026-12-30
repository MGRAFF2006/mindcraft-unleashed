package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object FarmTool : Tool {
    override val name = "farm"
    override val description = "Automatically farm crops in a radius around you. Baritone will harvest mature crops and replant them"
    override val parameters = listOf(
        ToolParameter("radius", "integer", "Farming radius in blocks (default 32)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 310_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val radius = args.intArg("radius") ?: 32
        if (agent.fairPlay) return "Blocker: Automatic farming searches unseen crops. In player sight, explore for a field and harvest visible mature crops with mine."
        if (!agent.navigation.isAvailable) return "Farming requires Baritone"

        return when (agent.navigation.farm(radius)) {
            PathResult.SUCCESS -> "Finished farming (radius: $radius)"
            PathResult.TIMEOUT -> "Farming timed out"
            PathResult.FAILED -> "Farming failed: no farmable crops found nearby"
            PathResult.CANCELLED, PathResult.TOO_FAR -> "Farming cancelled"
            PathResult.NO_BARITONE -> "Baritone not available"
        }
    }
}
