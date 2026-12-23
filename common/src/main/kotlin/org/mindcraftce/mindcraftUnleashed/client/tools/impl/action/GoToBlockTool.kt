package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.HazardAbortGuard
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import kotlin.math.abs

object GoToBlockTool : TypedTool {
    override val name = "goToBlock"
    override val description = "Navigate to specific coordinates"
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val (x, y, z) = args.coordsArg() ?: return ToolResult.failed("Invalid coordinates (need integer x, y, z)", ToolCodes.BAD_ARGS)
        val target = BlockPos(x, y, z)

        agent.client.player?.blockPosition()?.let { here ->
            agent.navigation.recentBlockHazardAbort(target, here)?.let { abort ->
                val ago = ((System.currentTimeMillis() - abort.atMs) / 1000).coerceAtLeast(1)
                val at = "(${abort.hazardPos.x}, ${abort.hazardPos.y}, ${abort.hazardPos.z})"
                return ToolResult.failed(
                    "Refused goToBlock($x, $y, $z): pathing to this spot was aborted ${ago}s ago " +
                        "(${abort.detail} at $at). Pick a different destination or move at least " +
                        "${HazardAbortGuard.DEFAULT_BLOCK_CLEARANCE} blocks around the hazard first.",
                    ToolCodes.REPEATED_FAILURE
                )
            }
        }

        val priorFails = agent.navigation.recentFailCount(target)
        if (priorFails >= 2) {
            return ToolResult.failed("You've already failed to reach ($x, $y, $z) $priorFails times recently; treat it as " +
                "unreachable from here (blocked by lava/water, walled off, or no valid path exists). Don't retry " +
                "this exact coordinate: pick a different spot, approach from another side, or clear/bridge a route first.",
                ToolCodes.REPEATED_FAILURE)
        }

        // baritone digs out the goal cell to stand in it, that would break chests or machines
        val machine = agent.client.level?.let { level -> level.getBlockEntity(target)?.let { idString(BuiltInRegistries.BLOCK.getKey(level.getBlockState(target).block)) } }
        if (machine != null) {
            val nav = agent.navigation.goToGetBlockOutcome(target)
            if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
                agent.client.player?.blockPosition()?.let { agent.navigation.recordBlockHazardAbort(target, it, nav.cause) }
            }
            return if (nav.result == PathResult.SUCCESS) ToolResult.ok("Next to the $machine at ($x, $y, $z) (walked up to it rather than into it, which would break it)")
            else agent.navigation.failureResult(nav.result, "the $machine at ($x, $y, $z)", nav.cause).withCurrentHint(agent)
        }

        val start = agent.client.player?.blockPosition()
        val verifyFirst = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
        val nav = agent.navigation.approachBlock(target, deferSuccess = verifyFirst)
        val result = nav.result
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val final = player.blockPosition()
        val dist = final.distManhattan(target)

        if (result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            agent.navigation.recordBlockHazardAbort(target, final, nav.cause)
        }

        return when (result) {
            PathResult.SUCCESS -> {
                val solid = agent.client.level?.getBlockState(target)?.let { !it.isAir && it.fluidState.isEmpty && !it.canBeReplaced() } ?: false
                val report = arrival(target, start ?: final, final, solid)
                arrivalUpdate(report, verifyFirst)?.let { agent.navigation.recordTargetResult(target, it) }
                report
            }
            PathResult.TIMEOUT -> ToolResult.failed("Timed out navigating to ($x, $y, $z), distance remaining: $dist", ToolCodes.TIMEOUT)
            PathResult.FAILED -> agent.navigation.failureResult(result, "($x, $y, $z)")
            PathResult.CANCELLED -> if (nav.cause?.kind == StopKind.HAZARD)
                agent.navigation.failureResult(result, "($x, $y, $z)", nav.cause).withCurrentHint(agent)
                else ToolResult.ofPath(result, "Navigation cancelled")
            PathResult.TOO_FAR -> ToolResult.ofPath(result, "Navigation cancelled")
            PathResult.NO_BARITONE -> if (dist <= 3) ToolResult.ok("Arrived at ($x, $y, $z)")
                else ToolResult.failed("Stopped near ($x, $y, $z), distance: $dist (no Baritone)", ToolCodes.NO_BARITONE)
        }
    }

    internal fun arrivalUpdate(report: ToolResult, deferred: Boolean): PathResult? = when {
        !report.succeeded -> PathResult.FAILED
        deferred -> PathResult.SUCCESS
        else -> null // Navigation already recorded success.
    }

    // baritone goes idle when it gives up which looks like SUCCESS, so check where we ended up
    internal fun arrival(target: BlockPos, start: BlockPos, final: BlockPos, targetSolid: Boolean): ToolResult {
        val dy = final.y - target.y
        if (abs(final.x - target.x) <= 1 && abs(final.z - target.z) <= 1 && dy in -1..1) return ToolResult.ok("Arrived at (${target.x}, ${target.y}, ${target.z})")
        val hint = if (targetSolid) " (${target.x}, ${target.y}, ${target.z}) is a solid block: to stand on it, go to (${target.x}, ${target.y + 1}, ${target.z})." else ""
        return ToolResult.failed("Did not reach (${target.x}, ${target.y}, ${target.z}): stopped at (${final.x}, ${final.y}, ${final.z}), " +
            "${final.distManhattan(target)} blocks away.$hint", if (final == start) ToolCodes.UNREACHABLE else ToolCodes.INCOMPLETE)
    }
}
