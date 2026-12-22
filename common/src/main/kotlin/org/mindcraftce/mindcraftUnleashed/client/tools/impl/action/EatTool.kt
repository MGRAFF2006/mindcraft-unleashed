package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.world.item.Items
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

object EatTool : TypedTool {
    override val name = "eat"
    override val description = "Eat food from your inventory"
    override val parameters = emptyList<ToolParameter>()
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        if (!onMainThread { agent.inventoryOps.canStartMeal() }) {
            val reason = "Hands or menu busy. Wait for the current interaction to finish and recheck hunger before retrying."
            return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        }
        val before = onMainThread {
            val slot = agent.inventoryOps.findFood() ?: return@onMainThread null
            val item = player.inventory.getItem(slot).itemId
            Triple(item, InventorySnapshot.take(player).getOrDefault(item, 0), player.foodData.foodLevel)
        } ?: return onMainThread {
            noFood(player.foodData.foodLevel, (0 until 36).any { player.inventory.getItem(it).`is`(Items.CHICKEN) })
        }

        val (item, count, hunger) = before
        val finished = agent.inventoryOps.eatOnce()
        return onMainThread {
            if (agent.client.player !== player || !player.isAlive) ToolResult.cancelled("Player changed while eating.")
            else outcome(item.path, hunger, player.foodData.foodLevel, finished,
                InventorySnapshot.take(player).getOrDefault(item, 0) < count)
        }
    }

    internal fun noFood(hunger: Int, chicken: Boolean): ToolResult {
        if (hunger >= 20) return ToolResult.failed("Already full ($hunger/20). No food needed.", ToolCodes.NO_PROGRESS)
        val next = if (chicken) "Smelt the raw chicken in inventory."
            else "Gather fresh food. Auto-eat may have used the last piece."
        return ToolResult.failed("No food fit to eat now ($hunger/20). $next", ToolCodes.MISSING_ITEM)
    }

    internal fun outcome(item: String, before: Int, after: Int, finished: Boolean, consumed: Boolean): ToolResult {
        // A golden apple can be consumed at full hunger.
        if (!finished || (after <= before && !consumed))
            return ToolResult.failed("Could not verify eating $item ($after/20). Check inventory.", ToolCodes.NO_PROGRESS)
        return ToolResult.ok("Ate $item (hunger $before/20 to $after/20)")
    }
}
