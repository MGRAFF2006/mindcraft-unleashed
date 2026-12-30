package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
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

    override suspend fun perform(agent: Agent, args: Map<String, Any?>) = approach(agent, args, null)

    internal suspend fun approach(agent: Agent, args: Map<String, Any?>, recoveryReady: (() -> Boolean)?): ToolResult {
        val (x, y, z) = args.coordsArg() ?: return ToolResult.failed("Invalid coordinates (need integer x, y, z)", ToolCodes.BAD_ARGS)
        val target = BlockPos(x, y, z)
        onMainThread { agent.deathWatcher.guardReturn(target) }?.let {
            return ToolResult.blocked(it, it, ToolCodes.BLOCKED)
        }

        agent.client.player?.blockPosition()?.let { here ->
            agent.navigation.recentBlockHazardAbort(target, here)?.let { abort ->
                val ago = ((System.currentTimeMillis() - abort.atMs) / 1000).coerceAtLeast(1)
                return ToolResult.failed(
                    "Refused goToBlock($x, $y, $z): pathing to this spot was aborted ${ago}s ago " +
                        "(${abort.description(agent.fairPlay)}). Pick a different destination or move at least " +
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

        // Baritone can dig out the goal cell. Approach remembered, unseen destinations from
        // beside them without using a hidden machine's identity to pick a path or report.
        val (seen, machine) = onMainThread {
            if (!agent.worldReader.canSee(target)) return@onMainThread false to null
            true to agent.client.level?.let { level ->
                level.getBlockEntity(target)?.let { idString(BuiltInRegistries.BLOCK.getKey(level.getBlockState(target).block)) }
            }
        }
        val recovery = recoveryReady != null
        if (!recovery && machine != null) {
            val nav = agent.navigation.goToGetBlockOutcome(target)
            if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
                agent.client.player?.blockPosition()?.let { agent.navigation.recordBlockHazardAbort(target, it, nav.cause) }
            }
            return if (nav.result == PathResult.SUCCESS) ToolResult.ok("Next to the $machine at ($x, $y, $z) (walked up to it rather than into it, which would break it)")
            else agent.navigation.failureResult(nav.result, "the $machine at ($x, $y, $z)", nav.cause).withCurrentHint(agent)
        }

        val original = agent.client.player
        val directive = agent.currentDirective
        val goal = agent.goalManager.getActiveGoal()
        val start = original?.blockPosition()
        val verifyFirst = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
        val nav = if (recoveryReady != null) agent.navigation.finishApproach(target, 3, 120_000L, recoveryReady)
            else if (seen) agent.navigation.approachBlock(target, deferSuccess = verifyFirst)
            else agent.navigation.goNearOutcome(target, 1)
        val result = nav.result
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        var final = player.blockPosition()
        if (recovery && result == PathResult.SUCCESS && final.distSqr(target) <= 16.0)
            return ToolResult.ok("Approached the drop site. Verify pickups before resuming.")
        if (!recovery && seen && verifyFirst && priorFails == 0 && result == PathResult.SUCCESS && player === original &&
            directive != null && goal != null && !arrival(target, start ?: final, final, false).succeeded) {
            val context = currentCoroutineContext()
            val level = agent.client.level
            fun current() = context.isActive && player === agent.client.player && level === agent.client.level &&
                agent.currentDirective === directive && agent.goalManager.getActiveGoal() === goal &&
                agent.activeSurvivalHelper() && agent.config.behavior.fastMacros && !agent.modeRunner.isRunning &&
                !agent.assists.paused(SurvivalAssists.Feature.DETOUR) && agent.client.currentScreen() == null &&
                player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty &&
                player.onGround() && !player.isInWater && !player.isOnFire && player.health >= 14 &&
                !agent.navigation.isPathing && agent.navigation.recentBlockHazardAbort(target, final) == null
            val alternate = onMainThread {
                if (level == null || !current() || player.blockPosition() != final ||
                    level.entitiesForRendering().any { it.isAlive && it.type.category == MobCategory.MONSTER &&
                        it.distanceToSqr(player) <= 144.0 }) return@onMainThread null
                landing(final, target) { pos ->
                    if (!level.isLoaded(pos) || agent.navigation.recentFailCount(pos) != 0 ||
                        agent.navigation.recentBlockHazardAbort(pos, final) != null) return@landing false
                    val floor = pos.below()
                    val state = level.getBlockState(floor)
                    level.isEmptyBlock(pos) && level.isEmptyBlock(pos.above()) &&
                        state.fluidState.isEmpty && !state.hasBlockEntity() && state.block != Blocks.MAGMA_BLOCK &&
                        state.isCollisionShapeFullBlock(level, floor)
                }
            }
            if (alternate != null) {
                val retry = agent.navigation.finishApproach(alternate) { current() && player.blockPosition() == final }
                if (retry.result == PathResult.CANCELLED || agent.client.player !== player || agent.client.level !== level) {
                    if (retry.cause?.kind == StopKind.HAZARD)
                        agent.navigation.recordBlockHazardAbort(target, player.blockPosition(), retry.cause)
                    return ToolResult.cancelled("Alternate approach interrupted. Reassess the route.")
                }
                final = player.blockPosition()
                BrainEventBus.emit("alternate_approach", mapOf("target" to target.toShortString(), "end" to final.toShortString()))
            }
        }
        val dist = final.distManhattan(target)

        if (result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            agent.navigation.recordBlockHazardAbort(target, final, nav.cause)
        }

        return when (result) {
            PathResult.SUCCESS -> {
                val solid = onMainThread {
                    agent.worldReader.canSee(target) && agent.client.level?.getBlockState(target)?.let {
                        !it.isAir && it.fluidState.isEmpty && !it.canBeReplaced()
                    } == true
                }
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

    // Only try a different standing cell within normal arrival tolerance. Require the entire
    // short, level corridor to be clear, including the corner of a diagonal approach.
    internal fun landing(from: BlockPos, goal: BlockPos, safe: (BlockPos) -> Boolean): BlockPos? {
        if (abs(from.y - goal.y) > 1 || from.distManhattan(goal) !in 2..6 ||
            arrival(goal, from, from, false).succeeded) return null
        return (-1..1).flatMap { x -> (-1..1).map { z -> BlockPos(goal.x + x, from.y, goal.z + z) } }
            .filter { it != goal && it.distManhattan(from) < goal.distManhattan(from) }
            .sortedBy { it.distManhattan(from) }
            .firstOrNull { end -> BlockPos.betweenClosed(from, end).all { safe(it.immutable()) } }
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
