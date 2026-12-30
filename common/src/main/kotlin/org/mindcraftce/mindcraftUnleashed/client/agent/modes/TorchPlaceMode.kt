package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists

// Private helper sessions light the trail on the main tick, including between mining swings.
class TorchPlaceMode : Mode {
    override val name = "torchPlace"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.torchPlace

    override fun shouldTrigger(agent: Agent): Boolean {
        if (agent.privateAssists()) return false
        val player = agent.client.player ?: return false
        val lightLevel = agent.worldReader.getLightLevel(player.blockPosition())
        return lightLevel < 7 && agent.inventoryOps.countItem(Identifier.parse("torch")) > 0
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val torchId = Identifier.parse("torch")
        agent.inventoryOps.equip(torchId)
        agent.blockInteraction.placeBlock(player.blockPosition())
    }
}
