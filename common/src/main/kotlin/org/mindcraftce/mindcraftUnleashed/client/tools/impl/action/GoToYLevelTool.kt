package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.Direction
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.HazardAbortGuard
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import kotlin.math.abs

object GoToYLevelTool : TypedTool {
    override val name = "goToYLevel"
    override val description = "Dig or climb to a target Y level. Useful for mining at specific depths (like Y=-59 for diamonds, Y=11 for ancient debris)"
    override val parameters = listOf(
        ToolParameter("y", "integer", "Target Y level to reach")
    )
    override val isAction = true

    // 1 block slack for swimming and half slabs
    private const val ARRIVAL_SLACK = 1

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val y = args.intArg("y") ?: return ToolResult.failed("No Y level provided", ToolCodes.BAD_ARGS)

        if (!agent.navigation.isAvailable) return ToolResult.failed("Y-level navigation requires Baritone", ToolCodes.NO_BARITONE)

        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val startPos = player.blockPosition()
        val startY = startPos.y

        agent.navigation.recentYHazardAbort(y, startPos)?.let { abort ->
            val ago = ((System.currentTimeMillis() - abort.atMs) / 1000).coerceAtLeast(1)
            val at = "(${abort.hazardPos.x}, ${abort.hazardPos.y}, ${abort.hazardPos.z})"
            val detour = onMainThread {
                val world = agent.client.level ?: return@onMainThread null
                if (player !== agent.client.player || !player.isAlive) return@onMainThread null
                Hazards.detour(player.blockPosition(),
                    passable = { world.hasChunkAt(it) && world.isEmptyBlock(it) },
                    holds = { world.hasChunkAt(it) && world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
                    isHazard = { Hazards.isBurnHazard(world, it) },
                    clear = {
                        agent.navigation.recentYHazardAbort(y, it) == null &&
                            agent.navigation.recentBlockHazardAbort(it, startPos) == null &&
                            agent.navigation.recentFailCount(it) == 0
                    })
            }
            val hint = if (detour == null) "No clear walking detour found. Change route or report taskBlocked."
                else "If safe, try goToBlock(x=${detour.x},y=${detour.y},z=${detour.z}) once, then reassess."
            return ToolResult.failed(
                "Refused goToYLevel($y): moving toward Y=${abort.targetY} from here was aborted ${ago}s ago " +
                    "(${abort.detail} at $at). Move at least ${HazardAbortGuard.DEFAULT_Y_CLEARANCE} blocks " +
                    "away horizontally first. $hint",
                ToolCodes.REPEATED_FAILURE
            )
        }

        if (y < startY - ARRIVAL_SLACK) MiningRequirements.preparePickaxe(agent)
        val nav = agent.navigation.goToYLevelOutcome(y)
        val finalPos = (agent.client.player ?: player).blockPosition()
        if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            agent.navigation.recordYHazardAbort(y, startY, finalPos, nav.cause)
        }
        return outcome(nav.result, y, startY, finalPos.y, nav.cause)
    }

    // baritone goes idle when it can't path (looks like SUCCESS) so check the real Y
    internal fun outcome(
        result: PathResult,
        targetY: Int,
        startY: Int,
        finalY: Int,
        cause: StopCause? = null
    ): ToolResult {
        val arrived = abs(finalY - targetY) <= ARRIVAL_SLACK
        return when {
            result == PathResult.SUCCESS && arrived -> ToolResult.ok("Reached Y=$finalY (was at Y=$startY)")
            result == PathResult.SUCCESS || result == PathResult.FAILED -> ToolResult.failed(
                "Could not get to Y=$targetY: still at Y=$finalY (started at Y=$startY). " +
                    "No path up or down from here (open water, air, or no blocks to pillar with)",
                if (finalY == startY) ToolCodes.UNREACHABLE else ToolCodes.INCOMPLETE
            )
            result == PathResult.TIMEOUT -> ToolResult.failed("Timed out reaching Y=$targetY (currently at Y=$finalY)", ToolCodes.TIMEOUT)
            result == PathResult.NO_BARITONE -> ToolResult.failed("Baritone not available", ToolCodes.NO_BARITONE)
            else -> {
                val msg = when (cause?.kind) {
                    StopKind.HAZARD -> "Navigation to Y=$targetY blocked at Y=$finalY (${cause.detail}). " +
                        "Move at least ${HazardAbortGuard.DEFAULT_Y_CLEARANCE} blocks away horizontally before trying goToYLevel($targetY) again."
                    StopKind.DISCONNECT -> "Navigation to Y=$targetY cancelled at Y=$finalY (${cause.detail})"
                    else -> "Navigation cancelled at Y=$finalY"
                }
                ToolResult.ofPath(result, msg, cause = cause)
            }
        }
    }
}
