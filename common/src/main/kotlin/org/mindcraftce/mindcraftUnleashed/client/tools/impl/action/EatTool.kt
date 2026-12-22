package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.Items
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
        val player = agent.client.player ?: return "Not connected"
        val foodSlot = onMainThread { agent.inventoryOps.findFood() }
            ?: return onMainThread {
                val hunger = player.foodData.foodLevel
                when {
                    hunger >= 20 -> "Already full ($hunger/20). No food needed."
                    (0 until 36).any { player.inventory.getItem(it).`is`(Items.CHICKEN) } ->
                        "No food fit to eat now ($hunger/20). Smelt the raw chicken in inventory."
                    else -> "No food fit to eat now ($hunger/20). Gather fresh food. Auto-eat may have used the last piece."
                }
            }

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
