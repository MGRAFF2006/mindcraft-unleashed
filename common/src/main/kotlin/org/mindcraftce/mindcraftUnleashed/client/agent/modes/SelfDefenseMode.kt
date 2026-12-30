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
import net.minecraft.world.phys.Vec3
import net.minecraft.world.Difficulty
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.CrossbowItem
import net.minecraft.world.item.Items
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.monster.Slime
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.agent.assistsActive
import org.mindcraftce.mindcraftUnleashed.client.agent.localDefense
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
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

internal fun defenseCandidate(mob: Mob, player: LocalPlayer, local: Boolean): Boolean {
    if (!mob.isAlive || mob.isDeadOrDying) return false
    if (!local) return mob is Monster
    if (mob !is Monster && mob.type.category != MobCategory.MONSTER) return false
    if (mob is Slime && mob.type == EntityType.SLIME && mob.isTiny) return false
    if (mob.type == EntityType.SPIDER && !mob.isAggressive && player.lastHurtByMob !== mob) return false
    return (mob is Creeper && (mob.swellDir > 0 || mob.getSwelling(1f) > 0f)) || player.hasLineOfSight(mob)
}

// Never delay escape for a crowd, melee contact, splash damage or a critical wound.
internal fun blockBeforeRetreat(seen: List<Threats.Seen>, health: Float): Boolean {
    val threat = seen.singleOrNull() ?: return false
    return health > 6f && threat.distance > 4.5 && threat.distance <= Threats.RANGED_RADIUS &&
        threat.type in setOf("skeleton", "stray", "bogged", "pillager")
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

        val local = agent.localDefense()
        if (agent.privateAssists() && (BrainEventBus.isPaused.get() || agent.client.isPaused)) return false
        val nearestSq = world.entitiesForRendering()
            .asSequence()
            .filterIsInstance<Mob>()
            .filter { it.distanceToSqr(player) <= HURT_RANGE_SQ && defenseCandidate(it, player, local) }
            .filter { mob ->
                val id = EntityType.getKey(mob.type)
                val type = if (local && id.namespace != "minecraft") id.toString() else id.path
                val aggressive = mob.isAggressive || player.lastHurtByMob === mob
                Threats.threatens(Threats.Seen(type, mob.distanceTo(player).toDouble(), aggressive = aggressive))
            }
            .minOfOrNull { it.distanceToSqr(player) } ?: return false

        val urgent = nearestSq <= BUSY_MELEE_SQ || (tookDamage && nearestSq <= HURT_RANGE_SQ)
        val triggered = urgent || (!urgentOnly && !agent.actionManager.isBusy && nearestSq <= IDLE_NEAR_SQ)
        // ModeRunner cancels lower priority work before execute, even for an ignored threat.
        return triggered && (!local || scanThreats(agent, player, world).response != Threats.Response.Ignore)
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val world = agent.client.level ?: return

        val context = currentCoroutineContext()
        val snap = onMainThread {
            if (!context.isActive || !isEnabled(agent.config.behavior) || agent.sheltered ||
                agent.client.level !== world || agent.client.player !== player ||
                agent.actionManager.currentAction in COMBAT_ACTIONS) return@onMainThread null
            if (agent.privateAssists() && (BrainEventBus.isPaused.get() || agent.client.isPaused)) return@onMainThread null
            scanThreats(agent, player, world)
        } ?: return
        if (snap.response == Threats.Response.Ignore) {
            if (!snap.local) ignoreUntilMs = System.currentTimeMillis() + IGNORE_COOLDOWN_MS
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
                            if (snap.local) {
                                defendInPlace(agent, player, world, snap.mobs[response.target])
                                return@launch
                            }
                            val job = currentCoroutineContext()
                            val outcome = agent.combat.attackUntilDead(snap.mobs[response.target], allowRetreat = true) {
                                job.isActive && agent.client.player === player && agent.client.level === world &&
                                    isEnabled(agent.config.behavior) && !agent.localDefense() &&
                                    agent.actionManager.currentAction !in COMBAT_ACTIONS &&
                                    !(agent.privateAssists() && (agent.client.isPaused || BrainEventBus.isPaused.get()))
                            }
                            if (outcome.startsWith("Retreating:")) {
                                val after = onMainThread { scanThreats(agent, player, world) }
                                val reason = outcome.removePrefix("Retreating:").trim()
                                if (after.mobs.isNotEmpty()) executeFlee(agent, after, reason)
                            }
                        }
                        is Threats.Response.Flee -> {
                            executeFlee(agent, snap, response.reason)
                        }
                        Threats.Response.Ignore -> {}
                    }
                }
                // yield to any combat action the task started so keys don't conflict
                while (reaction.isActive) {
                    // An older chase can still be active when the model pauses combat or starts a goal.
                    val staleChase = !snap.local && snap.response is Threats.Response.Fight &&
                        onMainThread { agent.localDefense() || !isEnabled(agent.config.behavior) }
                    if (staleChase || agent.actionManager.currentAction in COMBAT_ACTIONS) {
                        reaction.cancel()
                        break
                    }
                    delay(50)
                }
            }
        } finally {
            defending = false
        }
    }

    private fun safeCounter(
        player: LocalPlayer, world: ClientLevel, target: Mob, unarmed: Boolean, launch: Vec3?,
    ): Boolean {
        if (!player.onGround() && (launch == null || !player.safeJumpMotion() || !world.clearCounterSpace(launch)))
            return false
        if (target.hasCustomName() || target.isOnFire || abs(target.y - player.y) > 1.5 ||
            player.isInWater || player.isOnFire || player.isInLava || Hazards.unsafeAhead(
                world, player.x, launch?.let { BlockPos.containing(it).y } ?: player.blockPosition().y, player.z, player.x - target.x, player.z - target.z
            )) return false
        // Unarmed defense also has to account for backup beyond the melee assessment radius.
        if (unarmed && world.getEntitiesOfClass(LivingEntity::class.java, player.boundingBox.inflate(Threats.RANGED_RADIUS)) {
                it !== player && it !== target && it.isAlive &&
                    (it.type.category == MobCategory.MONSTER || it.distanceToSqr(player) <= 16.0)
            }.isNotEmpty()) return false
        // Keep nearby players and animals out of the sweep.
        return world.getEntitiesOfClass(LivingEntity::class.java, target.boundingBox.inflate(2.0)) {
            it !== player && it !== target && it.isAlive
        }.isEmpty()
    }

    private suspend fun defendInPlace(agent: Agent, player: LocalPlayer, world: ClientLevel, target: Mob) {
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        fun current() = context.isActive && agent.client.player === player && agent.client.level === world &&
            agent.brain.currentGeneration() == generation && agent.assistsActive() && !agent.sheltered &&
            isEnabled(agent.config.behavior) && world.difficulty != Difficulty.PEACEFUL &&
            agent.actionManager.currentAction !in COMBAT_ACTIONS
        onMainThread {
            if (current()) agent.navigation.stop(StopCause(StopKind.HAZARD, "defending in place"))
        }
        // Never path to a target. Rescan before every swing and give the mode runner back control.
        val jump = CounterJump()
        repeat(100) { tick ->
            val refreshed = onMainThread {
                if (!current()) return@onMainThread null
                val launch = jump.airborneOrigin(player.tickCount, player.position(), player.onGround())
                val scan = scanThreats(agent, player, world, target, launch)
                if (scan.response is Threats.Response.Flee) return@onMainThread scan
                if (scan.response !is Threats.Response.Fight || scan.mobs[scan.response.target] !== target)
                    return@onMainThread null
                if (tick == 99) return@onMainThread scan.copy(response = Threats.Response.Flee(0, "fight taking too long"))
                val keys = agent.client.options
                fun ready() = current() && !agent.assists.paused(Feature.COMBAT) &&
                    agent.actionManager.currentAction == null && !agent.navigation.isPathing &&
                    agent.client.currentScreen() == null && player.containerMenu === player.inventoryMenu &&
                    player.inventoryMenu.carried.isEmpty && !player.isUsingItem && !player.isSleeping &&
                    !keys.keyUse.isDown && !keys.keyAttack.isDown && !keys.keyUp.isDown && !keys.keyDown.isDown &&
                    !keys.keyLeft.isDown && !keys.keyRight.isDown && !keys.keyJump.isDown &&
                    !keys.keyShift.isDown && !keys.keySprint.isDown && !player.isShiftKeyDown &&
                    (launch == null || (agent.playerHabits.enabled && !player.isSprinting && player.jumpWeapon() &&
                        jump.stillArmed(player.inventory.selectedSlot, player.mainHandItem.item)))
                val lock = agent.inventoryOps.autoEquipLock
                if (ready() && lock.tryLock()) {
                    try {
                        val best = agent.inventoryOps.findBestWeaponSlot()
                        if (best != null && best != player.inventory.selectedSlot) {
                            if (launch != null) return@onMainThread scan
                            agent.inventoryOps.selectIfReady(player.inventory.getItem(best).itemId, ::ready)
                        } else if (ready() && agent.combat.withinMeleeReach(player, target)) {
                            val mob = scan.seen[scan.response.target]
                            val strength = player.getAttackStrengthScale(0.5f)
                            if (strength >= 1f) {
                                val falling = launch != null && player.fallDistance > 0 && player.deltaMovement.y < 0
                                val grounded = target.onGround()
                                val level = target.y - player.y
                                if (agent.combat.strike(target)) {
                                    jump.struck(player.onGround(), grounded, level)
                                    BrainEventBus.emit("counterattack", mapOf(
                                        "target" to mob.type, "critical_attempt" to falling.toString(),
                                    ))
                                }
                            } else if (jump.canLaunch(
                                    player.tickCount, strength, player.currentItemAttackStrengthDelay, mob.type,
                                    mob.distance, target.y - player.y, player.health >= 16f && player.foodData.foodLevel > FoodPolicy.HUNGRY,
                                    scan.isolatedAndUnarmed, agent.playerHabits.enabled, target.onGround(),
                                ) && tick < 85 && agent.navigation.canTrack(target) &&
                                player.onGround() && player.safeJumpMotion() && player.jumpWeapon() && !player.isSprinting &&
                                player.deltaMovement.horizontalDistanceSqr() < 0.001 &&
                                world.clearCounterSpace(player.position()) && ready()) {
                                jump.launched(player.tickCount, player.position(), player.inventory.selectedSlot, player.mainHandItem.item)
                                player.jumpFromGround()
                            }
                        }
                    } finally {
                        lock.unlock()
                    }
                }
                scan
            } ?: return
            val response = refreshed.response
            if (response is Threats.Response.Flee) {
                executeFlee(agent, refreshed, response.reason)
                return
            }
            delay(50)
        }
    }

    private suspend fun executeFlee(agent: Agent, scan: ThreatScan, reason: String) {
        val mobs = scan.mobs
        val seen = scan.seen
        val player = agent.client.player ?: return
        val nearestType = if (agent.fairPlay) "hostile" else seen.minByOrNull { it.distance }?.type ?: "hostile"
        val alert = if (agent.fairPlay) "Retreat to safety" else reason
        BrainEventBus.emit("flee", mapOf("from" to nearestType, "reason" to alert))
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        val (here, fleeVec) = onMainThread {
            if (!context.isActive || player !== agent.client.player || !player.isAlive) return@onMainThread null
            // The retreat still accounts for every hazard. Only describe visible mobs to the Brain.
            val report = if (agent.fairPlay) seen.filterIndexed { i, _ -> agent.worldReader.canSee(mobs[i]) } else seen
            val summary = "HP ${player.health.toInt()}/${player.maxHealth.toInt()}, armor ${player.armorValue}, " +
                "food ${player.foodData.foodLevel}/20, weaponScore ${agent.inventoryOps.bestWeaponScore()}, " +
                "threats: ${report.joinToString { "${if (it.baby) "baby " else ""}${it.type} (${it.distance.toInt()}m)" }}"
            val vec = Threats.fleeVector(mobs.map { (it.x - player.x) to (it.z - player.z) })
            if (generation == agent.brain.currentGeneration()) {
                val routine = agent.assistsActive() && agent.currentDirective != null && agent.isProcessing &&
                    agent.assists.noteOnly(player.health, player.foodData.foodLevel, seen, scan.isolatedAndUnarmed)
                agent.onCombatAlert(alert, summary, routine)
            }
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

        // Check for creepers both while guarding and immediately before handing off to navigation.
        if (scan.local && mobs.size == 1) blockShot(agent, player, mobs.single(), seen, ::current)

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
        if (interrupted) agent.combat.evadeCreeper(player, ::current) { agent.assistsActive() }
    }

    private suspend fun blockShot(
        agent: Agent, player: LocalPlayer, archer: Mob, seen: List<Threats.Seen>, current: () -> Boolean,
    ) {
        val context = currentCoroutineContext()
        val client = agent.client
        val keys = client.options
        val lock = agent.inventoryOps.autoEquipLock
        if (!lock.tryLock()) return
        fun ready() = context.isActive && current() && agent.assistsActive() && !agent.assists.paused(Feature.SHIELD) &&
            !agent.sheltered && !agent.navigation.isPathing && !agent.actionManager.isBusy &&
            player.onGround() && !player.isInWater && !player.isInLava && !player.isOnFire && !player.isSleeping &&
            player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty &&
            !keys.keyAttack.isDown && player.offhandItem.itemId == SHIELD &&
            archer.isAlive && !archer.isRemoved && archer.distanceTo(player) > 4.5f && player.hasLineOfSight(archer) &&
            player.health > 6f && agent.combat.closeCreeper(player) == null
        fun blocking() = player.isUsingItem && player.usedItemHand == InteractionHand.OFF_HAND && player.useItem.itemId == SHIELD
        var raised = false
        try {
            onMainThread {
                if (!blockBeforeRetreat(seen, player.health) || !ready() || keys.keyUse.isDown || player.isUsingItem ||
                    player.cooldowns.isOnCooldown(player.offhandItem)) return@onMainThread
                val drawing = archer.isUsingItem && archer.useItem.item == Items.BOW && archer.ticksUsingItem >= 9
                val charged = archer.mainHandItem.item == Items.CROSSBOW && CrossbowItem.isCharged(archer.mainHandItem)
                if (!drawing && !charged) return@onMainThread
                player.aimAt(archer.eyePosition)
                client.gameMode?.useItem(player, InteractionHand.OFF_HAND)
                if (!blocking()) return@onMainThread
                raised = true
                agent.shieldRoutine.hold({ down ->
                    keys.keyUse.isDown = down
                    if (!down && client.player === player && blocking()) client.gameMode?.releaseUsingItem(player)
                }, { ready() && blocking() })
                BrainEventBus.emit("shield_raised", mapOf("target" to seen.single().type))
            }
            // One short guard, long enough for vanilla's five-tick windup. Never wait for another shot.
            if (raised) repeat(10) {
                delay(50)
                if (!onMainThread { ready() && blocking() && keys.keyUse.isDown }) return
            }
        } finally {
            try {
                if (raised) cleanup { onMainThread { agent.shieldRoutine.release() } }
            } finally {
                lock.unlock()
            }
        }
    }

    private suspend fun followRetreat(
        agent: Agent, player: LocalPlayer, spot: BlockPos?, mobs: List<Mob>, seen: List<Threats.Seen>,
    ) {
        if (spot != null) {
            agent.navigation.goTo(spot, 12_000)
        } else {
            val fleeResult = agent.combat.fleeFrom(mobs, 16) { agent.assistsActive() }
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
        val mobs: List<Mob>,
        val seen: List<Threats.Seen>,
        val response: Threats.Response,
        val local: Boolean,
        val isolatedAndUnarmed: Boolean = false,
    )

    private fun scanThreats(
        agent: Agent,
        player: LocalPlayer,
        world: ClientLevel,
        jumpingAt: Mob? = null,
        launch: Vec3? = null,
    ): ThreatScan {
        val local = agent.localDefense()
        val near = world.entitiesForRendering().filterIsInstance<Mob>()
            .filter { it.distanceTo(player) <= Threats.RANGED_RADIUS && defenseCandidate(it, player, local) }
        val seen = near.map { m ->
            val id = EntityType.getKey(m.type)
            Threats.Seen(
                type = if (local && id.namespace != "minecraft") id.toString() else id.path,
                distance = m.distanceTo(player).toDouble(),
                fusing = m is Creeper && (m.swellDir > 0 || m.getSwelling(1f) > 0f),
                aggressive = m.isAggressive || player.lastHurtByMob === m,
                baby = m.isBaby,
            )
        }
        val weaponScore = agent.inventoryOps.bestWeaponScore()
        val hasShield = player.getItemBySlot(EquipmentSlot.OFFHAND).let { !it.isEmpty && it.itemId == SHIELD }
        if (local) {
            // Keep the entire hostile scan for escape, healing and alerts. Only the decision
            // to stand and fight can discount distant backup.
            val hostile = seen.indices.filter { Threats.threatens(seen[it]) }
            val mobs = hostile.map { near[it] }
            val active = hostile.map { seen[it] }
            val relevant = active.indices.filter {
                CloseDefense.relevant(active[it], weaponScore, player.armorValue, player.health)
            }
            val target = relevant.singleOrNull()?.let { mobs[it] }
            val equipped = target != null && (!target.mainHandItem.isEmpty || !target.offhandItem.isEmpty ||
                EquipGearMode.ARMOR_SUFFIX.keys.any { !target.getItemBySlot(it).isEmpty })
            val response = CloseDefense.decide(
                relevant.map { active[it] }, player.health, player.foodData.foodLevel, weaponScore, world.difficulty == Difficulty.HARD,
                safe = target != null && safeCounter(player, world, target, weaponScore < 200,
                    launch.takeIf { target === jumpingAt }),
                armoredOrArmed = equipped,
                inReach = target != null && agent.combat.withinMeleeReach(player, target),
                paused = agent.assists.paused(Feature.COMBAT),
            )
            val mapped = when (response) {
                is Threats.Response.Fight -> response.copy(target = relevant[response.target])
                is Threats.Response.Flee -> response.copy(from = relevant[response.from])
                Threats.Response.Ignore -> response
            }
            return ThreatScan(mobs, active, mapped, local = true,
                isolatedAndUnarmed = active.size == 1 && target != null && !equipped && !target.hasCustomName())
        }
        val response = Threats.assess(
            seen = seen,
            health = player.health,
            armed = weaponScore >= 200,
            weaponScore = weaponScore,
            armor = player.armorValue,
            hasShield = hasShield,
        )
        return ThreatScan(near, seen, response, local = false)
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
