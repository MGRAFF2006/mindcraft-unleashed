package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.tags.ItemTags
import net.minecraft.world.Difficulty
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.agent.assistsActive
import org.mindcraftce.mindcraftUnleashed.client.agent.physicalInput
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryEquip
import org.mindcraftce.mindcraftUnleashed.client.agent.RecoveryScroll
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.SleepTool
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import kotlin.math.sqrt

internal data class NightContext(
    val isCreativeOrSpectator: Boolean,
    val isPeaceful: Boolean,
    val isHard: Boolean = false,
    val isOverworld: Boolean = true,
    val isThundering: Boolean = false,
    val timeOfDay: Long,
    val biome: String = "plains",
    val openSky: Boolean = true,
    val skyLight: Int = 0,
    val blockLight: Int = 0,
    val hostileNear: Boolean = false,
    val playerCompanionNear: Boolean = false,
    val followingPlayer: Boolean = false,
    val health: Float = 20f,
    val weaponScore: Int = 0,
    val armor: Int = 0,
    val hasShield: Boolean = false,
    val busy: Boolean = false,
    val safeOrHandling: Boolean = false,
    val playstyle: Playstyle = Playstyle.CHILL,
)

internal object NightSchedule {
    const val DUSK = 12_000L
    const val DAWN = 23_000L
    const val REFLEX_AFTER_MS = 30_000L
    const val EXPOSED_FALLBACK_MS = 60_000L
    const val DEFER_MAX_MS = 25_000L
    const val SAFE_BLOCK_LIGHT = 7
    private const val RELOCATED_SQ = 8.0 * 8.0

    fun isNight(time: Long): Boolean {
        val t = Math.floorMod(time, 24_000L)
        return t in DUSK until DAWN
    }

    fun isDangerousTime(time: Long, isThundering: Boolean): Boolean = isNight(time) || isThundering

    fun duskDue(time: Long, raisedDay: Long?, isThundering: Boolean = false): Long? {
        if (!isDangerousTime(time, isThundering)) return null
        val day = Math.floorDiv(time, 24_000L)
        return if (day == raisedDay) null else day
    }

    fun needsNightSafety(ctx: NightContext): Boolean {
        if (!ctx.isOverworld || ctx.isCreativeOrSpectator || ctx.isPeaceful) return false
        if (ctx.biome == "mushroom_fields") return false
        if (!isDangerousTime(ctx.timeOfDay, ctx.isThundering)) return false
        // Quick cover and the bed/home fallback must agree about exposure under leaves.
        if (!ctx.openSky && ctx.skyLight < 12) return false
        if (ctx.blockLight >= SAFE_BLOCK_LIGHT && !ctx.hostileNear) return false
        return true
    }

    private fun wellGeared(ctx: NightContext) = if (ctx.isHard) {
        ctx.weaponScore >= 304 && ctx.armor >= 14 && ctx.hasShield && ctx.health >= 16f
    } else {
        ctx.weaponScore >= 304 && (ctx.armor >= 8 || ctx.hasShield) && ctx.health >= 14f
    }

    fun deferDusk(ctx: NightContext, action: String?, food: Int): Boolean =
        (action == "mine" || action == "obtain") && !ctx.hostileNear && !ctx.isThundering &&
            food >= 8 && wellGeared(ctx)

    fun canStayOut(ctx: NightContext): Boolean {
        if (ctx.safeOrHandling) return true
        if (ctx.health <= 10f) return false
        if (ctx.followingPlayer && (ctx.weaponScore >= 200 || !ctx.hostileNear)) return true
        val wellGeared = wellGeared(ctx)
        if (ctx.playerCompanionNear && (ctx.weaponScore >= 200 || wellGeared)) return true
        if (ctx.playstyle == Playstyle.AGGRESSIVE && ctx.busy && ctx.weaponScore >= 200 && ctx.health >= 14f) return true
        return wellGeared && ctx.busy
    }

    fun raiseNow(hostileNear: Boolean, deferredMs: Long): Boolean = !hostileNear || deferredMs >= DEFER_MAX_MS

