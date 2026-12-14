package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent

class AutoCollectMode : Mode {
    override val name = "autoCollect"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.autoCollect
    override val exclusive = true

    override fun shouldTrigger(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        return world.entitiesForRendering().any {
            it is ItemEntity && it.distanceToSqr(player) <= 25.0
        }
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val world = agent.client.level ?: return

        val nearestItem = world.entitiesForRendering()
            .filterIsInstance<ItemEntity>()
            .filter { it.distanceToSqr(player) <= 25.0 }
            .minByOrNull { it.distanceToSqr(player) } ?: return

        agent.navigation.goTo(nearestItem.blockPosition())
    }
}
