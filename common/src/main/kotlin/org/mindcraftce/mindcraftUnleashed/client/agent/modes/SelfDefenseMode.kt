package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.Difficulty
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Monster
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import kotlin.math.abs

// Wait for the old movement's cleanup before handing the keys to the emergency sprint.
internal suspend fun retreatUntilCreeper(
    danger: suspend () -> Boolean,
    stopNavigation: suspend () -> Unit,
    retreat: suspend () -> Unit,
): Boolean = coroutineScope {
    if (!danger()) {
        val route = launch { retreat() }
        while (route.isActive) {
            delay(50)
            if (danger()) {
                route.cancelAndJoin()
                stopNavigation()
                return@coroutineScope true
            }
        }
        return@coroutineScope false
    }
    // A lower priority mode can leave Baritone running even before this retreat starts.
    stopNavigation()
    true
}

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

        val context = currentCoroutineContext()
        val snap = onMainThread {
            if (!context.isActive || !isEnabled(agent.config.behavior) || agent.sheltered ||
                agent.client.level !== world || agent.client.player !== player ||
                agent.actionManager.currentAction in COMBAT_ACTIONS) return@onMainThread null
            val scan = scanThreats(agent, player, world)
            if (scan.response is Threats.Response.Flee && counterUnarmed(agent, player, world, scan)) null else scan
        } ?: return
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

    // One stationary swing per mode check. Let the zombie close, never chase it or turn
    // this exception into a general attack. Every check starts with a fresh threat scan.
    private fun counterUnarmed(agent: Agent, player: LocalPlayer, world: ClientLevel, scan: ThreatScan): Boolean {
        if (!Threats.canCounterUnarmed(scan.seen, player.health, player.foodData.foodLevel, world.difficulty == Difficulty.HARD))
            return false
        if (!agent.config.behavior.fastMacros || !agent.activeSurvivalHelper() ||
            agent.actionManager.currentAction != null || agent.navigation.isPathing ||
            agent.client.currentScreen() != null || player.containerMenu !== player.inventoryMenu ||
            !player.inventoryMenu.carried.isEmpty || player.isUsingItem || player.isSleeping) return false
        val keys = agent.client.options
        if (listOf(keys.keyUse, keys.keyAttack, keys.keyUp, keys.keyDown, keys.keyLeft, keys.keyRight, keys.keyJump)
                .any { it.isDown }) return false
        val target = scan.mobs.single()
        if (target.type != EntityType.ZOMBIE || target.isOnFire || !target.mainHandItem.isEmpty ||
            !target.offhandItem.isEmpty || EquipGearMode.ARMOR_SUFFIX.keys.any { !target.getItemBySlot(it).isEmpty } ||
            abs(target.y - player.y) > 1.0 || !player.hasLineOfSight(target)) return false
        if (world.difficulty == Difficulty.PEACEFUL || !player.onGround() || player.isInWater ||
            player.isOnFire || player.isInLava || Hazards.unsafeAhead(
                world, player.x, player.blockPosition().y, player.z, player.x - target.x, player.z - target.z
            )) return false
        // Some hostiles (e.g. slimes) aren't Monster subclasses. Also keep bystanders out of the swing.
        val others = world.getEntitiesOfClass(LivingEntity::class.java, player.boundingBox.inflate(Threats.RANGED_RADIUS)) {
            it !== player && it !== target && it.isAlive &&
                (it.type.category == MobCategory.MONSTER || it.distanceToSqr(player) <= 16.0)
        }
        if (others.isNotEmpty()) return false
        if (player.getAttackStrengthScale(0.5f) >= 1f && agent.combat.strike(target))
            BrainEventBus.emit("counterattack", mapOf("target" to "zombie"))
        return true
    }

    private suspend fun executeFlee(agent: Agent, mobs: List<Monster>, seen: List<Threats.Seen>, reason: String) {
        val player = agent.client.player ?: return
        val nearestType = seen.minByOrNull { it.distance }?.type ?: "hostile"
        BrainEventBus.emit("flee", mapOf("from" to nearestType, "reason" to reason))
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        val (here, fleeVec) = onMainThread {
            if (!context.isActive || player !== agent.client.player || !player.isAlive) return@onMainThread null
            val summary = "HP ${player.health.toInt()}/${player.maxHealth.toInt()}, armor ${player.armorValue}, " +
                "food ${player.foodData.foodLevel}/20, weaponScore ${agent.inventoryOps.bestWeaponScore()}, " +
                "threats: ${seen.joinToString { "${if (it.baby) "baby " else ""}${it.type} (${it.distance.toInt()}m)" }}"
            val vec = Threats.fleeVector(mobs.map { (it.x - player.x) to (it.z - player.z) })
            if (generation == agent.brain.currentGeneration()) agent.onCombatAlert(reason, summary)
            player.blockPosition() to vec
        } ?: return
        val spot = safeSpot(agent, here, fleeVec)
        fun ownsRetreat() = context.isActive && agent.client.player === player && player.isAlive &&
            agent.brain.currentGeneration() == generation && agent.inventoryOps.privateSurvivalHelper() &&
            agent.actionManager.currentAction !in COMBAT_ACTIONS && !agent.disconnected
        // The inference budget can pause the model without pausing reactive defense.
        fun current() = ownsRetreat() && isEnabled(agent.config.behavior) &&
            !agent.client.isPaused && !BrainEventBus.isPaused.get() && agent.client.currentScreen() == null

        if (!onMainThread { agent.inventoryOps.privateSurvivalHelper() }) {
            followRetreat(agent, player, spot, mobs, seen)
            return
        }

        // A new creeper can cross a long route before selfDefense gets another mode tick.
        var started = false
        val interrupted = retreatUntilCreeper(
            danger = { onMainThread { !current() || agent.combat.closeCreeper(player) != null } },
            stopNavigation = {
                onMainThread {
                    if (current() || (started && spot != null && ownsRetreat()))
                        agent.navigation.stop(StopCause(StopKind.HAZARD, "retreat interrupted"))
                }
            },
            retreat = {
                started = true
                followRetreat(agent, player, spot, mobs, seen)
            },
        )
        if (interrupted) agent.combat.evadeCreeper(player, ::current)
    }

    private suspend fun followRetreat(
        agent: Agent, player: LocalPlayer, spot: BlockPos?, mobs: List<Monster>, seen: List<Threats.Seen>,
    ) {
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
