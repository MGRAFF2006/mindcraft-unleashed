package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object EatTool : Tool {
    override val name = "eat"
    override val description = "Eat food from your inventory"
    override val parameters = emptyList<ToolParameter>()
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val foodSlot = agent.inventoryOps.findFood()
            ?: return "No food fit to eat now (raw chicken and rotten flesh only when starving; " +
                "pufferfish, spider eyes and poisonous potatoes never). Cook raw meat in a furnace first."
        val player = agent.client.player ?: return "Not connected"

        val foodName = onMainThread {
            BuiltInRegistries.ITEM.getKey(player.inventory.getItem(foodSlot).item).path
        }
        val hungerBefore = onMainThread { player.foodData.foodLevel }
        agent.inventoryOps.eatOnce()
        val hungerAfter = onMainThread { player.foodData.foodLevel }
        val hungerGain = hungerAfter - hungerBefore

        return if (hungerGain > 0) "Ate $foodName (+$hungerGain hunger, now $hungerAfter/20)"
        else "Ate $foodName (hunger unchanged at $hungerAfter/20)"
    }
}
