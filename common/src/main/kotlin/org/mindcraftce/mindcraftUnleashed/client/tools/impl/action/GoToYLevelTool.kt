package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.ExpeditionPrep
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
            val hint = onMainThread {
                val world = agent.client.level ?: return@onMainThread null
                if (player !== agent.client.player || !player.isAlive) return@onMainThread null
                fun clear(p: BlockPos) = agent.navigation.recentYHazardAbort(y, p) == null &&
                    agent.navigation.recentBlockHazardAbort(p, startPos) == null &&
                    agent.navigation.recentFailCount(p) == 0
                fun move(p: BlockPos) = "goToBlock(x=${p.x},y=${p.y},z=${p.z})"
                Hazards.detour(player.blockPosition(),
                    passable = { world.hasChunkAt(it) && world.isEmptyBlock(it) },
                    holds = { world.hasChunkAt(it) && world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
                    isHazard = { Hazards.isBurnHazard(world, it) }, clear = ::clear
                )?.let { return@onMainThread "If safe, try ${move(it)} once, then reassess." }

                if (!agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros ||
                    !agent.config.behavior.baritoneAllowBreak || player.blockPosition() != startPos) return@onMainThread null
                if (agent.fairPlay) return@onMainThread "Look for a visible side passage or dig a short test tunnel away from the obstruction."
                // The worker can choose a separate horizontal dig. Never clear the abort or auto-retry.
                tunnelExit(startPos, abort.hazardPos, ::clear) { feet ->
                    BlockPos.betweenClosed(feet.offset(-1, -1, -1), feet.offset(1, 2, 1)).none {
                        !world.hasChunkAt(it) || !world.getFluidState(it).isEmpty || Hazards.isBurnHazard(world, it) ||
                            world.getBlockState(it).block is FallingBlock || world.getBlockEntity(it) != null
                    } && world.getBlockState(feet.below()).isFaceSturdy(world, feet.below(), Direction.UP) &&
                        listOf(feet, feet.above()).all { p ->
                            val state = world.getBlockState(p)
                            state.isAir || state.block in rock && !agent.blockInteraction.isOwnBlock(p)
                        }
                }?.let { "Possible tunnel through stone. If safe, try ${move(it)} once, then reassess." }
            } ?: "No clear walking detour found. Change route or report taskBlocked."
            return ToolResult.failed(
                "Refused goToYLevel($y): moving toward Y=${abort.targetY} from here was aborted ${ago}s ago " +
                    "(${abort.detail} at $at). Move at least ${HazardAbortGuard.DEFAULT_Y_CLEARANCE} blocks " +
                    "away horizontally first. $hint",
                ToolCodes.REPEATED_FAILURE
            )
        }

        if (y < startY - ARRIVAL_SLACK) {
            onMainThread { ExpeditionPrep.checkDescent(agent, y) }?.let { return it }
            MiningRequirements.preparePickaxe(agent)
        }
        val climb = onMainThread {
            if (!agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros ||
                player !== agent.client.player || player.blockPosition() != startPos) return@onMainThread null
            val level = agent.client.level ?: return@onMainThread null
            agent.navigation.hazardAborts.climbTarget(agent.currentDimension(), startPos, y, System.currentTimeMillis())
                ?.takeIf { target ->
                    agent.navigation.recentBlockHazardAbort(target, startPos) == null &&
                        agent.navigation.recentFailCount(target) == 0 &&
                        BlockPos.betweenClosed(target.offset(-1, -1, -1), target.offset(1, 2, 1)).none {
                            !level.hasChunkAt(it) || level.getBlockEntity(it) != null ||
                                agent.blockInteraction.isOwnBlock(it) || Hazards.isBurnHazard(level, it)
                        }
                }
        }
        val nav = if (climb != null) agent.navigation.goNearOutcome(climb, ARRIVAL_SLACK)
            else agent.navigation.goToYLevelOutcome(y)
        val finalPos = (agent.client.player ?: player).blockPosition()
        if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            agent.navigation.recordYHazardAbort(y, startY, finalPos, nav.cause)
            val hazard = nav.cause.pos
            if (hazard != null && y > startY && "lava" in nav.cause.detail) {
                agent.navigation.hazardAborts.rememberClimb(agent.currentDimension(), y, hazard, nav.cause.atMs)
            }
        }
        return outcome(nav.result, y, startY, finalPos.y, nav.cause).withCurrentHint(agent)
    }

    private val rock by lazy { setOf(Blocks.STONE, Blocks.DEEPSLATE, Blocks.GRANITE, Blocks.TUFF,
        Blocks.ANDESITE, Blocks.DIORITE) }

    internal fun tunnelExit(
        start: BlockPos, hazard: BlockPos, clear: (BlockPos) -> Boolean, diggable: (BlockPos) -> Boolean
    ): BlockPos? {
        val distance = HazardAbortGuard.DEFAULT_Y_CLEARANCE + 4
        return Direction.Plane.HORIZONTAL.map { start.relative(it, distance) }
            .sortedByDescending { it.distSqr(hazard) }.firstOrNull { end ->
                if (!clear(end)) return@firstOrNull false
                val dx = (end.x - start.x) / distance
                val dz = (end.z - start.z) / distance
                (1..distance).all { diggable(start.offset(it * dx, 0, it * dz)) }
            }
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
