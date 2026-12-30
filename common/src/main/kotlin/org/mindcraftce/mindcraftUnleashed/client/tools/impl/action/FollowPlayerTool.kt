package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object FollowPlayerTool : Tool {
    override val name = "followPlayer"
    override val description = "Continuously follow a player. Will keep following until stopped or the player leaves"
    override val parameters = listOf(
        ToolParameter("player", "string", "Player name to follow")
    )
    override val isAction = true
    override val timeoutMs = 310_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val playerName = args.stringArg("player") ?: return "No player name provided"
        val world = agent.client.level ?: return "Not connected"
        if (!agent.navigation.isAvailable) return "Following requires Baritone"

        val targetPlayer = world.players().find {
            it.name.string.equals(playerName, ignoreCase = true) && agent.worldReader.canSee(it)
        } ?: return "Player '$playerName' not found nearby"

        return when (agent.navigation.follow(targetPlayer)) {
            PathResult.SUCCESS -> "Stopped following '$playerName'"
            PathResult.TIMEOUT -> "Follow ended after 5 minutes"
            PathResult.CANCELLED, PathResult.TOO_FAR -> "Stopped following '$playerName'"
            PathResult.FAILED -> "Could not follow '$playerName'"
            PathResult.NO_BARITONE -> "Baritone not available"
        }
    }
}