    fun reflexDue(now: Long, duskAt: Long, brainEnabled: Boolean, brainDecidedAt: Long): Boolean =
        !brainEnabled || (now - duskAt >= REFLEX_AFTER_MS && brainDecidedAt < duskAt)

    // ShelterTool returns plain text even when the site or construction failed.
    fun shelterFailed(result: String): Boolean =
        result.startsWith("No shelter possible here:") || result.startsWith("Shelter failed:")

    fun retryShelter(
        ctx: NightContext, raisedDay: Long?, failedAt: BlockPos, here: BlockPos,
        activeHelper: Boolean, dryGround: Boolean, processing: Boolean, actionActive: Boolean,
    ): Boolean {
        if (!activeHelper || !dryGround || ctx.hostileNear || actionActive) return false
        if (processing && ctx.health > 6f) return false
        if (!isNight(ctx.timeOfDay) || Math.floorDiv(ctx.timeOfDay, 24_000L) != raisedDay) return false
        if (!needsNightSafety(ctx) || canStayOut(ctx)) return false
        val dx = (here.x - failedAt.x).toDouble()
        val dz = (here.z - failedAt.z).toDouble()
        return dx * dx + dz * dz >= RELOCATED_SQ
    }

    fun exposedFallbackDue(now: Long, duskAt: Long, ctx: NightContext): Boolean =
        needsNightSafety(ctx) && !canStayOut(ctx) && now - duskAt >= EXPOSED_FALLBACK_MS
}

class NightSafetyMode : Mode {
    override val name = "nightSafety"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.nightSafety
    override val runsWhileBusy = true
    override val exclusive = true
    override val survivalOnly = true
    override val cooldownMs = 5_000L

    private companion object {
        const val HOSTILES_RADIUS = 16.0
        const val COMPANION_RADIUS_SQ = 12.0 * 12.0
        const val HOME_RANGE_SQ = 48.0 * 48.0
        const val CHILL_HOME_RANGE_SQ = 96.0 * 96.0
        val SHIELD: Identifier = Identifier.parse("shield")
        val NIGHT_ACTIONS = setOf("sleep", "shelter", "huntEntity", "kite", "flee")
        val KNOWN_SHELTERS = listOf("shelter", "home", "base", "bed")
    }

    private data class FailedShelter(val player: LocalPlayer, val at: BlockPos)

    @Volatile private var raisedDay: Long? = null
    @Volatile private var duskAt = 0L
    private val fallback = NightCover.Fallback()
    @Volatile private var failedShelter: FailedShelter? = null
    private var level: Level? = null
    @Volatile private var lastCover: CoverAttempt? = null
    @Volatile private var pendingCover: Cover? = null
    private var idleSince: Long? = null
    private var nextFallbackScan = 0L
    private data class CoverAttempt(val player: LocalPlayer, val at: BlockPos, val stock: Int, val day: Long)
    private data class Cover(
        val site: CoverAttempt, val plan: ShelterPlanner.Plan, val generation: Int, val scroll: Any, val goalId: String,
    )

    @Volatile private var deferredSince = 0L

    override fun reset() {
        raisedDay = null
        nextFallbackScan = 0L
        lastCover = null
        pendingCover = null
        idleSince = null
        failedShelter = null
        fallback.clear()
        deferredSince = 0L
    }

