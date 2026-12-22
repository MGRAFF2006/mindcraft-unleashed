package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool

// Verify explicit final inventory totals only. "One more" and compound tasks can
// involve consumption or delivery and cannot be inferred from the current bag.
internal data class CollectionTotal(val item: Identifier, val count: Int) {
    fun shortfall(held: Int): String? {
        if (held >= count) return null
        val name = idString(item)
        return "Task incomplete. Holding $held/$count $name. Use obtain(item=\"$name\", count=$count) or report the blocker."
    }
}

private val totalRequest = Regex(
    """(?:obtain|collect|gather|acquire) ([1-9][0-9]*) ((?:minecraft:)?[a-z0-9_]+) total(?: for (?:the |an? )?[a-z_]+(?: [a-z_]+)?)?[.!]?"""
)

internal fun collectionTotal(objective: String): CollectionTotal? {
    val match = totalRequest.matchEntire(objective.trim().lowercase()) ?: return null
    val count = match.groupValues[1].toIntOrNull() ?: return null
    return CollectionTotal(Identifier.parse(match.groupValues[2]), count)
}

object TaskDoneTool : Tool, ToolSpec by TaskToolContracts.TASK_DONE {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val summary = args.stringArg("summary")?.takeIf { it.isNotBlank() }
        val directive = agent.taskLoop.turnDirective
        val target = directive?.objective?.let(::collectionTotal)
        if (target != null) {
            val generation = agent.brain.currentGeneration()
            val shortfall = onMainThread {
                if (agent.activeSurvivalHelper() && BuiltInRegistries.ITEM.containsKey(target.item))
                    target.shortfall(agent.inventoryOps.countItem(target.item))
                else null
            }
            if (generation != agent.brain.currentGeneration() || agent.currentDirective !== directive ||
                agent.taskLoop.stopRequested || agent.disconnected) return "Task changed during the inventory check."
            if (shortfall != null) return shortfall
        }
        agent.signalTaskComplete(summary)
        return "Objective marked done. Control returns to the Brain." + (summary?.let { " ($it)" } ?: "")
    }
}

object TaskBlockedTool : Tool, ToolSpec by TaskToolContracts.TASK_BLOCKED {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val reason = args.stringArg("reason")?.takeIf { it.isNotBlank() }
            ?: return "taskBlocked needs a 'reason'"
        agent.signalTaskBlocked(reason)
        return "Reported blocker. Control returns to the Brain to re-plan."
    }
}
