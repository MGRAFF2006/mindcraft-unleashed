package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.world.entity.LivingEntity
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object FleeTool : TypedTool {
    override val name = "flee"
    override val description = "Run from a nearby entity until separated by the requested distance. Resume your task once clear."
    override val parameters = listOf(
        ToolParameter("entityType", "string", "Entity type to flee from, like 'creeper', 'zombie', or a player name"),
        ToolParameter("distance", "integer", "Minimum separation in blocks (default 16)", required = false)
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val type = args.stringArg("entityType")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ToolResult.failed("No entity type provided", ToolCodes.BAD_ARGS)
        val distance = args.intArg("distance") ?: 16
        if (distance <= 0) return ToolResult.failed("Invalid flee distance", ToolCodes.BAD_ARGS)
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val level = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)

        // Recheck the nearest live match. A path can finish early, or a second mob can close in.
        val scanSq = maxOf(32, distance).toDouble() * maxOf(32, distance)
        fun nearest() = level.entitiesForRendering().asSequence()
            .filter { it !== player && !it.isRemoved && (it !is LivingEntity || it.isAlive && !it.isDeadOrDying) }
            .filter { player.distanceToSqr(it) <= scanSq && agent.worldReader.matchesEntity(it, type) }
            .minByOrNull { player.distanceToSqr(it) }
        fun separationUnverified(): Boolean {
            if (!agent.fairPlay) return false
            return level.entitiesForRendering().any {
                it !== player && !it.isRemoved && (it !is LivingEntity || it.isAlive && !it.isDeadOrDying) &&
                    player.distanceToSqr(it) < distance.toDouble() * distance &&
                    agent.worldReader.matchesForSafety(it, type) && !agent.worldReader.canSee(it)
            }
        }
        fun unavailable() = agent.client.player !== player || agent.client.level !== level || !player.isAlive
        val target = onMainThread {
            if (unavailable()) return@onMainThread null
            nearest()?.let { it to player.distanceToSqr(it) }
        }
        val interrupted = ToolResult.cancelled("Player or world changed while fleeing.")
        if (onMainThread { unavailable() }) return interrupted
        val uncertain = agent.fairPlay && (target == null || onMainThread { separationUnverified() })
        checkDistance(type, distance, target?.second, attempted = false, uncertain = uncertain)?.let { return it }
        agent.combat.flee(requireNotNull(target).first, distance)
        return onMainThread {
            if (unavailable()) interrupted
            else requireNotNull(checkDistance(type, distance, nearest()?.let { player.distanceToSqr(it) }, attempted = true,
                uncertain = agent.fairPlay && (!agent.worldReader.canSee(target.first) || separationUnverified())))
        }
    }

    internal fun checkDistance(type: String, distance: Int, nearestSq: Double?, attempted: Boolean, uncertain: Boolean = false): ToolResult? {
        val close = nearestSq != null && nearestSq < distance.toDouble() * distance
        if (!attempted && close) return null
        if (uncertain) return ToolResult.failed("Cannot verify separation by sight. Check for danger before resuming.",
            if (attempted) ToolCodes.INCOMPLETE else ToolCodes.NO_PROGRESS)
        if (attempted) {
            return if (close) ToolResult.failed("Still within $distance blocks of $type. Seek cover or change route.", ToolCodes.INCOMPLETE)
            else ToolResult.ok("No $type within $distance blocks now. Resume the task if safe.")
        }
        return ToolResult.failed("No $type within $distance blocks. No movement needed. Resume the task unless it approaches.",
            ToolCodes.NO_PROGRESS)
    }
}
