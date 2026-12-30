package org.mindcraftce.mindcraftUnleashed.client.skills

import baritone.api.BaritoneAPI
import baritone.api.pathing.goals.GoalNear
import baritone.api.pathing.goals.GoalRunAway
import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.monster.Slime
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SlabBlock
import net.minecraft.world.level.block.state.properties.SlabType
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.RetreatSteering.Cell
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal const val LOST_SIGHT = "Lost sight of target"

internal object CombatTactics {
    enum class Move { APPROACH, BACKPEDAL, STRAFE, ZIGZAG, HOLD }

    const val CREEPER_SAFE = 7.5

    fun urgentCreeper(distance: Double, fusing: Boolean, visible: Boolean, escaping: Boolean): Boolean {
        if (distance >= CREEPER_SAFE) return false
        return fusing || (visible && (escaping || distance <= 5.5))
    }

    // Check at execution time on the client thread. A throw without a target goes straight ahead.
    fun <T : Any> trackedAction(target: T?, canTrack: (T) -> Boolean, action: () -> Unit): () -> Boolean = {
        if (target != null && !canTrack(target)) false else {
            action()
            true
        }
    }

    // A normal use-key release fires a bow. Switch away from the held bow first on cancellation.
    fun finishDraw(confirmed: Boolean, cancel: () -> Unit, release: () -> Unit) {
        if (confirmed) release() else cancel()
    }

    enum class Stationary { STOP, WAIT, STRIKE }

    fun stationaryStep(reachDist: Double, maxReach: Double, hasLos: Boolean, attackScale: Float): Stationary = when {
        !hasLos || reachDist > maxReach -> Stationary.STOP
        attackScale < 1.0f -> Stationary.WAIT
        else -> Stationary.STRIKE
    }

    data class MeleeAction(
        val move: Move,
        val attack: Boolean,
        val sprintHit: Boolean,
        val raiseShield: Boolean,
    )

    private val PILLAR_COUNTERS = setOf("spider", "cave_spider", "creeper", "phantom", "enderman")

    fun meleeStep(
        reachDist: Double,
        feetDist: Double,
        maxReach: Double,
        hasLos: Boolean,
        attackScale: Float,
        ranged: Boolean,
        hasShield: Boolean,
        msSinceHit: Long,
        backClear: Boolean,
    ): MeleeAction {
        if (!hasLos || reachDist > maxReach) {
            val move = if (ranged && feetDist > 3.0) Move.ZIGZAG else Move.APPROACH
            return MeleeAction(move, attack = false, sprintHit = false, raiseShield = false)
        }
        if (attackScale >= 1.0f) {
            val sprintHit = feetDist >= 1.8
            return MeleeAction(
                move = if (sprintHit) Move.APPROACH else Move.HOLD,
                attack = true,
                sprintHit = sprintHit,
                raiseShield = false,
            )
        }
        val move = if (feetDist < 2.35 && backClear) Move.BACKPEDAL else Move.STRAFE
        // drop the shield just before full recharge so the next swing isn't swallowed
        val raiseShield = hasShield && feetDist <= 4.2 && attackScale < 0.85f && msSinceHit >= 100L
        return MeleeAction(move, attack = false, sprintHit = false, raiseShield = raiseShield)
    }

    // pillaring 2 up beats zombies and melee packs, not archers, climbers or creepers
    fun canPillar(
        feet: BlockPos,
        carriedBlocks: Int,
        threats: List<Threats.Seen>,
        passable: (BlockPos) -> Boolean,
        holds: (BlockPos) -> Boolean,
    ): Boolean {
        if (carriedBlocks < 2 || threats.isEmpty()) return false
        if (threats.any { Threats.isRanged(it.type) || it.type in PILLAR_COUNTERS }) return false
        if (!holds(feet.below())) return false
        return passable(feet.above(2)) && passable(feet.above(3))
    }

    fun pickClearAngle(
        baseDx: Double,
        baseDz: Double,
        safe: (Double, Double) -> Boolean,
    ): Pair<Double, Double>? {
        for (deg in STEER_ANGLES) {
            val rad = Math.toRadians(deg)
            val c = cos(rad)
            val s = sin(rad)
            val dx = baseDx * c - baseDz * s
            val dz = baseDx * s + baseDz * c
            if (safe(dx, dz)) return dx to dz
        }
        return null
    }

    private val STEER_ANGLES = doubleArrayOf(0.0, 45.0, -45.0, 90.0, -90.0)
}

