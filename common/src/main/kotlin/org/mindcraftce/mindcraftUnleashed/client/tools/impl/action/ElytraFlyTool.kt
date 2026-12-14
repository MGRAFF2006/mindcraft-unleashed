package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ElytraFlyTool : Tool {
    override val name = "elytraFly"
    override val description = "Fly to coordinates using elytra and fireworks. Requires elytra equipped and firework rockets in inventory"
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate (flight altitude)", required = false),
        ToolParameter("z", "integer", "Z coordinate")
    )
    override val isAction = true
    override val timeoutMs = 310_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (!agent.navigation.isAvailable) return "Elytra flight requires Baritone"
        if (!agent.navigation.isElytraReady) return "Elytra system not ready (is elytra equipped?)"

        val x = args.intArg("x") ?: return "Invalid x coordinate"
        val z = args.intArg("z") ?: return "Invalid z coordinate"
        val y = args.intArg("y") ?: 120
        val target = BlockPos(x, y, z)
        val player = agent.client.player ?: return "Not connected"
        val startDist = player.blockPosition().distManhattan(target)

        return when (agent.navigation.elytraTo(target)) {
            PathResult.SUCCESS -> "Flew to ($x, $y, $z) ($startDist blocks covered)"
            PathResult.TIMEOUT -> "Elytra flight timed out"
            PathResult.FAILED -> "Elytra flight failed (check elytra and firework rockets)"
            PathResult.CANCELLED, PathResult.TOO_FAR -> "Flight cancelled"
            PathResult.NO_BARITONE -> "Baritone not available"
        }
    }
}
