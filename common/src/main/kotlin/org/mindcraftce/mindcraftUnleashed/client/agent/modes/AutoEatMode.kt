package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.Mob
import org.mindcraftce.mindcraftUnleashed.client.agent.localDefense
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class AutoEatMode : Mode {
    override val name = "autoEat"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.autoEat
    override val runsWhileBusy = true
    override val exclusive = true
    override val survivalOnly = true
    override val cooldownMs = 2_500L

    private companion object {
        const val HOSTILE_CLEARANCE_SQ = 25.0
        const val MAX_BITES = 3
    }

    override fun shouldTrigger(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        if (player.isDeadOrDying || player.health <= 0f || !agent.inventoryOps.canStartMeal()) return false
        val hostileClose = hasCloseHostile(agent)
        val hasGapple = agent.inventoryOps.hasGoldenApple()
        if (!FoodPolicy.shouldEat(player.foodData.foodLevel, player.health, player.maxHealth, hostileClose, hasGapple)) {
            return false
        }
        return agent.inventoryOps.findFood() != null
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        agent.inventoryOps.eatUntilSafe(maxBites = MAX_BITES) {
            val criticalGapple = player.health <= FoodPolicy.CRITICAL_HEALTH && agent.inventoryOps.hasGoldenApple()
            !criticalGapple && hasCloseHostile(agent)
        }
    }

    private fun hasCloseHostile(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        val local = agent.localDefense()
        return world.entitiesForRendering().any { entity ->
            if (entity !is Mob || entity.distanceToSqr(player) > HOSTILE_CLEARANCE_SQ ||
                !defenseCandidate(entity, player, local)) return@any false
            val id = EntityType.getKey(entity.type)
            val type = if (local && id.namespace != "minecraft") id.toString() else id.path
            Threats.threatens(Threats.Seen(type, entity.distanceTo(player).toDouble(), aggressive = entity.isAggressive || player.lastHurtByMob === entity))
        }
    }
}
