package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.world.invalidBlock
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.Navigation
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import kotlin.math.roundToInt
import kotlin.math.sqrt

object GoToBlockTypeTool : TypedTool {
    override val name = "goToBlockType"
    override val description = "Walk to the nearest block of a given type within a radius (default $DEFAULT_RADIUS blocks), " +
        "like a chest or bed. Not for stations: smelt and craft find or place their own furnace / crafting table."
    override val parameters = listOf(
        ToolParameter("blockType", "string", "Block type to go to, like 'chest', 'bell', 'diamond_ore'"),
        ToolParameter("radius", "integer", "Search radius in blocks (default $DEFAULT_RADIUS)", required = false)
    )
    override val isAction = true

    private const val DEFAULT_RADIUS = 64
    private const val MAX_TARGETS = 3

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val blockType = args.stringArg("blockType") ?: return ToolResult.failed("No block type provided", ToolCodes.BAD_ARGS)
        invalidBlock(blockType)?.let { return ToolResult.failed(it, ToolCodes.BAD_ARGS) }
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val target = Identifier.parse(blockType)
        val maxTravel = agent.navigation.maxTravelBlocks.takeIf { it > 0 } ?: Int.MAX_VALUE
        val radius = (args.intArg("radius") ?: DEFAULT_RADIUS).coerceIn(1, maxTravel)

        // bounded search so baritone doesn't chase far away cached blocks
        val targets = agent.worldReader.findBlocksFast(target, MAX_TARGETS, radius)
        if (targets.isEmpty()) {
            val station = if (StationPlacementGuard.isStation(target))
                " For a station, smelt/craft place their own, or craft and placeBlock one here." else ""
            val missing = if (agent.fairPlay) "No '$blockType' in sight. Explore in a new direction."
                else "No '$blockType' within $radius blocks."
            return ToolResult.failed(missing + station, ToolCodes.NOT_FOUND)
        }

        var last = PathResult.FAILED
        for (pos in targets) {
            ObtainTool.lavaTravelBlocker(agent, target)?.let { return it }
            val nav = agent.navigation.goToGetBlockOutcome(pos)
            last = nav.result
            if (last == PathResult.SUCCESS || last == PathResult.NO_BARITONE) break
            if (last == PathResult.CANCELLED) return agent.navigation.failureResult(last, blockType, nav.cause)
        }
        val reached = targets.firstOrNull { agent.navigation.isWithinReach(it) }
        val pos = reached ?: targets.first()
        val at = "(${pos.x}, ${pos.y}, ${pos.z})"
        return when {
            reached != null -> ToolResult.ok("Arrived at $blockType $at")
            last == PathResult.NO_BARITONE -> {
                val dist = sqrt(player.blockPosition().distSqr(pos)).roundToInt()
                ToolResult.failed("Stopped near $blockType $at, distance: $dist", ToolCodes.NO_BARITONE)
            }
            last == PathResult.TIMEOUT -> ToolResult.failed("Gave up on the nearest $blockType $at: the trip stopped getting closer or ran past " +
                "${Navigation.GET_TO_BLOCK_MAX_MS / 1000}s, so it's hard to reach (like inside a structure). Pick another target.", ToolCodes.TIMEOUT)
            else -> agent.navigation.failureResult(last, "$blockType $at")
        }
    }
}