    override fun shouldTrigger(agent: Agent): Boolean {
        val world = agent.client.level ?: return false
        val player = agent.client.player ?: return false
        if (world !== level) {
            level = world
            reset()
        }
        val ctx = readContext(agent) ?: return false
        if (!NightSchedule.isDangerousTime(ctx.timeOfDay, ctx.isThundering) ||
            ctx.isCreativeOrSpectator || ctx.isPeaceful || !ctx.isOverworld || ctx.biome == "mushroom_fields") {
            failedShelter = null
            idleSince = null
            fallback.clear()
            deferredSince = 0L
            return false
        }
        if (agent.sheltered || player.isSleeping) {
            idleSince = null
            failedShelter = null
            fallback.clear()
            return false
        }
        if (deferToPlayer(agent)) {
            idleSince = null
            return false
        }
        val nowMs = System.currentTimeMillis()
        if (agent.actionManager.isBusy || agent.actionManager.currentAction != null || agent.navigation.isPathing ||
            ctx.hostileNear || agent.client.currentScreen() != null) idleSince = null
        else if (idleSince == null) idleSince = nowMs
        pendingCover = if (NightCover.idleGap(nowMs, idleSince, agent.actionManager.lastActionFinishedAt)) {
            // Bound the cost of the nearby bed scan even if a bed keeps taking priority.
            idleSince = null
            quickCover(agent, ctx)
        } else null
        if (pendingCover != null) return true
        if (!NightSchedule.needsNightSafety(ctx)) return false

        if (NightSchedule.duskDue(ctx.timeOfDay, raisedDay, ctx.isThundering) != null) {
            // Leave dusk unclaimed. Recheck on each mode tick if the trip ends or danger changes.
            if (agent.activeSurvivalHelper() &&
                NightSchedule.deferDusk(ctx, agent.actionManager.currentAction, player.foodData.foodLevel)) return false
            val now = System.currentTimeMillis()
            if (deferredSince == 0L) deferredSince = now
            return NightSchedule.raiseNow(ctx.hostileNear, now - deferredSince)
        }
        if (!fallback.pending) return retryDue(agent, ctx)
        if (NightSchedule.canStayOut(ctx)) return false

        if (!NightSchedule.reflexDue(nowMs, duskAt, agent.config.behavior.brainEnabled, agent.brain.lastDecidedAt) &&
            !NightSchedule.exposedFallbackDue(nowMs, duskAt, ctx)) return false
        // Let the reflex escape an immediate threat even if there is no cover.
        if (!agent.inventoryOps.privateSurvivalHelper() || ShelterTool.nearestHostile(agent) != null) return true
        // Avoid preempting other modes just to discover there is still nowhere to go.
        if (nowMs < nextFallbackScan) return false
        nextFallbackScan = nowMs + cooldownMs
        return fallbackOptions(agent, player).available
    }

    // A held key or pause can begin between polling and taking control.
    private fun deferToPlayer(agent: Agent) = agent.inventoryOps.privateSurvivalHelper() &&
        (agent.selfPrompterDormant || agent.llmPaused || agent.client.isPaused ||
            BrainEventBus.isPaused.get() || agent.physicalInput())

    private fun canBuildHere(agent: Agent) = canEnclose(agent) && ShelterTool.canBuildHere(agent)

    private fun fallbackOptions(agent: Agent, player: LocalPlayer): NightCover.Options {
        val bed = SleepTool.canTryBed(agent)
        val known = !bed && nearestKnownShelter(agent, player.blockPosition()) != null
        return NightCover.Options(bed, known, !bed && !known && canBuildHere(agent))
    }

    // Only spend a planning gap on a site we can actually enclose. No navigation or
    // request for resources. A threatened, wet or occupied player keeps existing control.
    private fun canEnclose(agent: Agent) = NightCover.canEnclose(
        agent.config.behavior.baritoneAllowPlace, agent.config.behavior.baritoneAllowBreak,
        agent.navigation.canBreakOut(),
    ) && !agent.assists.paused(SurvivalAssists.Feature.BUILD)

    // Restored goals have not yet been accepted for this connection. Leave their
    // pending coordinator decision and inventory alone.
    private fun ownsActiveGoal(agent: Agent) = !agent.selfPrompterDormant &&
        agent.activeSurvivalHelper(requireDirective = false) && agent.config.behavior.fastMacros &&
        isEnabled(agent.config.behavior) && !agent.assists.paused(SurvivalAssists.Feature.BUILD)

