package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.DropPickup

class AutoCollectMode : Mode {
    override val name = "autoCollect"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.autoCollect
    override val exclusive = true

    override fun shouldTrigger(agent: Agent): Boolean {
        if (agent.isProcessing || agent.navigation.isPathing) return false
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        return world.entitiesForRendering().any {
            it is ItemEntity && !it.isRemoved && it.distanceToSqr(player) <= 25.0 && agent.worldReader.canSee(it) &&
                !agent.pickups.recentDump(it.blockPosition(), idString(it.item.itemId)) &&
                agent.pickups.canApproach(it.blockPosition()) && PickupRoutes.hasRoom(player, it.item)
        }
    }

    override suspend fun execute(agent: Agent) {
        DropPickup.sweep(agent, 5.0, automatic = true)
    }
}
