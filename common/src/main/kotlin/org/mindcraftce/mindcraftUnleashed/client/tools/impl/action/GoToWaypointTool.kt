package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.core.agent.PlaceCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import kotlin.math.roundToInt

object GoToWaypointTool : TypedTool {
    override val name = "goToWaypoint"
    override val description = "Navigate to a previously saved waypoint/place (checks dimension first so you don't walk to wrong-dimension coords)"
    override val parameters = listOf(
        ToolParameter("name", "string", "Name of the waypoint to go to (like 'home')")
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val name = args.stringArg("name") ?: return ToolResult.failed("No waypoint name provided", ToolCodes.BAD_ARGS)
        val here = agent.currentWorldPos() ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)

        val place = agent.memoryBank.world.recallPlace(name)
        if (place != null && !place.pos.sameDimension(here)) {
            val portal = agent.memoryBank.world.nearestPlace(here, setOf(PlaceCategory.PORTAL))
            val portalHint = portal?.let {
                val d = here.horizontalDist(it.pos).roundToInt()
                " Nearest remembered portal here: '${it.name}' at ${it.pos.shortText()} (~${d}m ${here.compassToward(it.pos)})."
            } ?: ""
            return ToolResult.blocked(
                "Waypoint '$name' is in ${place.pos.dimension} at ${place.pos.shortText()}, but you are in ${here.dimension}. " +
                    "Cross dimensions first (use travelToDimension or a portal).$portalHint",
                "waypoint '$name' is in ${place.pos.dimension}",
                ToolCodes.WRONG_DIMENSION
            )
        }

        val wpNav = agent.navigation.goToWaypointOutcome(name)
        when (wpNav.result) {
            PathResult.SUCCESS -> return ToolResult.ok("Arrived at waypoint '$name'")
            PathResult.FAILED, PathResult.NO_BARITONE -> {}
            PathResult.CANCELLED -> return if (wpNav.cause?.kind == StopKind.HAZARD)
                agent.navigation.failureResult(wpNav.result, "waypoint '$name'", wpNav.cause)
                else ToolResult.ofPath(wpNav.result, "Navigation to waypoint '$name' cancelled")
            else -> return legStatus(agent, name, place?.pos, wpNav.result)
        }

        val targetPos = place?.pos
            ?: return ToolResult.failed("Waypoint '$name' not found", ToolCodes.NOT_FOUND)

        val blockPos = BlockPos(targetPos.x, targetPos.y, targetPos.z)
        val nav = agent.navigation.goToOutcome(blockPos)
        val navResult = nav.result
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val dist = player.blockPosition().distManhattan(blockPos)

        return when (navResult) {
            PathResult.SUCCESS -> ToolResult.ok("Arrived at waypoint '$name' ${targetPos.shortText()}")
            PathResult.NO_BARITONE -> if (dist <= 3) ToolResult.ok("Arrived at waypoint '$name'")
                else ToolResult.failed("Stopped near waypoint '$name', distance: $dist", ToolCodes.NO_BARITONE)
            PathResult.CANCELLED -> if (nav.cause?.kind == StopKind.HAZARD)
                agent.navigation.failureResult(navResult, "waypoint '$name'", nav.cause)
                else ToolResult.ofPath(navResult, "Navigation to waypoint '$name' cancelled")
            else -> legStatus(agent, name, targetPos, navResult)
        }
    }

    private fun legStatus(agent: Agent, name: String, target: WorldPos?, result: PathResult): ToolResult {
        val now = agent.currentWorldPos()
        val tail = if (now != null && target != null && now.sameDimension(target)) {
            val rem = now.horizontalDist(target).roundToInt()
            val dir = now.compassToward(target)
            " Now at ${now.shortText()}, ~${rem}m $dir remaining to '$name' ${target.shortText()}."
        } else ""
        return when (result) {
            PathResult.TOO_FAR -> ToolResult.partial(
                "Made one travel leg toward waypoint '$name' (hit per-leg travel limit).$tail Call goToWaypoint('$name') again to continue the next leg.",
                ToolCodes.TOO_FAR
            )
            PathResult.TIMEOUT -> ToolResult.ofPath(result, "Timed out navigating to waypoint '$name'.$tail")
            PathResult.FAILED -> ToolResult.ofPath(result, "Could not find path to waypoint '$name'.$tail")
            else -> ToolResult.ofPath(result, "Navigation to waypoint '$name': $result.$tail")
        }
    }
}