    private fun quickCover(agent: Agent, ctx: NightContext): Cover? {
        val player = agent.client.player ?: return null
        if (!ownsActiveGoal(agent) || agent.client.currentScreen() != null || player.containerMenu !== player.inventoryMenu ||
            !player.inventoryMenu.carried.isEmpty || player.isUsingItem || player.isPassenger ||
            !player.onGround() || player.isInWater || player.isInLava || player.isOnFire || player.hurtTime > 0 ||
            agent.navigation.isPathing || agent.inventoryOps.autoEquipLock.isLocked ||
            RecoveryEquip.manualInput(agent.client.options)) return null
        val here = player.blockPosition()
        if (!NightCover.vulnerable(ctx, idle = !agent.actionManager.isBusy && agent.actionManager.currentAction == null)) return null
        val day = Math.floorDiv(ctx.timeOfDay, 24_000L)
        val previous = lastCover?.takeIf { it.player === player && it.day == day }
        val stock = ShelterTool.quickStock(agent)
        if (!NightCover.canRetry(previous?.at, here, previous?.stock ?: 0, stock)) return null
        if (!canEnclose(agent)) return null
        val plan = ShelterTool.quickPlan(agent) ?: return null
        val goal = agent.goalManager.getActiveGoal()?.id ?: return null
        val generation = agent.brain.currentGeneration()
        val owner = NightCover.Owner(player.id, goal, generation, day)
        if (fallback.deferLocalCover(owner) &&
            (nearestKnownShelter(agent, here) != null || SleepTool.canTryBed(agent))) return null
        return Cover(CoverAttempt(player, here, stock, day), plan, generation, RecoveryScroll.token, goal)
    }

