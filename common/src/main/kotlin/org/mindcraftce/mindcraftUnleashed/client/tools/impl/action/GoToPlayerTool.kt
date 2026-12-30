package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult

object GoToPlayerTool : TypedTool {
    override val name = "goToPlayer"
    override val description = "Navigate to a player's current position"
    override val parameters = listOf(
        ToolParameter("player", "string", "Player name to go to")
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val playerName = args.stringArg("player") ?: return ToolResult.failed("No player name provided", ToolCodes.BAD_ARGS)
        val world = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)

        val targetPlayer = world.players().find {
            it.name.string.equals(playerName, ignoreCase = true) && agent.worldReader.canSee(it)
        } ?: return ToolResult.failed("Player '$playerName' not found nearby", ToolCodes.NOT_FOUND)

        val target = targetPlayer.blockPosition()
        val nav = agent.navigation.goNearOutcome(target, 2)
        return when (val result = nav.result) {
            PathResult.SUCCESS -> ToolResult.ok("Arrived near player '$playerName'")
            PathResult.TIMEOUT -> ToolResult.failed("Timed out navigating to '$playerName'", ToolCodes.TIMEOUT)
            PathResult.FAILED -> agent.navigation.failureResult(result, "player '$playerName'")
            PathResult.CANCELLED -> if (nav.cause?.kind == StopKind.HAZARD)
                agent.navigation.failureResult(result, "player '$playerName'", nav.cause)
                else ToolResult.ofPath(result, "Navigation cancelled")
            PathResult.TOO_FAR -> ToolResult.ofPath(result, "Navigation cancelled")
            PathResult.NO_BARITONE -> {
                val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
                val dist = player.blockPosition().distManhattan(target)
                if (dist <= 3) ToolResult.ok("Arrived near player '$playerName'")
                else ToolResult.failed("Stopped near '$playerName', distance: $dist (no Baritone)", ToolCodes.NO_BARITONE)
            }
        }
    }
}
