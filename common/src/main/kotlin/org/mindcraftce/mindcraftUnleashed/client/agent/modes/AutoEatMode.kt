package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.monster.Slime
import org.mindcraftce.mindcraftUnleashed.client.agent.assistsActive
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
        val local = agent.assistsActive()
        return world.entitiesForRendering().any { entity ->
            if (local && entity is Slime && entity.type == EntityType.SLIME && entity.size > 1)
                return@any entity.isAlive && entity.distanceToSqr(player) <= HOSTILE_CLEARANCE_SQ && player.hasLineOfSight(entity)
            if (entity !is Monster || !entity.isAlive || entity.isDeadOrDying) return@any false
            if (entity.distanceToSqr(player) > HOSTILE_CLEARANCE_SQ) return@any false
            val type = EntityType.getKey(entity.type).path
            Threats.threatens(Threats.Seen(type, entity.distanceTo(player).toDouble(), aggressive = entity.isAggressive || player.lastHurtByMob === entity))
        }
    }
}