    private suspend fun takeCover(agent: Agent, cover: Cover) {
        val context = currentCoroutineContext()
        val player = cover.site.player
        val world = agent.client.level
        fun current() = context.isActive && agent.client.level === world && agent.client.player === cover.site.player &&
            agent.brain.currentGeneration() == cover.generation && agent.goalManager.getActiveGoal()?.id == cover.goalId &&
            cover.scroll === RecoveryScroll.token && ownsActiveGoal(agent) && agent.client.currentScreen() == null &&
            player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty &&
            !player.isUsingItem && !agent.physicalInput() && canEnclose(agent) &&
            (cover.plan !is ShelterPlanner.Plan.Pocket || !agent.fairPlay)
        val ticket = onMainThread {
            if (!current() || readContext(agent)?.let { quickCover(agent, it) } != cover) return@onMainThread null
            val reserved = agent.actionManager.reserveIdle() ?: return@onMainThread null
            if (!NightCover.idleGap(System.currentTimeMillis(), 0L, agent.actionManager.lastActionFinishedAt))
                return@onMainThread null
            agent.brain.invalidateAutomaticDecision()
            if (agent.isProcessing) agent.stopWorker()
            reserved
        } ?: return
        val guarded = object : Tool by ShelterTool {
            override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
                val action = currentCoroutineContext()
                fun owned() = action.isActive && current()
                val ready = onMainThread {
                    owned() && cover.site.player.blockPosition() == cover.site.at &&
                        !RecoveryEquip.manualInput(agent.client.options) &&
                        NightSchedule.isDangerousTime(agent.worldReader.getTimeOfDay(), world?.isThundering == true) &&
                        ShelterTool.nearestHostile(agent, HOSTILES_RADIUS) == null
                }
                if (!ready) return ToolResult.cancelled("Night cover interrupted before construction.")
                lastCover = cover.site
                val method = (cover.plan as? ShelterPlanner.Plan.Pocket)?.kind ?: "walls"
                BrainEventBus.emit("night_cover", mapOf("state" to "starting $method"))
                return ToolResult.fromText(ShelterTool.shelter(agent, true, ShelterTool.QuickBuild(cover.plan, ::owned)))
            }
        }
        val result = agent.actionManager.executeReserved(guarded, ticket)
        BrainEventBus.emit("night_cover", mapOf("state" to result.text.take(160)))
        if (NightSchedule.shelterFailed(result.text) && onMainThread { current() }) {
            agent.onSystemEvent("SYSTEM", "Night cover failed. ${result.text.take(180)} Check your position and seek safe cover now.")
        }
    }

    override suspend fun execute(agent: Agent) {
        // A lost idle reservation must never turn into an unrestricted dusk fallback.
        val cover = pendingCover
        pendingCover = null
        if (cover != null) return takeCover(agent, cover)
        val ctx = onMainThread { if (deferToPlayer(agent)) null else readContext(agent) } ?: return
        if (!NightSchedule.needsNightSafety(ctx)) return
        val day = NightSchedule.duskDue(ctx.timeOfDay, raisedDay, ctx.isThundering)
        if (day != null) {
            failedShelter = null
            raisedDay = day
            deferredSince = 0L
            duskAt = System.currentTimeMillis()
            fallback.arm()
            if (agent.config.behavior.brainEnabled) {
                val facts = onMainThread { duskFacts(agent, ctx) }
                BrainEventBus.emit("dusk", mapOf("facts" to facts))
                val label = if (ctx.isThundering && !NightSchedule.isNight(ctx.timeOfDay)) "Thunderstorm" else "Dusk"
                agent.onSystemEvent("SYSTEM", "$label: $facts Decide now by the dusk rule: sleep, shelter, or " +
                    "carry on. Without a decision within 30 s an exposed bot sleeps or shelters by itself.")
                return
            }
        }
        if (!fallback.pending) {
            // Try only the new site once. Discard a pending worker reply before it can cancel shelter.
            val context = currentCoroutineContext()
            val generation = agent.brain.currentGeneration()
            val goal = agent.goalManager.getActiveGoal()?.id
            val ticket = onMainThread {
                val current = readContext(agent) ?: return@onMainThread null
                val processing = agent.isProcessing
                if (!context.isActive || agent.brain.currentGeneration() != generation ||
                    agent.goalManager.getActiveGoal()?.id != goal || !retryDue(agent, current, processing)) return@onMainThread null
                val reserved = agent.actionManager.reserveIdle() ?: return@onMainThread null
                if (agent.config.behavior.fastMacros) agent.brain.invalidateAutomaticDecision()
                if (processing) agent.stopWorker()
                failedShelter = null
                reserved
            }
            if (ticket != null) {
                val result = agent.actionManager.executeReserved(ShelterTool, ticket)
                val failure = NightCover.fallbackFailure(result) ?: return
                onMainThread {
                    if (context.isActive && agent.client.level === level && agent.brain.currentGeneration() == generation &&
                        agent.goalManager.getActiveGoal()?.id == goal && agent.activeSurvivalHelper(requireDirective = false) &&
                        !agent.selfPrompterDormant) agent.onSystemEvent("SYSTEM", "Night shelter retry failed. $failure Seek another safe location.")
                }
            }
            return
        }
        if (NightSchedule.canStayOut(ctx)) return
        reflex(agent)
    }

    private suspend fun reflex(agent: Agent) {
        val player = agent.client.player ?: return
        val generation = agent.brain.currentGeneration()
        val goal = agent.goalManager.getActiveGoal()?.id
        val helper = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
        val ctx = onMainThread { readContext(agent) } ?: return
        if (!NightSchedule.needsNightSafety(ctx) || NightSchedule.canStayOut(ctx)) return

        // get away from hostiles first, ShelterTool refuses with one inside 5 blocks
        if (ShelterTool.nearestHostile(agent) != null) {
            val threats = onMainThread {
                agent.client.level?.entitiesForRendering()?.filterIsInstance<Monster>()
                    ?.filter { it.isAlive && !it.isDeadOrDying && it.distanceTo(player) <= 12f }.orEmpty()
            }
            if (threats.isNotEmpty()) agent.combat.fleeFrom(threats, 14) { agent.assistsActive() }
            if (ShelterTool.nearestHostile(agent) != null) return
        }

        val reason = if (!agent.config.behavior.brainEnabled) "Brain disabled"
            else if (agent.brain.lastDecidedAt < duskAt) "no Brain decision in 30 s"
            else "still vulnerable outdoors at night"
        val context = currentCoroutineContext()
        fun current() = context.isActive && agent.client.player === player && agent.client.level === level &&
            player.isAlive && agent.brain.currentGeneration() == generation && agent.goalManager.getActiveGoal()?.id == goal &&
            helper == agent.inventoryOps.privateSurvivalHelper() && isEnabled(agent.config.behavior) &&
            !deferToPlayer(agent)

        val tryBed = onMainThread {
            if (!context.isActive || player !== agent.client.player || agent.client.level !== level) return@onMainThread null
            val latest = readContext(agent) ?: return@onMainThread null
            if (!NightSchedule.needsNightSafety(latest) || NightSchedule.canStayOut(latest)) return@onMainThread null
            val options = if (helper) fallbackOptions(agent, player)
                else NightCover.Options(bed = true, knownShelter = false, canBuild = false)
            val owner = if (helper && goal != null)
                NightCover.Owner(player.id, goal, generation, Math.floorDiv(latest.timeOfDay, 24_000L)) else null
            val started = fallback.start(options, canAct = current(), owner = owner) {
                // A late dusk response could otherwise cancel an ongoing shelter build.
                if (helper && agent.config.behavior.fastMacros) agent.brain.invalidateAutomaticDecision()
                if (agent.isProcessing) agent.stopTask()
            }
            if (!started) return@onMainThread null
            options.bed
        } ?: return
        BrainEventBus.emit("night_reflex", mapOf("reason" to reason))
        if (tryBed) {
            val slept = agent.actionManager.execute(SleepTool, emptyMap())
            if (slept.status == ToolStatus.CANCELLED || slept.text.startsWith("Sleeping") ||
                agent.client.player?.isSleeping == true) return
        }

        val knownSpot = onMainThread { if (current()) nearestKnownShelter(agent, player.blockPosition()) else null }
        if (knownSpot != null) {
            if (agent.navigation.goNear(knownSpot, 2, 15_000) == PathResult.CANCELLED) return
            val safeNow = onMainThread { readContext(agent)?.let { !NightSchedule.needsNightSafety(it) } ?: false }
            if (safeNow) return
        }

        val build = onMainThread { current() && (!helper || canBuildHere(agent)) }
        val result = if (build) agent.actionManager.execute(ShelterTool, emptyMap()) else null
        val failure = NightCover.fallbackFailure(result) ?: return
        onMainThread {
            if (!current() || raisedDay == null || agent.selfPrompterDormant ||
                !agent.activeSurvivalHelper(requireDirective = false)) return@onMainThread
            if (!NightSchedule.isDangerousTime(agent.worldReader.getTimeOfDay(), level?.isThundering == true))
                return@onMainThread
            failedShelter = FailedShelter(player, player.blockPosition())
            agent.onSystemEvent("SYSTEM", "Night fallback failed. $failure Seek safe cover from a different position.")
        }
    }

    private fun retryDue(agent: Agent, ctx: NightContext, processing: Boolean = agent.isProcessing): Boolean {
        val failed = failedShelter ?: return false
        if (deferToPlayer(agent) || !canEnclose(agent)) return false
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        if (player !== failed.player || player.isDeadOrDying) {
            failedShelter = null
            return false
        }
        if (world !== level || !isEnabled(agent.config.behavior)) return false
        val here = player.blockPosition()
        val floor = here.below()
        val ground = world.getBlockState(floor)
        val dryGround = player.onGround() && !player.isInWater && !player.isInLava && !player.isOnFire &&
            !player.isPassenger && ground.fluidState.isEmpty && ground.isCollisionShapeFullBlock(world, floor)
        return NightSchedule.retryShelter(
            ctx, raisedDay, failed.at, here, agent.activeSurvivalHelper(requireDirective = false), dryGround,
            processing = processing,
            actionActive = agent.actionManager.isBusy || agent.actionManager.currentAction != null,
        ) && ShelterTool.canBuildHere(agent)
    }

    private fun readContext(agent: Agent): NightContext? {
        val world = agent.client.level ?: return null
        val player = agent.client.player ?: return null
        val feet = player.blockPosition()
        val action = agent.actionManager.currentAction
        val companionNear = world.players().any {
            it !== player && it.isAlive && !it.isSpectator && it.distanceToSqr(player) <= COMPANION_RADIUS_SQ
        }
        val hasShield = player.getItemBySlot(EquipmentSlot.OFFHAND).let { !it.isEmpty && it.itemId == SHIELD }
        val openSky = world.canSeeSky(feet.above())
        return NightContext(
            isCreativeOrSpectator = player.isCreative || player.isSpectator,
            isPeaceful = world.difficulty == Difficulty.PEACEFUL,
            isHard = world.difficulty == Difficulty.HARD,
            isOverworld = world.dimension() == Level.OVERWORLD,
            isThundering = world.isThundering,
            timeOfDay = agent.worldReader.getTimeOfDay(),
            biome = agent.worldReader.getBiome(),
            openSky = openSky,
            skyLight = if (!openSky && ownsActiveGoal(agent)) world.getBrightness(LightLayer.SKY, feet.above()) else 0,
            blockLight = world.getBrightness(LightLayer.BLOCK, feet),
            hostileNear = ShelterTool.nearestHostile(agent, HOSTILES_RADIUS) != null,
            playerCompanionNear = companionNear,
            followingPlayer = action == "followPlayer",
            health = player.health,
            weaponScore = agent.inventoryOps.bestWeaponScore(),
            armor = player.armorValue,
            hasShield = hasShield,
            busy = agent.actionManager.isBusy || agent.currentDirective != null,
            safeOrHandling = agent.sheltered || player.isSleeping || action in NIGHT_ACTIONS,
            playstyle = agent.activePlaystyle(),
        )
    }

    private fun nearestKnownShelter(agent: Agent, here: BlockPos): BlockPos? {
        val dim = agent.currentDimension()
        val maxSq = if (agent.activePlaystyle() == Playstyle.CHILL) CHILL_HOME_RANGE_SQ else HOME_RANGE_SQ
        val candidates = KNOWN_SHELTERS.mapNotNull { agent.memoryBank.recallInDimension(it, dim) } +
            listOfNotNull(agent.memoryBank.world.home()?.takeIf { it.pos.dimension == dim }?.pos?.let { BlockPos(it.x, it.y, it.z) })
        return candidates
            .filter { pos ->
                val d = pos.distSqr(here)
                d in 16.0..maxSq
            }
            .minByOrNull { it.distSqr(here) }
    }

    private fun duskFacts(agent: Agent, ctx: NightContext): String {
        val player = agent.client.player ?: return "(not connected)"
        val world = agent.client.level ?: return "(not connected)"
        val stacks = player.inventory.nonEmptyStacks().map { it.value }
        val bed = stacks.firstOrNull { it.`is`(ItemTags.BEDS) }?.let { "carried" }
            ?: agent.worldReader.findNearestBlockWhere(32) { it.`is`(BlockTags.BEDS) }?.let { p ->
                "at (${p.x}, ${p.y}, ${p.z}), ${sqrt(p.distSqr(player.blockPosition())).toInt()} blocks away"
            } ?: "none within 32 blocks"
        val blocks = agent.building.shelterBlocks().sumOf { it.second }
        val torches = agent.inventoryOps.countItem(Identifier.parse("torch"))
        val food = stacks.filter { it.get(DataComponents.FOOD) != null }.sumOf { it.count }
        val objective = agent.currentDirective?.objective ?: agent.goalManager.getActiveGoal()?.description ?: "none"
        val hostile = ShelterTool.nearestHostile(agent, HOSTILES_RADIUS, visibleOnly = agent.fairPlay)
            ?.let { (type, d) -> "a $type ${d.toInt()} blocks away" } ?: if (agent.fairPlay) "none in sight" else "none within ${HOSTILES_RADIUS.toInt()} blocks"
        val home = nearestKnownShelter(agent, player.blockPosition())
            ?.let { p -> "(${p.x}, ${p.y}, ${p.z}), ${sqrt(p.distSqr(player.blockPosition())).toInt()} blocks away" }
            ?: "none nearby"
        return "time ${ctx.timeOfDay % 24_000}, difficulty ${world.difficulty.name.lowercase()}, weather ${agent.worldReader.getWeather()}, " +
            "block light ${ctx.blockLight}, posture ${ctx.playstyle.wire}. Nearest hostile: $hostile. Bed: $bed. Saved home/shelter: $home. " +
            "Shelter blocks: $blocks. Torches: $torches. Food items: $food. " +
            "Health ${player.health.toInt()}/${player.maxHealth.toInt()}, armor ${player.armorValue}, food ${player.foodData.foodLevel}/20. " +
            "Under open sky: ${if (ctx.openSky) "yes" else "no"}. Companion nearby: ${if (ctx.playerCompanionNear) "yes" else "no"}. " +
            "Current objective: $objective."
    }
}
