package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.Difficulty
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Monster
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class SelfDefenseMode : Mode {
    override val name = "selfDefense"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.selfDefense
    override val runsWhileBusy = true
    override val urgent = true
    override val exclusive = true
    override val survivalOnly = true
    override val cooldownMs = 500L

    @Volatile private var defending = false
    override val isEscaping: Boolean get() = defending

    private companion object {
        const val IDLE_NEAR_SQ = 64.0
        const val BUSY_MELEE_SQ = 20.25
        const val HURT_RANGE_SQ = 256.0
        const val IGNORE_COOLDOWN_MS = 2_500L
        const val HURT_LATCH_MS = 2_000L
        val SHIELD: Identifier = Identifier.parse("shield")
        val COMBAT_ACTIONS = setOf("huntEntity", "flee", "kite")
        val SAFE_SPOTS = listOf("shelter", "bed", "home")
        const val SAFE_SPOT_RANGE_SQ = 64.0 * 64.0
    }

    private var lastHealth = -1f
    private var hurtUntilMs = 0L
    @Volatile private var ignoreUntilMs = 0L

    override fun reset() {
        defending = false
        lastHealth = -1f
        hurtUntilMs = 0L
        ignoreUntilMs = 0L
    }

    override fun isUrgentCondition(agent: Agent): Boolean = checkTrigger(agent, urgentOnly = true)

    override fun shouldTrigger(agent: Agent): Boolean = checkTrigger(agent, urgentOnly = false)

    private fun checkTrigger(agent: Agent, urgentOnly: Boolean): Boolean {
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        if (world.difficulty == Difficulty.PEACEFUL) return false
        if (player.isDeadOrDying || player.health <= 0f) return false
        if (agent.sheltered || agent.actionManager.currentAction in COMBAT_ACTIONS) return false
        val now = System.currentTimeMillis()
        if (lastHealth >= 0f && player.health < lastHealth - 0.01f) hurtUntilMs = now + HURT_LATCH_MS
        lastHealth = player.health
        if (now < ignoreUntilMs) return false
        val tookDamage = now < hurtUntilMs

        val nearestSq = world.entitiesForRendering()
            .asSequence()
            .filterIsInstance<Monster>()
            .filter { it.isAlive && !it.isDeadOrDying }
            .filter { mob ->
                val type = EntityType.getKey(mob.type).path
                val aggressive = mob.isAggressive || player.lastHurtByMob === mob
                Threats.threatens(Threats.Seen(type, mob.distanceTo(player).toDouble(), aggressive = aggressive))
            }
            .minOfOrNull { it.distanceToSqr(player) } ?: return false

        if (urgentOnly) {
            return nearestSq <= BUSY_MELEE_SQ || (tookDamage && nearestSq <= HURT_RANGE_SQ)
        }
        return if (!agent.actionManager.isBusy) nearestSq <= IDLE_NEAR_SQ
        else nearestSq <= BUSY_MELEE_SQ || (tookDamage && nearestSq <= HURT_RANGE_SQ)
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val world = agent.client.level ?: return

        val snap = onMainThread { scanThreats(agent, player, world) }
        if (snap.response == Threats.Response.Ignore) {
            ignoreUntilMs = System.currentTimeMillis() + IGNORE_COOLDOWN_MS
            return
        }

        defending = true
        try {
            if (agent.actionManager.isBusy && agent.actionManager.currentAction !in COMBAT_ACTIONS) {
                agent.navigation.stop(StopCause(StopKind.HAZARD, "interrupted by nearby hostile"))
                agent.actionManager.interrupt()
            }

            coroutineScope {
                val reaction = launch {
                    when (val response = snap.response) {
                        is Threats.Response.Fight -> {
                            val outcome = agent.combat.attackUntilDead(snap.mobs[response.target], allowRetreat = true)
                            if (outcome.startsWith("Retreating:")) {
                                val after = onMainThread { scanThreats(agent, player, world) }
                                val reason = outcome.removePrefix("Retreating:").trim()
                                if (after.mobs.isNotEmpty()) executeFlee(agent, after.mobs, after.seen, reason)
                            }
                        }
                        is Threats.Response.Flee -> {
                            executeFlee(agent, snap.mobs, snap.seen, response.reason)
                        }
                        Threats.Response.Ignore -> {}
                    }
                }
                // yield to any combat action the task started so keys don't conflict
                while (reaction.isActive) {
                    if (agent.actionManager.currentAction in COMBAT_ACTIONS) {
                        reaction.cancel()
                        break
                    }
                    delay(100)
                }
            }
        } finally {
            defending = false
        }
    }

    private suspend fun executeFlee(agent: Agent, mobs: List<Monster>, seen: List<Threats.Seen>, reason: String) {
        val player = agent.client.player ?: return
        val nearestType = seen.minByOrNull { it.distance }?.type ?: "hostile"
        BrainEventBus.emit("flee", mapOf("from" to nearestType, "reason" to reason))
        val (detail, here, fleeVec) = onMainThread {
            val summary = "HP ${player.health.toInt()}/${player.maxHealth.toInt()}, armor ${player.armorValue}, " +
                "food ${player.foodData.foodLevel}/20, weaponScore ${agent.inventoryOps.bestWeaponScore()}, " +
                "threats: ${seen.joinToString { "${if (it.baby) "baby " else ""}${it.type} (${it.distance.toInt()}m)" }}"
            val vec = Threats.fleeVector(mobs.map { (it.x - player.x) to (it.z - player.z) })
            Triple(summary, player.blockPosition(), vec)
        }
        agent.onCombatAlert(reason = reason, detail = detail)
        val spot = safeSpot(agent, here, fleeVec)
        if (spot != null) {
            agent.navigation.goTo(spot, 12_000)
        } else {
            val fleeResult = agent.combat.fleeFrom(mobs, 16)
            val stillInDanger = onMainThread {
                !player.isDeadOrDying && mobs.any { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= 6.0f }
            }
            if (stillInDanger || fleeResult.startsWith("Could not flee")) {
                agent.combat.pillarEscape(seen)
            }
        }

        val safeToHeal = onMainThread {
            val clear = mobs.none { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= 6.0f }
            !player.isDeadOrDying && FoodPolicy.shouldEat(
                player.foodData.foodLevel,
                player.health,
                player.maxHealth,
                hostileClose = !clear,
                hasGoldenApple = agent.inventoryOps.hasGoldenApple(),
            )
        }
        if (safeToHeal) {
            agent.inventoryOps.eatUntilSafe(maxBites = 3) {
                mobs.any { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= 5.0f }
            }
        }
    }

    private data class ThreatScan(
        val mobs: List<Monster>,
        val seen: List<Threats.Seen>,
        val response: Threats.Response,
    )

    private fun scanThreats(
        agent: Agent,
        player: LocalPlayer,
        world: ClientLevel,
    ): ThreatScan {
        val near = world.entitiesForRendering().filterIsInstance<Monster>()
            .filter { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= Threats.RANGED_RADIUS }
        val seen = near.map { m ->
            Threats.Seen(
                type = EntityType.getKey(m.type).path,
                distance = m.distanceTo(player).toDouble(),
                fusing = m is Creeper && (m.swellDir > 0 || m.getSwelling(1f) > 0f),
                aggressive = m.isAggressive || player.lastHurtByMob === m,
                baby = m.isBaby,
            )
        }
        val weaponScore = agent.inventoryOps.bestWeaponScore()
        val hasShield = player.getItemBySlot(EquipmentSlot.OFFHAND).let { !it.isEmpty && it.itemId == SHIELD }
        val response = Threats.assess(
            seen = seen,
            health = player.health,
            armed = weaponScore >= 200,
            weaponScore = weaponScore,
            armor = player.armorValue,
            hasShield = hasShield,
        )
        return ThreatScan(near, seen, response)
    }

    private fun safeSpot(agent: Agent, here: BlockPos, fleeVec: Pair<Double, Double>?): BlockPos? =
        SAFE_SPOTS.mapNotNull { agent.memoryBank.recall(it) }
            .filter { pos ->
                val distSq = pos.distSqr(here)
                if (distSq < 16.0 || distSq > SAFE_SPOT_RANGE_SQ) return@filter false
                if (fleeVec == null) true
                else Threats.safeSpotAligned((pos.x - here.x).toDouble(), (pos.z - here.z).toDouble(), fleeVec.first, fleeVec.second)
            }
            .minByOrNull { it.distSqr(here) }
}