class Combat(
    private val client: Minecraft,
    private val inventoryOps: InventoryOps,
    private val navigation: Navigation,
    private val building: Building,
) {
    private val baritone = try { BaritoneAPI.getProvider().primaryBaritone } catch (_: NoClassDefFoundError) { null }

    suspend fun prepareToFight(target: Entity) {
        val player = client.player ?: return
        inventoryOps.equipBestWeapon()
        val offhandEmpty = onMainThread { player.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty }
        if (offhandEmpty && inventoryOps.findItem(SHIELD) != null) inventoryOps.equipToOffhand(SHIELD)
        val shouldEat = onMainThread {
            if (!navigation.canTrack(target)) return@onMainThread false
            val close = player.distanceToSqr(target) <= EAT_CLEARANCE_SQ
            FoodPolicy.shouldEat(player.foodData.foodLevel, player.health, player.maxHealth, close, inventoryOps.hasGoldenApple())
        }
        if (shouldEat) {
            inventoryOps.eatOnce()
            inventoryOps.equipBestWeapon()
        }
    }

    suspend fun attack(entity: Entity): Boolean {
        val hit = onMainThread { strike(entity) }
        if (hit) delay(50)
        return hit
    }

    // Main thread. No approach, pathfinding or retargeting.
    internal fun strike(entity: Entity): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false
        if (!navigation.canTrack(entity)) return false
        val reach = player.entityInteractionRange().coerceAtMost(3.2)
        if (entity.boundingBox.distanceToSqr(player.eyePosition) > reach * reach || !player.hasLineOfSight(entity)) return false
        client.options.keyUse.isDown = false
        player.aimAt(aimPoint(entity))
        interactionManager.attack(player, entity)
        player.swingMainHand(attack = true)
        return true
    }

    // limits for hunting chases, without one melee stays within 10 blocks
    data class Chase(
        val maxTargetBlocks: Double,
        val leashBlocks: Int,
        val totalMs: Long = 120_000,
        val stallMs: Long = 20_000,
        val minGainBlocks: Double = 2.0,
        val inReachOnly: Boolean = false,
    )

    suspend fun attackUntilDead(
        entity: Entity,
        chase: Chase? = null,
        allowRetreat: Boolean = false,
        // Called on the client thread. An automatic chase can lose ownership after queuing a swing.
        canContinue: () -> Boolean = { true },
    ): String = withCombatCleanup {
        val player = client.player ?: return@withCombatCleanup "Not connected"
        var target = entity
        if (chase?.inReachOnly == true && !onMainThread { withinMeleeReach(player, target) })
            return@withCombatCleanup "Target out of reach or out of sight"
        onMainThread {
            when {
                !canContinue() -> "Combat interrupted"
                !navigation.canTrack(target) -> LOST_SIGHT
                else -> null
            }
        }?.let { return@withCombatCleanup it }
        prepareToFight(target)
        if (target is Creeper) return@withCombatCleanup fightCreeper(target, canContinue)

        val startTime = System.currentTimeMillis()
        val origin = onMainThread { player.blockPosition() }
        val maxSq = chase?.let { it.maxTargetBlocks * it.maxTargetBlocks } ?: 100.0
        var closing: NetProgressGuard? = null
        var lastHitAt = 0L
        var lastReassessAt = 0L
        var usedBaritone = false

        while (System.currentTimeMillis() - startTime < (chase?.totalMs ?: 60_000)) {
            val now = System.currentTimeMillis()
            val snap = onMainThread { if (canContinue()) readTick(player, target) else null }
                ?: return@withCombatCleanup "Combat interrupted"
            if (snap.playerDead) return@withCombatCleanup "Player died"
            snap.targetGone?.let { return@withCombatCleanup it }

            if (now - lastReassessAt >= REASSESS_MS) {
                lastReassessAt = now
                if (!snap.holdingBestWeapon && snap.bestWeaponSlot != null) {
                    inventoryOps.equipBestWeapon()
                }
                if (allowRetreat || snap.health <= FoodPolicy.CRITICAL_HEALTH) {
                    val reassess = onMainThread { assessNearby(player) }
                    when (val response = reassess.response) {
                        is Threats.Response.Flee -> {
                            return@withCombatCleanup "Retreating: ${response.reason}"
                        }
                        is Threats.Response.Fight -> {
                            if (chase == null) {
                                val next = reassess.mobs.getOrNull(response.target)
                                if (next != null && next !== target) {
                                    if (next is Creeper) return@withCombatCleanup fightCreeper(next, canContinue)
                                    target = next
                                }
                            }
                        }
                        Threats.Response.Ignore -> {}
                    }
                }
                if (snap.health <= FoodPolicy.CRITICAL_HEALTH && inventoryOps.hasGoldenApple()) {
                    onMainThread { client.options.releaseMovementKeys() }
                    inventoryOps.eatOnce()
                    inventoryOps.equipBestWeapon()
                    continue
                }
                if (snap.health < 13f && snap.foodLevel < FoodPolicy.REGEN_MIN && snap.feetDist > 6.5 && inventoryOps.findFood() != null) {
                    onMainThread { client.options.releaseMovementKeys() }
                    inventoryOps.eatOnce { !navigation.canTrack(target) || target.distanceToSqr(player) <= 20.0 }
                    inventoryOps.equipBestWeapon()
                    continue
                }
            }

            // A stationary hunt must also skip sprint hits, strafing and pathing on cooldown.
            if (chase?.inReachOnly == true) {
                when (CombatTactics.stationaryStep(snap.reachDist, snap.attackReach, snap.hasLos, snap.attackScale)) {
                    CombatTactics.Stationary.STOP -> return@withCombatCleanup "Target out of reach or out of sight"
                    CombatTactics.Stationary.WAIT -> Unit
                    CombatTactics.Stationary.STRIKE -> onMainThread { if (canContinue()) strike(target) }
                }
                delay(50)
                continue
            }

            if (chase != null) {
                if (snap.feetDistSq <= 16.0) closing = null
                else {
                    val guard = closing ?: NetProgressGuard(Long.MAX_VALUE, chase.stallMs, chase.minGainBlocks, now).also { closing = it }
                    if (guard.check(now, snap.feetDist) != null)
                        return@withCombatCleanup "Target out of reach: no closer in ${chase.stallMs / 1000}s of chasing, ${snap.feetDist.toInt()} blocks away"
                    if (Navigation.beyondLeash(origin, snap.playerPos, chase.leashBlocks))
                        return@withCombatCleanup "Target fled past the ${chase.leashBlocks}-block travel limit"
                }
            }

            if (snap.feetDistSq > maxSq) {
                return@withCombatCleanup "Target out of range (${snap.feetDist.toInt()} blocks away)"
            }

            val ranged = Threats.isRanged(snap.targetType)
            val needPath = !snap.hasLos || snap.feetDist > DIRECT_APPROACH_DIST || abs(snap.targetY - snap.playerY) > 1.5
            if (needPath && !(ranged && snap.hasLos && snap.feetDist <= 14.0)) {
                baritoneApproach(target, 2, canContinue)
                usedBaritone = true
                delay(100)
                continue
            }

            if (usedBaritone) {
                cancelOwnedBaritone()
                usedBaritone = false
            }

            val action = CombatTactics.meleeStep(
                reachDist = snap.reachDist,
                feetDist = snap.feetDist,
                maxReach = snap.attackReach,
                hasLos = snap.hasLos,
                attackScale = snap.attackScale,
                ranged = ranged,
                hasShield = snap.hasShield,
                msSinceHit = now - lastHitAt,
                backClear = snap.backClear,
            )

            val attacked = onMainThread {
                if (!canContinue() || !navigation.canTrack(target)) return@onMainThread false
                val im = client.gameMode ?: return@onMainThread false
                applyMeleeAction(player, target, action, im)
            }
            if (attacked) lastHitAt = System.currentTimeMillis()
            delay(50)
        }
        "Attack timed out"
    }

    // hit creepers between fuse cycles and back off past CREEPER_SAFE to reset it
    private suspend fun fightCreeper(creeper: Creeper, canContinue: () -> Boolean = { true }): String {
        val player = client.player ?: return "Not connected"
        cancelOwnedBaritone()
        val startTime = System.currentTimeMillis()
        var backOffUntil = 0L
        while (System.currentTimeMillis() - startTime < 60_000) {
            val now = System.currentTimeMillis()
            val state = onMainThread {
                if (!canContinue()) return@onMainThread CreeperState(goneMsg = "Combat interrupted")
                val goneMsg = gone(creeper)
                if (goneMsg != null) return@onMainThread CreeperState(goneMsg = goneMsg)
                if (player.isDeadOrDying) return@onMainThread CreeperState(goneMsg = "Player died")
                CreeperState(
                    dist = sqrt(player.distanceToSqr(creeper)),
                    reachDist = sqrt(creeper.boundingBox.distanceToSqr(player.eyePosition)),
                    attackReach = meleeReach(player),
                    fusing = creeper.swellDir > 0 || creeper.getSwelling(1f) > 0f,
                    attackScale = player.getAttackStrengthScale(0.5f),
                    hasShield = hasShieldEquipped(player),
                    hasLos = player.hasLineOfSight(creeper),
                )
            }
            state.goneMsg?.let { return it }
            when {
                state.dist > 10.0 -> return "Target out of range"
                state.fusing && state.dist < 3.5 && state.hasShield -> {
                    // blocking while facing a fusing creeper eats the blast if we can't get away
                    onMainThread {
                        if (!canContinue() || !navigation.canTrack(creeper)) return@onMainThread
                        player.aimAt(aimPoint(creeper))
                        client.options.keyUp.isDown = false
                        client.options.keyDown.isDown = safeStep(player.x - creeper.x, player.z - creeper.z)
                        client.options.keySprint.isDown = false
                        client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
                        client.options.keyUse.isDown = true
                    }
                    delay(50)
                }
                (state.fusing && state.dist < CombatTactics.CREEPER_SAFE) || now < backOffUntil -> {
                    onMainThread {
                        if (!canContinue() || !navigation.canTrack(creeper)) return@onMainThread
                        client.options.keyUse.isDown = false
                        runFrom(creeper)
                    }
                    delay(50)
                }
                state.reachDist <= state.attackReach && state.hasLos && state.attackScale >= 1.0f -> {
                    onMainThread {
                        if (!canContinue() || !navigation.canTrack(creeper)) return@onMainThread
                        client.options.keyUse.isDown = false
                        approachEntity(creeper)
                        client.gameMode?.attack(player, creeper)
                        player.swingMainHand(attack = true)
                    }
                    backOffUntil = System.currentTimeMillis() + CREEPER_BACK_OFF_MS
                    delay(50)
                }
                state.dist <= 3.5 -> {
                    onMainThread {
                        if (!canContinue() || !navigation.canTrack(creeper)) return@onMainThread
                        client.options.keyUse.isDown = false
                        client.options.keyUp.isDown = false
                        client.options.keyDown.isDown = state.dist < 2.5 && safeStep(player.x - creeper.x, player.z - creeper.z)
                        client.options.keyLeft.isDown = false
                        client.options.keyRight.isDown = false
                        client.options.keySprint.isDown = false
                        client.options.keyJump.isDown = player.isInWater
                        player.aimAt(aimPoint(creeper))
                    }
                    delay(50)
                }
                else -> {
                    onMainThread {
                        if (!canContinue() || !navigation.canTrack(creeper)) return@onMainThread
                        client.options.keyUse.isDown = false
                        approachEntity(creeper)
                    }
                    delay(50)
                }
            }
        }
        return "Attack timed out"
    }

    // Main thread. Only visible approaches or a live fuse should interrupt a retreat.
    internal fun closeCreeper(player: LocalPlayer, escaping: Boolean = false): Creeper? {
        val level = client.level ?: return null
        return level.getEntitiesOfClass(Creeper::class.java, player.boundingBox.inflate(CombatTactics.CREEPER_SAFE)) {
            it.isAlive && CombatTactics.urgentCreeper(
                player.distanceTo(it).toDouble(), it.swellDir > 0 || it.getSwelling(1f) > 0f,
                player.hasLineOfSight(it), escaping,
            )
        }.minWithOrNull(compareBy<Creeper> { it.swellDir <= 0 }.thenBy { player.distanceToSqr(it) })
    }

    internal suspend fun evadeCreeper(
        player: LocalPlayer, current: () -> Boolean, terrainAware: () -> Boolean = { false },
    ) {
        var steering = false
        try {
            repeat(40) {
                val running = onMainThread {
                    if (!current()) return@onMainThread false
                    val creeper = closeCreeper(player, escaping = true) ?: return@onMainThread false
                    steering = true
                    if (terrainAware() && inventoryOps.privateSurvivalHelper() && !player.isInWater) {
                        steerRetreat(player, listOf(creeper))
                    } else runFrom(creeper)
                    true
                }
                if (!running) return
                delay(50)
            }
        } finally {
            if (steering) cleanup {
                onMainThread { if (client.player === player) client.options.releaseMovementKeys() }
            }
        }
    }

    suspend fun flee(from: Entity, distance: Int): String = fleeFrom(listOf(from), distance)

    suspend fun fleeFrom(threats: List<Entity>, distance: Int): String = fleeFrom(threats, distance) { false }

    // Only automatic defense opts in. Recheck the active goal on each manual steering tick.
    internal suspend fun fleeFrom(
        threats: List<Entity>, distance: Int, terrainAware: () -> Boolean,
    ): String = withCombatCleanup {
        val player = client.player ?: return@withCombatCleanup "Not connected"
        val live = onMainThread { threats.filter { !it.isRemoved && (it !is LivingEntity || it.isAlive) } }
        if (live.isEmpty()) return@withCombatCleanup "No threat to flee"

        val targetSq = distance.toDouble() * distance
        val burstEnd = System.currentTimeMillis() + FLEE_MANUAL_BURST_MS
        // sprint by hand right away so it doesn't freeze 300-500ms while baritone paths
        while (System.currentTimeMillis() < burstEnd) {
            val done = onMainThread {
                if (player.isDeadOrDying) return@onMainThread true
                val active = live.filter { !it.isRemoved && (it !is LivingEntity || it.isAlive) }
                if (active.isEmpty()) return@onMainThread true
                val nearestSq = active.minOf { player.distanceToSqr(it) }
                if (nearestSq >= targetSq) return@onMainThread true
                !sprintFromGroup(player, active, terrainAware)
            }
            if (done) break
            delay(50)
        }
        onMainThread { client.options.releaseMovementKeys() }

        val stillClose = onMainThread {
            !player.isDeadOrDying && live.any { !it.isRemoved && (it !is LivingEntity || it.isAlive) && player.distanceToSqr(it) < targetSq }
        }
        if (!stillClose) return@withCombatCleanup "Escaped"

        if (baritone != null) {
            val positions = onMainThread {
                live.filter { !it.isRemoved && (it !is LivingEntity || it.isAlive) }.map { it.blockPosition() }.toTypedArray()
            }
            if (positions.isNotEmpty()) {
                onMainThread { baritone.customGoalProcess.setGoalAndPath(GoalRunAway(distance.toDouble(), *positions)) }
                val started = awaitUntil(1_500, 50) { onMainThread { baritone.pathingBehavior.isPathing || baritone.customGoalProcess.isActive } }
                if (started) {
                    val deadline = System.currentTimeMillis() + 10_000L
                    while (System.currentTimeMillis() < deadline) {
                        val done = onMainThread {
                            player.isDeadOrDying ||
                                (!baritone.pathingBehavior.isPathing && !baritone.customGoalProcess.isActive) ||
                                live.all { it.isRemoved || (it is LivingEntity && !it.isAlive) || player.distanceToSqr(it) >= targetSq }
                        }
                        if (done) break
                        delay(100)
                    }
                    cancelOwnedBaritone()
                    return@withCombatCleanup "Fled from ${live.first().name.string}"
                }
            }
        }

        fleeManualList(live, distance, terrainAware)
    }

    internal suspend fun pillarEscape(threats: List<Threats.Seen>): Boolean = withCombatCleanup {
        val player = client.player ?: return@withCombatCleanup false
        val level = client.level ?: return@withCombatCleanup false
        val blocks = building.shelterBlocks()
        val blockId = blocks.firstOrNull()?.first ?: return@withCombatCleanup false
        val carried = blocks.sumOf { it.second }
        val allowed = onMainThread {
            CombatTactics.canPillar(
                feet = player.blockPosition(),
                carriedBlocks = carried,
                threats = threats,
                passable = { Hazards.isPassable(level, it) },
                holds = { Hazards.holds(level, it) },
            )
        }
        if (!allowed) return@withCombatCleanup false
        if (!inventoryOps.equip(blockId)) return@withCombatCleanup false

        var placed = 0
        repeat(2) {
            val base = onMainThread { player.blockPosition() }
            onMainThread {
                client.options.releaseMovementKeys()
                client.options.keyUse.isDown = false
                player.aimAt(Vec3(base.x + 0.5, base.y.toDouble(), base.z + 0.5))
            }
            delay(50)
            onMainThread { client.options.keyJump.isDown = true }
            val cleared = awaitUntil(450, 25) { onMainThread { player.y >= base.y + 1.02 } }
            if (cleared) {
                onMainThread {
                    val im = client.gameMode ?: return@onMainThread
                    val hit = BlockHitResult(Vec3(base.x + 0.5, base.y.toDouble(), base.z + 0.5), Direction.UP, base.below(), false)
                    im.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                    player.swingMainHand()
                }
            }
            onMainThread { client.options.keyJump.isDown = false }
            if (awaitUntil(350, 50) { onMainThread { !level.getBlockState(base).isAir } }) {
                placed++
            } else {
                return@withCombatCleanup placed > 0
            }
        }
        placed >= 2
    }

    private suspend fun actOnTarget(target: Entity?, action: () -> Unit): Boolean =
        onMainThread(CombatTactics.trackedAction(target, navigation.canTrack, action))

    suspend fun kite(entity: Entity, minRange: Int, maxRange: Int, durationMs: Long = 30_000): String = withCombatCleanup {
        val player = client.player ?: return@withCombatCleanup "Not connected"
        prepareToFight(entity)
        // kiting inside a creeper's fuse range sets it off, so use fightCreeper instead
        if (entity is Creeper) return@withCombatCleanup fightCreeper(entity)
        val minD = minRange.coerceAtLeast(1).toDouble()
        val maxD = maxRange.coerceAtLeast(minRange + 1).toDouble()
        val startTime = System.currentTimeMillis()
        var usedBaritone = false
        while (System.currentTimeMillis() - startTime < durationMs) {
            val snap = onMainThread { readTick(player, entity) } ?: return@withCombatCleanup "Not connected"
            if (snap.playerDead) return@withCombatCleanup "Player died"
            snap.targetGone?.let { return@withCombatCleanup if (it == "Target killed") "Target killed while kiting" else it }

            when {
                snap.feetDist < minD -> {
                    if (usedBaritone) {
                        cancelOwnedBaritone()
                        usedBaritone = false
                    }
                    val acted = actOnTarget(entity) {
                        client.options.keyUse.isDown = false
                        if (snap.backClear) {
                            player.aimAt(aimPoint(entity))
                            client.options.keyUp.isDown = false
                            client.options.keyDown.isDown = true
                            client.options.keySprint.isDown = false
                            client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
                        } else {
                            runFrom(entity)
                        }
                    }
                    if (!acted) return@withCombatCleanup LOST_SIGHT
                    delay(50)
                }
                snap.feetDist > maxD -> {
                    if (snap.feetDist <= DIRECT_APPROACH_DIST && snap.hasLos) {
                        if (usedBaritone) {
                            cancelOwnedBaritone()
                            usedBaritone = false
                        }
                        val acted = actOnTarget(entity) {
                            client.options.keyUse.isDown = false
                            approachEntity(entity)
                        }
                        if (!acted) return@withCombatCleanup LOST_SIGHT
                        delay(50)
                    } else {
                        baritoneApproach(entity, maxRange - 1)
                        usedBaritone = true
                        delay(150)
                    }
                }
                else -> {
                    if (usedBaritone) {
                        cancelOwnedBaritone()
                        usedBaritone = false
                    }
                    val acted = actOnTarget(entity) {
                        val im = client.gameMode
                        player.aimAt(aimPoint(entity))
                        if (im != null && snap.attackScale >= 1.0f && snap.reachDist <= snap.attackReach && snap.hasLos) {
                            client.options.keyUse.isDown = false
                            im.attack(player, entity)
                            player.swingMainHand(attack = true)
                        } else {
                            client.options.keyUse.isDown = snap.hasShield && snap.feetDist <= 4.2 && snap.attackScale < 0.85f
                        }
                        strafeAround(entity)
                    }
                    if (!acted) return@withCombatCleanup LOST_SIGHT
                    delay(50)
                }
            }
        }
        "Kiting ended"
    }

    suspend fun rangedAttack(entity: Entity, weaponPath: String, timeoutMs: Long = 30_000): String {
        val player = client.player ?: return "Not connected"
        val isCrossbow = weaponPath.contains("crossbow")
        val useKey = client.options.keyUse
        val start = System.currentTimeMillis()
        var drawing = false
        fun finishBow(confirmed: Boolean) {
            if (drawing && client.player === player && player.isUsingItem &&
                player.usedItemHand == InteractionHand.MAIN_HAND && player.useItem.itemId.path == "bow") {
                CombatTactics.finishDraw(confirmed, cancel = {
                    player.inventory.selectedSlot = (player.inventory.selectedSlot + 1) % 9
                    player.stopUsingItem()
                }, release = { client.gameMode?.releaseUsingItem(player) })
            }
            drawing = false
            useKey.isDown = false
        }
        // A tick can pass between main-thread calls. Recheck sight in the same call as each aim.
        suspend fun aim(press: Boolean): String? = onMainThread {
            gone(entity)?.let {
                if (drawing) finishBow(false)
                return@onMainThread it
            }
            if (press && !isCrossbow && countAmmo() == 0) return@onMainThread "Out of arrows"
            player.aimAt(aimPoint(entity))
            if (press) {
                drawing = !isCrossbow
                useKey.isDown = true
            } else finishBow(true)
            null
        }
        try {
            while (System.currentTimeMillis() - start < timeoutMs) {
                aim(press = true)?.let { return it }
                if (isCrossbow) {
                    delay(1300)
                    onMainThread { useKey.isDown = false }
                    delay(150)
                    aim(press = true)?.let { return it }
                    delay(150)
                } else {
                    delay(1200)
                    aim(press = false)?.let { return it }
                }
                onMainThread { useKey.isDown = false }
                delay(400)
            }
            return "Ranged attack timed out"
        } finally {
            cleanup { onMainThread { finishBow(false) } }
        }
    }

    suspend fun throwAt(target: Entity?, durationMs: Long = 600): String {
        val player = client.player ?: return "Not connected"
        try {
            val thrown = actOnTarget(target) {
                target?.let { player.aimAt(aimPoint(it)) }
                client.options.keyUse.isDown = true
            }
            if (!thrown) return LOST_SIGHT
            delay(durationMs)
        } finally {
            cleanup { onMainThread { client.options.keyUse.isDown = false } }
        }
        return "Threw ${player.mainHandItem.hoverName.string}"
    }

    private fun applyMeleeAction(
        player: LocalPlayer,
        target: Entity,
        action: CombatTactics.MeleeAction,
        im: MultiPlayerGameMode,
    ): Boolean {
        player.aimAt(aimPoint(target))
        client.options.keyUse.isDown = action.raiseShield
        when (action.move) {
            CombatTactics.Move.APPROACH -> {
                if (safeStep(target.x - player.x, target.z - player.z)) {
                    client.options.keyUp.isDown = true
                    client.options.keyDown.isDown = false
                    client.options.keyLeft.isDown = false
                    client.options.keyRight.isDown = false
                    client.options.keySprint.isDown = true
                    client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
                }
            }
            CombatTactics.Move.ZIGZAG -> zigzagToward(target)
            CombatTactics.Move.BACKPEDAL -> {
                client.options.keyUp.isDown = false
                client.options.keyDown.isDown = true
                client.options.keySprint.isDown = false
                client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
                strafe(preferLeft = (System.currentTimeMillis() / 600) % 4 < 2)
            }
            CombatTactics.Move.STRAFE -> strafeAround(target)
            CombatTactics.Move.HOLD -> {
                client.options.keyUp.isDown = false
                client.options.keyDown.isDown = false
                client.options.keyLeft.isDown = false
                client.options.keyRight.isDown = false
                client.options.keySprint.isDown = false
                client.options.keyJump.isDown = player.isInWater
            }
        }
        if (!action.attack) return false
        client.options.keyUse.isDown = false
        im.attack(player, target)
        player.swingMainHand(attack = true)
        return true
    }

    private data class TickSnap(
        val playerDead: Boolean,
        val targetGone: String?,
        val targetType: String,
        val playerPos: BlockPos,
        val playerY: Double,
        val targetY: Double,
        val feetDistSq: Double,
        val feetDist: Double,
        val reachDist: Double,
        val attackReach: Double,
        val hasLos: Boolean,
        val attackScale: Float,
        val health: Float,
        val foodLevel: Int,
        val hasShield: Boolean,
        val backClear: Boolean,
        val bestWeaponSlot: Int?,
        val holdingBestWeapon: Boolean,
    )

    private data class CreeperState(
        val goneMsg: String? = null,
        val dist: Double = 0.0,
        val reachDist: Double = 0.0,
        val attackReach: Double = 2.9,
        val fusing: Boolean = false,
        val attackScale: Float = 0f,
        val hasShield: Boolean = false,
        val hasLos: Boolean = false,
    )

    private data class NearbyAssessment(
        val mobs: List<Monster>,
        val seen: List<Threats.Seen>,
        val response: Threats.Response,
    )

    // main thread
    private fun meleeReach(player: LocalPlayer) = (player.entityInteractionRange() - 0.05).coerceIn(2.6, 3.0)

    internal fun withinMeleeReach(player: LocalPlayer, target: Entity): Boolean {
        val reach = meleeReach(player)
        return target.boundingBox.distanceToSqr(player.eyePosition) <= reach * reach && player.hasLineOfSight(target)
    }

    private fun readTick(player: LocalPlayer, target: Entity): TickSnap? {
        val level = client.level ?: return null
        val feetDistSq = player.distanceToSqr(target)
        val bestSlot = inventoryOps.findBestWeaponSlot()
        return TickSnap(
            playerDead = player.isDeadOrDying || player.health <= 0f,
            targetGone = gone(target),
            targetType = EntityType.getKey(target.type).path,
            playerPos = player.blockPosition(),
            playerY = player.y,
            targetY = target.y,
            feetDistSq = feetDistSq,
            feetDist = sqrt(feetDistSq),
            reachDist = sqrt(target.boundingBox.distanceToSqr(player.eyePosition)),
            attackReach = meleeReach(player),
            hasLos = player.hasLineOfSight(target),
            attackScale = player.getAttackStrengthScale(0.5f),
            health = player.health,
            foodLevel = player.foodData.foodLevel,
            hasShield = hasShieldEquipped(player),
            backClear = !Hazards.unsafeAhead(level, player.x, player.blockPosition().y, player.z, player.x - target.x, player.z - target.z),
            bestWeaponSlot = bestSlot,
            holdingBestWeapon = bestSlot == null || player.inventory.selectedSlot == bestSlot,
        )
    }

    // main thread
    private fun assessNearby(player: LocalPlayer): NearbyAssessment {
        val world = client.level ?: return NearbyAssessment(emptyList(), emptyList(), Threats.Response.Ignore)
        val near = world.entitiesForRendering().filterIsInstance<Monster>()
            .filter { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= Threats.RANGED_RADIUS && navigation.canTrack(it) }
        val seen = near.map { m ->
            Threats.Seen(
                type = EntityType.getKey(m.type).path,
                distance = m.distanceTo(player).toDouble(),
                fusing = m is Creeper && (m.swellDir > 0 || m.getSwelling(1f) > 0f),
                aggressive = m.isAggressive || player.lastHurtByMob === m,
                baby = m.isBaby,
            )
        }
        val weaponScore = inventoryOps.bestWeaponScore()
        val response = Threats.assess(
            seen = seen,
            health = player.health,
            armed = weaponScore >= 200,
            weaponScore = weaponScore,
            armor = player.armorValue,
            hasShield = hasShieldEquipped(player),
        )
        return NearbyAssessment(near, seen, response)
    }

    private fun aimPoint(entity: Entity): Vec3 =
        Vec3(entity.x, entity.y + entity.bbHeight * 0.75, entity.z)

    private fun hasShieldEquipped(player: LocalPlayer): Boolean =
        player.getItemBySlot(EquipmentSlot.OFFHAND).let { !it.isEmpty && it.itemId == SHIELD }

    private fun gone(entity: Entity): String? = when {
        !navigation.canTrack(entity) -> LOST_SIGHT
        entity is LivingEntity && entity.isDeadOrDying -> "Target killed"
        entity.isRemoved -> "Target gone"
        else -> null
    }

    private fun countAmmo(): Int =
        client.player?.inventory?.nonEmptyStacks()?.filter { it.value.itemId.path.endsWith("arrow") }?.sumOf { it.value.count } ?: 0

    private suspend inline fun <T> withCombatCleanup(block: () -> T): T {
        val previousAvoidance = setBaritoneAvoidance(false)
        return try {
            block()
        } finally {
            cleanup {
                cancelOwnedBaritone()
                if (previousAvoidance != null) setBaritoneAvoidance(previousAvoidance)
                onMainThread {
                    client.options.keyUse.isDown = false
                    client.options.releaseMovementKeys()
                }
            }
        }
    }

    // turn off baritone's mob avoidance while we close in on purpose
    private suspend fun setBaritoneAvoidance(enabled: Boolean): Boolean? {
        if (baritone == null) return null
        return onMainThread {
            runCatching {
                val setting = BaritoneAPI.getSettings().avoidance
                setting.value.also { setting.value = enabled }
            }.getOrNull()
        }
    }

    private suspend fun baritoneApproach(entity: Entity, range: Int, canContinue: () -> Boolean = { true }) {
        if (baritone == null) {
            onMainThread { if (canContinue() && navigation.canTrack(entity)) approachEntity(entity) }
            return
        }
        onMainThread {
            if (!canContinue() || !navigation.canTrack(entity)) return@onMainThread
            val target = entity.blockPosition()
            val stale = approachGoal?.let { it.distSqr(target) > APPROACH_REPATH_SQ } ?: true
            if (!baritone.customGoalProcess.isActive || baritone.pathingBehavior.goal !is GoalNear || stale) {
                approachGoal = target
                baritone.customGoalProcess.setGoalAndPath(GoalNear(target, range))
            }
        }
    }

    @Volatile private var approachGoal: BlockPos? = null

    private suspend fun cancelOwnedBaritone() {
        approachGoal = null
        if (baritone == null) return
        val active = onMainThread { baritone.pathingBehavior.isPathing || baritone.customGoalProcess.isActive }
        if (active) {
            navigation.stop(StopCause(StopKind.HAZARD, "combat maneuver"))
        }
    }

    private fun runFrom(entity: Entity) {
        val player = client.player ?: return
        sprintDirection(player.x - entity.x, player.z - entity.z)
    }

    private fun sprintDirection(dx: Double, dz: Double) {
        val player = client.player ?: return
        val level = client.level ?: return
        val clear = CombatTactics.pickClearAngle(dx, dz) { sx, sz ->
            !Hazards.unsafeAhead(level, player.x, player.blockPosition().y, player.z, sx, sz)
        }
        if (clear == null) {
            client.options.releaseMovementKeys()
            return
        }
        sprint(player, clear, player.horizontalCollision || player.isInWater)
    }

    private fun sprintFromGroup(player: LocalPlayer, active: List<Entity>, terrainAware: () -> Boolean): Boolean {
        // Swimmers still need sprintDirection's jump-to-surface behavior.
        if (terrainAware() && inventoryOps.privateSurvivalHelper() && !player.isInWater)
            return steerRetreat(player, active)
        val vec = Threats.fleeVector(active.map { (it.x - player.x) to (it.z - player.z) }) ?: return false
        sprintDirection(vec.first, vec.second)
        return true
    }

    // Main thread. Include new visible threats beside the escape route, even on a fuse interrupt.
    private fun steerRetreat(player: LocalPlayer, active: List<Entity>): Boolean {
        val level = client.level ?: return false

        fun threat(entity: Entity): RetreatSteering.Threat? {
            val id = EntityType.getKey(entity.type)
            val seen = Threats.Seen(
                type = if (id.namespace == "minecraft") id.path else id.toString(),
                distance = entity.distanceTo(player).toDouble(),
                aggressive = (entity is Mob && entity.isAggressive) || player.lastHurtByMob === entity,
                fusing = entity is Creeper && (entity.swellDir > 0 || entity.getSwelling(1f) > 0f),
            )
            return RetreatSteering.threat(
                entity.x - player.x, entity.z - player.z, seen, tinySlime = entity is Slime && entity.isTiny,
            )
        }

        val primary = active.mapNotNull(::threat)
        if (primary.isEmpty()) return false
        val nearby = level.getEntitiesOfClass(Mob::class.java, player.boundingBox.inflate(CombatTactics.CREEPER_SAFE)) {
            it !in active && it.isAlive && (it is Monster || it.type.category == MobCategory.MONSTER) &&
                ((it is Creeper && (it.swellDir > 0 || it.getSwelling(1f) > 0f)) || player.hasLineOfSight(it))
        }
        val clear = RetreatSteering.choose(
            player.x, player.y, player.z, player.bbWidth / 2.0, primary, nearby.mapNotNull(::threat),
            onGround = player.onGround(),
        ) { pos ->
            if (!level.isLoaded(pos)) return@choose Cell.BLOCKED
            val state = level.getBlockState(pos)
            when {
                state.block == Blocks.MAGMA_BLOCK -> Cell.HAZARDOUS_SUPPORT
                !state.fluidState.isEmpty || state.block in RETREAT_HAZARDS -> Cell.BLOCKED
                state.isAir || state.getCollisionShape(level, pos).isEmpty -> Cell.OPEN
                state.block == Blocks.DIRT_PATH || state.block == Blocks.FARMLAND -> Cell.PATH
                state.block is SlabBlock && state.getValue(SlabBlock.TYPE) == SlabType.BOTTOM -> Cell.BOTTOM_SLAB
                state.isFaceSturdy(level, pos, Direction.UP) -> Cell.SUPPORT
                else -> Cell.BLOCKED
            }
        }
        if (clear == null) client.options.releaseMovementKeys()
        else sprint(player, clear.direction, clear.jump)
        return true
    }

    private fun sprint(player: LocalPlayer, clear: Pair<Double, Double>, jump: Boolean) {
        player.yRot = yawToward(clear.first, clear.second)
        client.options.keyUp.isDown = true
        client.options.keyDown.isDown = false
        client.options.keyLeft.isDown = false
        client.options.keyRight.isDown = false
        client.options.keySprint.isDown = true
        client.options.keyJump.isDown = jump
    }

    private fun safeStep(dx: Double, dz: Double): Boolean {
        val player = client.player ?: return false
        val level = client.level ?: return false
        if (!Hazards.unsafeAhead(level, player.x, player.blockPosition().y, player.z, dx, dz)) return true
        client.options.releaseMovementKeys()
        return false
    }

    private fun strafe(preferLeft: Boolean) {
        val player = client.player ?: return
        val yaw = Math.toRadians(player.yRot.toDouble())
        fun safe(left: Boolean): Boolean {
            val sign = if (left) 1.0 else -1.0
            val level = client.level ?: return false
            return !Hazards.unsafeAhead(level, player.x, player.blockPosition().y, player.z, sign * cos(yaw), sign * sin(yaw))
        }
        val left = when {
            safe(preferLeft) -> preferLeft
            safe(!preferLeft) -> !preferLeft
            else -> null
        }
        client.options.keyLeft.isDown = left == true
        client.options.keyRight.isDown = left == false
    }

    private suspend fun fleeManualList(
        threats: List<Entity>, distance: Int, terrainAware: () -> Boolean,
    ): String {
        val player = client.player ?: return "Not connected"
        val targetDistSq = distance.toDouble() * distance
        val startTime = System.currentTimeMillis()
        while (System.currentTimeMillis() - startTime < 8_000) {
            val escaped = onMainThread {
                if (player.isDeadOrDying) return@onMainThread true
                val active = threats.filter { !it.isRemoved && (it !is LivingEntity || it.isAlive) }
                if (active.isEmpty() || active.all { player.distanceToSqr(it) >= targetDistSq }) return@onMainThread true
                !sprintFromGroup(player, active, terrainAware)
            }
            if (escaped) return "Escaped"
            delay(50)
        }
        return "Could not flee far enough"
    }

    private fun approachEntity(entity: Entity) {
        val player = client.player ?: return
        player.aimAt(aimPoint(entity))
        if (!safeStep(entity.x - player.x, entity.z - player.z)) return
        client.options.keyUp.isDown = true
        client.options.keyDown.isDown = false
        client.options.keyLeft.isDown = false
        client.options.keyRight.isDown = false
        client.options.keySprint.isDown = true
        client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
    }

    private fun zigzagToward(entity: Entity) {
        approachEntity(entity)
        strafe(preferLeft = (System.currentTimeMillis() / ZIGZAG_MS) % 2 == 0L)
    }

    private fun strafeAround(entity: Entity) {
        val player = client.player ?: return
        player.aimAt(aimPoint(entity))
        strafe(preferLeft = (System.currentTimeMillis() / 600) % 4 < 2)
        client.options.keyUp.isDown = false
        client.options.keyDown.isDown = false
        client.options.keySprint.isDown = false
        client.options.keyJump.isDown = player.horizontalCollision || player.isInWater
    }

    private companion object {
        val SHIELD: Identifier = Identifier.parse("shield")
        val RETREAT_HAZARDS = setOf(
            Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE,
            Blocks.CACTUS, Blocks.SWEET_BERRY_BUSH, Blocks.WITHER_ROSE, Blocks.POWDER_SNOW,
            Blocks.COBWEB, Blocks.POINTED_DRIPSTONE,
        )
        const val EAT_CLEARANCE_SQ = 36.0
        const val DIRECT_APPROACH_DIST = 6.0
        const val REASSESS_MS = 250L
        const val FLEE_MANUAL_BURST_MS = 1_500L
        const val CREEPER_BACK_OFF_MS = 700L
        const val ZIGZAG_MS = 500L
        const val APPROACH_REPATH_SQ = 9.0
    }
}
