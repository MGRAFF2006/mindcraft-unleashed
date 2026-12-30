package org.mindcraftce.mindcraftUnleashed.client.skills

import baritone.api.BaritoneAPI
import baritone.api.IBaritone
import baritone.api.cache.IWaypoint
import baritone.api.cache.Waypoint
import baritone.api.event.events.TickEvent
import baritone.api.event.listener.AbstractGameEventListener
import baritone.api.pathing.goals.*
import baritone.api.schematic.ISchematic
import baritone.api.utils.BetterBlockPos
import baritone.api.utils.BlockOptionalMeta
import baritone.api.utils.BlockOptionalMetaLookup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.slf4j.LoggerFactory
import java.io.File
import java.util.function.Consumer
import kotlin.math.abs

private const val PROGRESS_POLL_MS = 1000L
private const val SCAN_THROTTLE_MS = 1000L
private const val NEW_GROUND_REVISIT_MS = 60_000L

enum class PathResult {
    SUCCESS, TIMEOUT, FAILED, NO_BARITONE, CANCELLED,
    TOO_FAR
}

enum class StopKind { HAZARD, STOPPED, REPLACED, DISCONNECT, STALLED }

data class StopCause(
    val kind: StopKind,
    val detail: String,
    val pos: BlockPos? = null,
    val atMs: Long = System.currentTimeMillis(),
    val lava: Boolean = false,
) {
    // Keep the anchor and climb information for avoidance, but never pass a hidden
    // location to a tool through its text or blocker.
    internal fun forTools(fairPlay: Boolean): StopCause =
        if (fairPlay && kind == StopKind.HAZARD && pos != null) copy(detail = NEARBY_HAZARD) else this
}

private const val NEARBY_HAZARD = "nearby hazard"

data class PathOutcome(
    val result: PathResult,
    val cause: StopCause? = null
)

data class PathStatus(
    val isPathing: Boolean,
    val goal: String?,
    val processName: String?,
    val estimatedSecondsRemaining: Double?
)

internal class TargetFailures {
    private data class FailedTarget(var count: Int, var lastMs: Long)
    private val failedTargets = HashMap<Long, FailedTarget>()
    private val failTargetTtlMs = 120_000L

    fun record(pos: BlockPos, result: PathResult, deferSuccess: Boolean = false) = synchronized(failedTargets) {
        if (deferSuccess && result == PathResult.SUCCESS) return@synchronized
        val key = pos.asLong()
        val now = System.currentTimeMillis()
        when (result) {
            PathResult.SUCCESS -> failedTargets.remove(key)
            PathResult.FAILED, PathResult.TIMEOUT -> {
                val e = failedTargets[key]
                if (e == null || now - e.lastMs > failTargetTtlMs) {
                    failedTargets[key] = FailedTarget(1, now)
                } else {
                    e.count++
                    e.lastMs = now
                }
            }
            else -> {}
        }
    }

    fun count(pos: BlockPos): Int = synchronized(failedTargets) {
        val key = pos.asLong()
        val e = failedTargets[key] ?: return 0
        if (System.currentTimeMillis() - e.lastMs > failTargetTtlMs) {
            failedTargets.remove(key)
            return 0
        }
        return e.count
    }

    fun clear() = synchronized(failedTargets) { failedTargets.clear() }
}

// all baritone calls on the main thread (off thread can deadlock the client)
class Navigation @JvmOverloads constructor(
    private val client: Minecraft,
    private val fairPlay: () -> Boolean = { false },
    internal val canTrack: (Entity) -> Boolean = { true }
) {
    private val logger = LoggerFactory.getLogger("MindcraftNav")

    private var _baritone: IBaritone? = null
    private var listenerRegistered = false

    val baritone: IBaritone?
        get() {
            if (_baritone == null) {
                try {
                    _baritone = BaritoneAPI.getProvider().primaryBaritone
                } catch (e: Throwable) {
                    logger.warn("Baritone unavailable: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            if (_baritone != null && !listenerRegistered) registerTickListener()
            return _baritone
        }

    val isAvailable: Boolean get() = baritone != null

    internal fun canBreakOut() = isAvailable && runCatching { BaritoneAPI.getSettings().allowBreak.value == true }
        .getOrDefault(false)

    @Volatile var maxTravelBlocks: Int = DEFAULT_MAX_TRAVEL_BLOCKS

    @Volatile private var activeDeferred: CompletableDeferred<PathOutcome>? = null
    @Volatile private var activeCheck: (() -> Boolean)? = null
    @Volatile private var activeFailFast: (() -> PathResult?)? = null

    internal val hazardAborts = HazardAbortGuard()

    // last tick with progress, drives the idle timeout so long trips don't time out
    @Volatile private var lastProgressMs = 0L

    private val newGround = NewGroundTracker(NEW_GROUND_REVISIT_MS)

    // "can't find a path" lines in a row (reset while pathing) to fail fast on unreachable targets
    @Volatile private var unreachableHits: Int = 0
    private val unreachableLimit = 5

    val sawUnreachable: Boolean get() = unreachableHits > 0

    private val targetFailures = TargetFailures()

    fun recordTargetResult(pos: BlockPos, result: PathResult) = targetFailures.record(pos, result)

    fun recentFailCount(pos: BlockPos): Int = targetFailures.count(pos)

    fun forgetFailedTargets(keepHazards: Boolean = false) {
        targetFailures.clear()
        if (!keepHazards) hazardAborts.clear()
    }

    fun recordYHazardAbort(targetY: Int, startY: Int, finalPos: BlockPos, cause: StopCause) {
        val anchor = cause.pos ?: finalPos
        hazardAborts.recordYAbort(targetY, startY, anchor, cause.detail, cause.atMs)
    }

    fun recentYHazardAbort(targetY: Int, current: BlockPos): HazardAbortGuard.YAbort? =
        hazardAborts.recentYAbort(targetY, current)

    fun recordBlockHazardAbort(target: BlockPos, finalPos: BlockPos, cause: StopCause) {
        val anchor = cause.pos ?: finalPos
        hazardAborts.recordBlockAbort(target, anchor, cause.detail, cause.atMs)
    }

    fun recentBlockHazardAbort(target: BlockPos, current: BlockPos): HazardAbortGuard.BlockAbort? =
        hazardAborts.recentBlockAbort(target, current)

    private fun registerTickListener() {
        val b = _baritone ?: return
        listenerRegistered = true
        b.gameEventHandler.registerEventListener(object : AbstractGameEventListener {
            override fun onTick(event: TickEvent) {
                val deferred = activeDeferred ?: return
                try {
                    // travel has to move to count, mine/build/farm can stand still
                    if (_baritone?.pathingBehavior?.isPathing == true) {
                        unreachableHits = 0
                        if (isMovementProcessActive()) {
                            val cur = client.player?.blockPosition()
                            val now = System.currentTimeMillis()
                            if (cur == null || newGround.visit(cur.x, cur.y, cur.z, now)) lastProgressMs = now
                        } else {
                            lastProgressMs = System.currentTimeMillis()
                        }
                    }

                    activeFailFast?.invoke()?.let { early ->
                        activeCheck = null
                        activeFailFast = null
                        activeDeferred = null
                        try { _baritone?.pathingBehavior?.cancelEverything() } catch (e: Exception) {
                            logger.debug("Baritone cancel on fail-fast failed: ${e.message}")
                        }
                        deferred.complete(PathOutcome(early))
                        return
                    }

                    val check = activeCheck ?: return
                    if (!check()) {
                        activeCheck = null
                        activeFailFast = null
                        activeDeferred = null
                        deferred.complete(PathOutcome(PathResult.SUCCESS))
                    }
                } catch (e: Exception) {
                    logger.debug("Baritone tick listener failed: ${e.message}")
                }
            }
        })
        logger.info("Baritone tick listener registered")
    }

    private fun isMovementProcessActive(): Boolean {
        val b = _baritone ?: return false
        return try {
            b.customGoalProcess.isActive || b.getToBlockProcess.isActive || b.exploreProcess.isActive
        } catch (_: Exception) { false }
    }

    suspend fun awaitCompletion(
        isStillActive: () -> Boolean,
        idleTimeoutMs: Long,
        failFast: (() -> PathResult?)? = null
    ): PathResult = awaitCompletionOutcome(isStillActive, idleTimeoutMs, failFast).result

    private suspend fun awaitCompletionOutcome(
        isStillActive: () -> Boolean,
        idleTimeoutMs: Long,
        failFast: (() -> PathResult?)? = null
    ): PathOutcome {
        activeDeferred?.complete(PathOutcome(PathResult.CANCELLED, StopCause(StopKind.REPLACED, "replaced by a newer navigation request")))
        val deferred = CompletableDeferred<PathOutcome>()
        activeCheck = isStillActive
        activeFailFast = failFast
        lastProgressMs = System.currentTimeMillis()
        activeDeferred = deferred
        try {
            while (true) {
                withTimeoutOrNull(PROGRESS_POLL_MS) { deferred.await() }?.let { return it }
                if (System.currentTimeMillis() - lastProgressMs >= idleTimeoutMs) return PathOutcome(PathResult.TIMEOUT)
            }
        } finally {
            // a newer op might have replaced the active deferred
            if (activeDeferred === deferred) {
                activeCheck = null
                activeFailFast = null
                activeDeferred = null
            }
        }
    }

    fun madeProgressWithin(withinMs: Long): Boolean =
        lastProgressMs != 0L && System.currentTimeMillis() - lastProgressMs <= withinMs

    private suspend fun runProcess(
        timeoutMs: Long,
        start: (IBaritone) -> Unit,
        isActive: (IBaritone) -> Boolean,
        leashed: Boolean = false,
        earlyComplete: (() -> PathResult?)? = null
    ): PathResult = runProcessOutcome(timeoutMs, start, isActive, leashed, earlyComplete).result

    private suspend fun runProcessOutcome(
        timeoutMs: Long,
        start: (IBaritone) -> Unit,
        isActive: (IBaritone) -> Boolean,
        leashed: Boolean = false,
        earlyComplete: (() -> PathResult?)? = null
    ): PathOutcome {
        val b = baritone ?: return PathOutcome(PathResult.NO_BARITONE)
        unreachableHits = 0
        val player = client.player ?: return PathOutcome(PathResult.CANCELLED, StopCause(StopKind.DISCONNECT, "not connected"))
        val origin = player.blockPosition()
        val leash = maxTravelBlocks

        onMainThread {
            try { start(b) } catch (e: Exception) {
                logger.warn("Baritone process start failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        val check: (() -> PathResult?)? = if (!leashed) earlyComplete else ({
            if (beyondLeash(origin, player.blockPosition(), leash)) PathResult.TOO_FAR else earlyComplete?.invoke()
        })
        val outcome = awaitProcessCompletionOutcome(b, timeoutMs, isActive, check)
        // disconnect/world unload = cancelled, not arrived
        return if (outcome.result == PathResult.SUCCESS && client.player !== player) {
            PathOutcome(PathResult.CANCELLED, StopCause(StopKind.DISCONNECT, "player disconnected or changed dimension"))
        } else outcome
    }

    private suspend fun awaitProcessCompletion(
        b: IBaritone,
        timeoutMs: Long,
        isActive: (IBaritone) -> Boolean,
        earlyComplete: (() -> PathResult?)? = null
    ): PathResult = awaitProcessCompletionOutcome(b, timeoutMs, isActive, earlyComplete).result

    private suspend fun awaitProcessCompletionOutcome(
        b: IBaritone,
        timeoutMs: Long,
        isActive: (IBaritone) -> Boolean,
        earlyComplete: (() -> PathResult?)? = null
    ): PathOutcome {
        var activated = false
        val activateDeadline = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < activateDeadline) {
            delay(100)
            if (onMainThread { active(b, isActive) }) {
                activated = true
                break
            }
        }
        if (!activated) return PathOutcome(PathResult.FAILED)

        val outcome = awaitCompletionOutcome(
            { active(b, isActive) },
            timeoutMs,
            failFast = {
                if (unreachableHits >= unreachableLimit) PathResult.FAILED
                else earlyComplete?.invoke()
            }
        )
        if (outcome.result == PathResult.TIMEOUT) stop()
        return outcome
    }

    private fun active(b: IBaritone, isActive: (IBaritone) -> Boolean): Boolean = try {
        isActive(b) || b.pathingBehavior.isPathing
    } catch (_: Exception) { false }

    fun isWithinReach(pos: BlockPos, range: Double = 4.5): Boolean {
        val p = client.player ?: return false
        return p.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) <= range * range
    }

    suspend fun goTo(pos: BlockPos, timeoutMs: Long = 60_000): PathResult =
        goToOutcome(pos, timeoutMs).result

    suspend fun goToOutcome(pos: BlockPos, timeoutMs: Long = 60_000): PathOutcome =
        approachBlock(pos, deferSuccess = false, timeoutMs = timeoutMs)

    internal suspend fun finishApproach(
        pos: BlockPos, radius: Int = 0, timeoutMs: Long = 3_000, ready: () -> Boolean
    ): PathOutcome {
        val b = baritone ?: return PathOutcome(PathResult.NO_BARITONE)
        val started = onMainThread {
            if (!ready()) return@onMainThread false
            unreachableHits = 0
            b.customGoalProcess.setGoalAndPath(if (radius > 0) GoalNear(pos, radius) else GoalBlock(pos))
            true
        }
        if (!started) return PathOutcome(PathResult.CANCELLED)
        return awaitProcessCompletionOutcome(b, timeoutMs, { it.customGoalProcess.isActive })
    }

    // The coordinate tool must verify the final position before recording a success.
    internal suspend fun approachBlock(pos: BlockPos, deferSuccess: Boolean, timeoutMs: Long = 60_000): PathOutcome {
        if (client.player?.blockPosition() == pos) return PathOutcome(PathResult.SUCCESS)
        val outcome = runProcessOutcome(timeoutMs, { it.customGoalProcess.setGoalAndPath(GoalBlock(pos)) }, { it.customGoalProcess.isActive })
            .ifNoBaritone { PathOutcome(fallbackWalk(pos)) }
        targetFailures.record(pos, outcome.result, deferSuccess)
        return outcome
    }

    suspend fun goNear(pos: BlockPos, range: Int, timeoutMs: Long = 60_000): PathResult =
        goNearOutcome(pos, range, timeoutMs).result

    suspend fun goNearOutcome(pos: BlockPos, range: Int, timeoutMs: Long = 60_000): PathOutcome {
        if (isWithinReach(pos, range.toDouble())) return PathOutcome(PathResult.SUCCESS)
        val outcome = runProcessOutcome(timeoutMs, { it.customGoalProcess.setGoalAndPath(GoalNear(pos, range)) }, { it.customGoalProcess.isActive })
            .ifNoBaritone { PathOutcome(fallbackWalk(pos)) }
        val final = reinterpretIfArrived(outcome.result, pos, range.toDouble())
        recordTargetResult(pos, final)
        return outcome.copy(result = final)
    }

    suspend fun goToGetBlock(pos: BlockPos, timeoutMs: Long = 60_000, totalMs: Long = GET_TO_BLOCK_MAX_MS): PathResult =
        goToGetBlockOutcome(pos, timeoutMs, totalMs).result

    suspend fun goToGetBlockOutcome(pos: BlockPos, timeoutMs: Long = 60_000, totalMs: Long = GET_TO_BLOCK_MAX_MS): PathOutcome {
        // baritone won't start for a goal that's already reached, which would look like FAILED
        if (isWithinReach(pos)) return PathOutcome(PathResult.SUCCESS)
        val guard = NetProgressGuard(totalMs, NO_GAIN_WINDOW_MS, MIN_GAIN_BLOCKS, System.currentTimeMillis())
        val outcome = runProcessOutcome(timeoutMs, { it.customGoalProcess.setGoalAndPath(GoalGetToBlock(pos)) }, { it.customGoalProcess.isActive }) {
            client.player?.let { guard.check(System.currentTimeMillis(), Math.sqrt(it.blockPosition().distSqr(pos))) }
        }.ifNoBaritone { PathOutcome(fallbackWalk(pos)) }
        val final = reinterpretIfArrived(outcome.result, pos, 4.5)
        recordTargetResult(pos, final)
        return outcome.copy(result = final)
    }

    private fun reinterpretIfArrived(result: PathResult, pos: BlockPos, range: Double): PathResult =
        if ((result == PathResult.FAILED || result == PathResult.TIMEOUT) && isWithinReach(pos, range))
            PathResult.SUCCESS else result

    // starts a path for a moment to read the segment length, null if nothing computes in time
    suspend fun measureTravelBlocks(pos: BlockPos): Double? {
        val b = baritone ?: return null
        try {
            onMainThread { b.customGoalProcess.setGoalAndPath(GoalGetToBlock(pos)) }
            val deadline = System.currentTimeMillis() + 2500
            while (System.currentTimeMillis() < deadline) {
                delay(100)
                val measured = onMainThread {
                    val pathOpt = b.pathingBehavior.path
                    if (!pathOpt.isPresent) null
                    // partial segment means the real path is longer
                    else if (pathOpt.get().dest.distSqr(pos) <= 9.0) pathOpt.get().length().toDouble()
                    else Double.MAX_VALUE
                }
                if (measured != null) return measured
            }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("measureTravelBlocks failed: ${e.javaClass.simpleName}: ${e.message}")
            return null
        } finally {
            cleanup { onMainThread { try { b.pathingBehavior.cancelEverything() } catch (_: Exception) {} } }
        }
    }

    suspend fun goToYLevel(y: Int, timeoutMs: Long = 60_000): PathResult =
        goToYLevelOutcome(y, timeoutMs).result

    suspend fun goToYLevelOutcome(y: Int, timeoutMs: Long = 60_000): PathOutcome =
        runProcessOutcome(timeoutMs, { it.customGoalProcess.setGoalAndPath(GoalYLevel(y)) }, { it.customGoalProcess.isActive })

    suspend fun goToWaypoint(name: String, timeoutMs: Long = 120_000): PathResult =
        goToWaypointOutcome(name, timeoutMs).result

    suspend fun goToWaypointOutcome(name: String, timeoutMs: Long = 120_000): PathOutcome {
        val wp = getWaypoints().find { it.name.equals(name, ignoreCase = true) }
            ?: return PathOutcome(PathResult.FAILED)
        val loc = wp.location
        return goToOutcome(BlockPos(loc.x, loc.y, loc.z), timeoutMs)
    }

    suspend fun mine(blockName: String, count: Int, timeoutMs: Long = 300_000): PathResult =
        mineMultiple(listOf(blockName), count, timeoutMs)

    suspend fun mineOutcome(blockName: String, count: Int, timeoutMs: Long = 300_000): PathOutcome =
        mineMultipleOutcome(listOf(blockName), count, timeoutMs)

    // baritone's mine quantity is a total held target so add what we hold
    suspend fun mineMultiple(blockNames: List<String>, count: Int, timeoutMs: Long = 300_000): PathResult =
        mineMultipleOutcome(blockNames, count, timeoutMs).result

    suspend fun mineMultipleOutcome(blockNames: List<String>, count: Int, timeoutMs: Long = 300_000): PathOutcome {
        // Baritone's mine process searches chunk data independently of WorldReader.
        if (fairPlay()) return PathOutcome(PathResult.FAILED)
        val filter = blockLookup(blockNames) ?: return PathOutcome(PathResult.FAILED)
        return runProcessOutcome(timeoutMs, { b ->
            val held = client.player?.inventory?.nonEmptyStacks()
                ?.filter { it.index < Inventory.INVENTORY_SIZE && filter.has(it.value) }
                ?.sumOf { it.value.count } ?: 0
            if (!fairPlay()) b.mineProcess.mine(mineQuantity(held, count), filter)
        }, { it.mineProcess.isActive }, leashed = true)
    }

    private suspend fun blockLookup(blockNames: List<String>): BlockOptionalMetaLookup? =
        withContext(Dispatchers.Default) {
            try {
                BlockOptionalMetaLookup(*blockNames.toTypedArray())
            } catch (e: Exception) {
                logger.warn("Baritone block lookup for $blockNames failed: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
        }

    // BlockOptionalMeta joins a future on the client executor so on the
    // render thread it deadlocks. warm it off thread once at startup
    suspend fun warmRegistry() {
        withContext(Dispatchers.Default) {
            try {
                BlockOptionalMeta("stone")
            } catch (e: Exception) {
                logger.warn("Baritone drop warm-up for 'stone' failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    suspend fun farm(radius: Int, timeoutMs: Long = 300_000): PathResult =
        if (fairPlay()) PathResult.FAILED else runProcess(timeoutMs, { if (!fairPlay()) it.farmProcess.farm(radius) }, { it.farmProcess.isActive })

    suspend fun buildSchematic(
        name: String,
        schematic: ISchematic,
        origin: BlockPos,
        timeoutMs: Long = 600_000
    ): PathResult {
        // catch stalled builds where baritone is stuck on a block it can't place
        val level = client.level ?: return PathResult.CANCELLED
        val cells = buildList {
            for (x in 0 until schematic.widthX()) {
                for (y in 0 until schematic.heightY()) {
                    for (z in 0 until schematic.lengthZ()) {
                        add(origin.offset(x, y, z))
                    }
                }
            }
        }
        val before = cells.map { level.getBlockState(it) }
        val guard = NetProgressGuard(timeoutMs, BUILD_NO_PROGRESS_MS, 1.0, System.currentTimeMillis())
        var lastCount = 0L
        var changed = 0
        return runProcess(timeoutMs, { it.builderProcess.build(name, schematic, origin) }, { it.builderProcess.isActive }) {
            val now = System.currentTimeMillis()
            if (now - lastCount >= 2_000) {
                lastCount = now
                changed = cells.indices.count { level.getBlockState(cells[it]) !== before[it] }
            }
            guard.check(now, -changed.toDouble())
        }
    }

    suspend fun buildFile(
        name: String,
        file: File,
        origin: BlockPos,
        timeoutMs: Long = 600_000
    ): PathResult {
        val b = baritone ?: return PathResult.NO_BARITONE
        unreachableHits = 0
        val started = onMainThread {
            try {
                b.builderProcess.build(name, file, origin)
            } catch (e: Exception) {
                logger.warn("Baritone build(file) failed: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
        }
        if (!started) return PathResult.FAILED
        return awaitProcessCompletion(b, timeoutMs, { it.builderProcess.isActive })
    }

    suspend fun approxPlaceable(): List<BlockState> {
        val b = baritone ?: return emptyList()
        return onMainThread {
            try {
                b.builderProcess.approxPlaceable ?: emptyList()
            } catch (e: Exception) {
                logger.debug("approxPlaceable failed: ${e.message}")
                emptyList()
            }
        }
    }

    // use GoalXZ instead of baritone's exploreProcess since that circles over open water
    suspend fun explore(x: Int, z: Int, timeoutMs: Long = 120_000): PathResult = exploreUntilFound(x, z, timeoutMs) { false }

    suspend fun exploreOutcome(x: Int, z: Int, timeoutMs: Long = 120_000): PathOutcome =
        exploreUntilFoundOutcome(x, z, timeoutMs) { false }

    // found runs on main thread (throttled to SCAN_THROTTLE_MS), SUCCESS when true
    suspend fun exploreUntilFound(
        x: Int,
        z: Int,
        timeoutMs: Long = 120_000,
        found: () -> Boolean
    ): PathResult = exploreUntilFoundOutcome(x, z, timeoutMs, found).result

    suspend fun exploreUntilFoundOutcome(
        x: Int,
        z: Int,
        timeoutMs: Long = 120_000,
        found: () -> Boolean
    ): PathOutcome {
        var lastScanMs = 0L
        val guard = NetProgressGuard(Long.MAX_VALUE, NO_GAIN_WINDOW_MS, MIN_GAIN_BLOCKS, System.currentTimeMillis())
        return runProcessOutcome(
            timeoutMs,
            { it.customGoalProcess.setGoalAndPath(GoalXZ(x, z)) },
            { it.customGoalProcess.isActive },
            leashed = true,
            earlyComplete = {
                val now = System.currentTimeMillis()
                val p = client.player
                guard.check(now, p?.let { Math.hypot(it.x - x, it.z - z) }) ?: if (now - lastScanMs >= SCAN_THROTTLE_MS) {
                    lastScanMs = now
                    if (runCatching { found() }.getOrDefault(false)) PathResult.SUCCESS else null
                } else null
            }
        )
    }

    suspend fun follow(entity: Entity, timeoutMs: Long = 300_000): PathResult =
        runProcess(timeoutMs, { it.followProcess.follow { e -> e.id == entity.id && canTrack(e) } }, { it.followProcess.isActive })

    fun stopFollowing() {
        try { _baritone?.followProcess?.cancel() } catch (_: Exception) {}
    }

    suspend fun elytraTo(pos: BlockPos, timeoutMs: Long = 300_000): PathResult {
        if (baritone == null) return PathResult.NO_BARITONE
        if (!isElytraReady) return PathResult.FAILED
        return runProcess(timeoutMs, { it.elytraProcess.pathTo(pos) }, { it.elytraProcess.isActive })
    }

    val isElytraReady: Boolean
        get() = try { _baritone?.elytraProcess?.isLoaded ?: false } catch (_: Exception) { false }

    fun stop(cause: StopCause? = null) {
        val effective = cause ?: StopCause(StopKind.STOPPED, "stopped")
        activeDeferred?.complete(PathOutcome(PathResult.CANCELLED, effective.forTools(fairPlay())))
        activeCheck = null
        activeFailFast = null
        activeDeferred = null
        client.execute {
            try { _baritone?.pathingBehavior?.cancelEverything() } catch (_: Exception) {}
        }
    }

    val isPathing: Boolean
        get() = try { _baritone?.pathingBehavior?.isPathing ?: false } catch (_: Exception) { false }

    fun getStatus(): PathStatus {
        val b = _baritone ?: return PathStatus(false, null, null, null)
        return try {
            PathStatus(
                isPathing = b.pathingBehavior.isPathing,
                goal = try { b.pathingBehavior.goal?.toString() } catch (_: Exception) { null },
                processName = when {
                    b.customGoalProcess.isActive -> "customGoal"
                    b.mineProcess.isActive -> "mine"
                    b.followProcess.isActive -> "follow"
                    b.exploreProcess.isActive -> "explore"
                    b.getToBlockProcess.isActive -> "getToBlock"
                    b.farmProcess.isActive -> "farm"
                    b.builderProcess.isActive -> "builder"
                    b.elytraProcess.isActive -> "elytra"
                    else -> null
                },
                estimatedSecondsRemaining = try {
                    b.pathingBehavior.estimatedTicksToGoal().map { it / 20.0 }.orElse(null)
                } catch (_: Exception) { null }
            )
        } catch (_: Exception) { PathStatus(false, null, null, null) }
    }

    fun setWaypoint(name: String): Boolean {
        val b = _baritone ?: return false
        val player = client.player ?: return false
        return try {
            b.worldProvider.currentWorld?.waypoints?.addWaypoint(
                Waypoint(name, IWaypoint.Tag.USER, BetterBlockPos(player.blockPosition()))
            )
            true
        } catch (e: Exception) {
            logger.debug("setWaypoint('$name') failed: ${e.message}")
            false
        }
    }

    fun getWaypoints(): List<IWaypoint> {
        val b = _baritone ?: return emptyList()
        return try {
            val wps = b.worldProvider.currentWorld?.waypoints ?: return emptyList()
            IWaypoint.Tag.entries.flatMap { wps.getByTag(it).toList() }
        } catch (e: Exception) {
            logger.debug("getWaypoints failed: ${e.message}")
            emptyList()
        }
    }

    fun configureBaritone(
        allowSprint: Boolean = true,
        allowParkour: Boolean = true,
        allowBreak: Boolean = true,
        allowPlace: Boolean = true,
        avoidance: Boolean = true,
        mineScanDroppedItems: Boolean = true
    ) {
        try {
            val s = BaritoneAPI.getSettings()

            // baritone chat goes to our logger: no chat spam and the agent never sees it as chat
            s.chatDebug.value = false
            s.logger.value = Consumer<Component> { text ->
                val msg = runCatching { text.string }.getOrNull()
                if (!msg.isNullOrBlank()) onBaritoneLog(msg)
            }
            runCatching {
                s.desktopNotifications.value = false
                s.notificationOnMineFail.value = false
                s.notificationOnPathComplete.value = false
                s.notificationOnFarmFail.value = false
                s.notificationOnExploreFinished.value = false
                s.notificationOnBuildFinished.value = false
            }

            s.allowSprint.value = allowSprint
            s.allowParkour.value = allowParkour
            s.allowBreak.value = allowBreak
            s.allowPlace.value = allowPlace
            s.avoidance.value = avoidance
            s.mineScanDroppedItems.value = mineScanDroppedItems
            s.mineGoalUpdateInterval.value = 20

            s.acceptableThrowawayItems.value.add(Items.WATER_BUCKET)
            s.allowBreakAnyway.value.add(Blocks.OBSIDIAN)

            // lily pads and vines trap the bot bobbing while baritone says it's pathing
            runCatching {
                val avoid = s.blocksToAvoid.value
                for (block in listOf(Blocks.LILY_PAD, Blocks.VINE)) {
                    if (block !in avoid) avoid.add(block)
                }
            }.onFailure { logger.debug("blocksToAvoid update skipped: ${it.message}") }

            s.freeLook.value = false
            s.blockFreeLook.value = false
            s.smoothLook.value = true
            s.smoothLookTicks.value = 5
            logger.info("Baritone settings configured")
        } catch (e: Exception) {
            logger.warn("Failed to configure Baritone: ${e.message}")
        }
    }

    fun configureDangerAvoidance() {
        try {
            val s = BaritoneAPI.getSettings()
            s.avoidance.value = true
            s.mobAvoidanceRadius.value = 8
            s.mobAvoidanceCoefficient.value = 1.5
            s.mobSpawnerAvoidanceRadius.value = 16
            s.mobSpawnerAvoidanceCoefficient.value = 2.0
        } catch (e: Exception) {
            logger.warn("Failed to configure Baritone danger avoidance: ${e.message}")
        }
    }

    fun configureElytra() {
        try {
            val s = BaritoneAPI.getSettings()
            s.elytraConserveFireworks.value = true
            s.elytraFreeLook.value = false
            s.elytraSmoothLook.value = true
        } catch (e: Exception) {
            logger.warn("Failed to configure Baritone elytra settings: ${e.message}")
        }
    }

    // stops baritone filling lava/water sources while pathing around a pool
    suspend fun <T> preservingFluids(block: suspend () -> T): T {
        val previous = onMainThread {
            runCatching {
                val setting = BaritoneAPI.getSettings().allowPlaceInFluidsSource
                setting.value.also { setting.value = false }
            }.getOrNull()
        }
        return try {
            block()
        } finally {
            if (previous != null) {
                cleanup {
                    onMainThread {
                        runCatching { BaritoneAPI.getSettings().allowPlaceInFluidsSource.value = previous }
                    }
                }
            }
        }
    }

    private fun onBaritoneLog(msg: String) {
        logger.debug("Baritone: {}", msg)
        if (msg.contains("Unable to find any path", ignoreCase = true) ||
            msg.contains("blacklisting presumably unreachable", ignoreCase = true) ||
            msg.contains("No path to", ignoreCase = true)
        ) {
            unreachableHits++
        }
    }

    fun describeFailure(result: PathResult, subject: String, cause: StopCause? = null): String = when (result) {
        PathResult.SUCCESS -> "Reached $subject"
        PathResult.NO_BARITONE -> "Pathfinding (Baritone) isn't available right now."
        PathResult.CANCELLED -> when (cause?.kind) {
            StopKind.HAZARD -> "Pathing to $subject was stopped for safety (${cause.detail}). " +
                "Move away from the hazard or pick a different route instead of repeating the same call."
            StopKind.DISCONNECT -> "Pathing to $subject was interrupted (${cause.detail})."
            else -> "Pathing to $subject was interrupted (a higher-priority action, a stop request or a disconnect)."
        }
        PathResult.TOO_FAR -> "Stopped: going for $subject took me over $maxTravelBlocks blocks from where I started, and none was " +
            "closer. Craft or place what you need here, or travel to a known spot deliberately (goToBlock with coordinates)."
        PathResult.TIMEOUT ->
            "Couldn't reach $subject in time: it's very far or hard to get to. Move closer, clear the route, or pick a nearer target."
        PathResult.FAILED ->
            if (sawUnreachable)
                "Can't reach $subject: no path to it exists. It's blocked off (across water/lava, walled in, " +
                    "floating, or behind blocks I'm not allowed to break). Clear a path, get closer, or pick a different $subject."
            else
                "No reachable $subject nearby: it may not exist within range, or every route is blocked. " +
                    "Move to a new area, or scan/find it first."
    }

    private inline fun PathOutcome.ifNoBaritone(block: () -> PathOutcome): PathOutcome =
        if (result == PathResult.NO_BARITONE) block() else this

    private suspend fun fallbackWalk(target: BlockPos): PathResult {
        val player = client.player ?: return PathResult.NO_BARITONE
        val start = System.currentTimeMillis()
        try {
            while (System.currentTimeMillis() - start < 10_000 && player.blockPosition().distManhattan(target) > 2) {
                onMainThread {
                    player.yRot = yawToward((target.x - player.blockPosition().x).toDouble(), (target.z - player.blockPosition().z).toDouble())
                    client.options.keyUp.isDown = true
                    client.options.keyJump.isDown = player.horizontalCollision
                }
                delay(100)
            }
        } finally {
            cleanup { onMainThread { client.options.releaseMovementKeys() } }
        }
        return PathResult.NO_BARITONE
    }

    companion object {
        const val GET_TO_BLOCK_MAX_MS = 180_000L
        const val BUILD_NO_PROGRESS_MS = 60_000L
        const val NO_GAIN_WINDOW_MS = 45_000L
        const val MIN_GAIN_BLOCKS = 2.0
        const val DEFAULT_MAX_TRAVEL_BLOCKS = 256

        internal fun beyondLeash(origin: BlockPos, current: BlockPos, limit: Int): Boolean {
            if (limit <= 0) return false
            val dx = (current.x - origin.x).toLong()
            val dz = (current.z - origin.z).toLong()
            return dx * dx + dz * dz > limit.toLong() * limit
        }

        internal fun mineQuantity(held: Int, more: Int): Int =
            (held.toLong() + more).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}

// recently visited blocks so circling or bobbing doesn't reset the idle timer
internal class NewGroundTracker(private val revisitMs: Long) {
    private val lastVisit = LinkedHashMap<Long, Long>()

    @Synchronized
    fun visit(x: Int, y: Int, z: Int, nowMs: Long): Boolean {
        val it = lastVisit.entries.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().value < revisitMs) break
            it.remove()
        }
        val key = (x.toLong() and 0x3FFFFFF shl 38) or (z.toLong() and 0x3FFFFFF shl 12) or (y.toLong() and 0xFFF)
        val fresh = lastVisit.remove(key) == null
        lastVisit[key] = nowMs
        return fresh
    }
}

internal class NetProgressGuard(
    private val totalMs: Long,
    private val windowMs: Long,
    private val minGain: Double,
    private val startMs: Long
) {
    private var best = Double.POSITIVE_INFINITY
    private var bestAtMs = -1L

    fun check(nowMs: Long, distance: Double?): PathResult? {
        if (nowMs - startMs >= totalMs) return PathResult.TIMEOUT
        if (distance == null) return null
        if (bestAtMs < 0 || distance <= best - minGain) {
            best = distance
            bestAtMs = nowMs
        }
        return if (nowMs - bestAtMs >= windowMs) PathResult.TIMEOUT else null
    }
}

// recent hazard-cancelled targets so the same doomed descent/path from here gets refused
class HazardAbortGuard(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    val yClearanceBlocks: Int = DEFAULT_Y_CLEARANCE,
    val blockClearanceBlocks: Int = DEFAULT_BLOCK_CLEARANCE,
) {
    data class YAbort(
        val targetY: Int,
        val direction: Int,
        val hazardPos: BlockPos,
        private val detail: String,
        val atMs: Long,
    ) {
        fun description(fairPlay: Boolean) = cooldownDescription(detail, hazardPos, fairPlay)
    }

    data class BlockAbort(
        val target: BlockPos,
        val hazardPos: BlockPos,
        private val detail: String,
        val atMs: Long,
    ) {
        fun description(fairPlay: Boolean) = cooldownDescription(detail, hazardPos, fairPlay)
    }

    private val yAborts = ArrayList<YAbort>()
    private var lastClimb: Pair<String, YAbort>? = null
    private val blockAborts = ArrayList<BlockAbort>()
    private data class MineAbort(
        val targets: Set<String>, val dimension: String, val from: BlockPos, val cause: StopCause,
        var triedInPlace: Boolean = false,
    )
    private val mineAborts = ArrayList<MineAbort>()

    // Baritone picks the vein. Changing only the quantity or order still asks for the same route.
    private fun mineTargets(names: List<String>) = names.map { it.removePrefix("minecraft:") }.toSet()

    internal fun recordMineOutcome(names: List<String>, dimension: String, from: BlockPos, outcome: PathOutcome) {
        val cause = when (outcome.result) {
            PathResult.TIMEOUT -> StopCause(StopKind.STALLED, "Mining timed out. Move to another source.", from)
            PathResult.CANCELLED -> outcome.cause ?: return
            else -> return
        }
        recordMineAbort(names, dimension, from, cause)
    }

    @Synchronized
    internal fun recordMineAbort(names: List<String>, dimension: String, from: BlockPos, cause: StopCause) {
        if (cause.pos == null || (cause.kind != StopKind.HAZARD && cause.kind != StopKind.STALLED)) return
        prune(cause.atMs)
        mineAborts.add(MineAbort(mineTargets(names), dimension, from.immutable(), cause))
    }

    @Synchronized
    internal fun recentMineAbort(
        names: List<String>, dimension: String, current: BlockPos, nowMs: Long = System.currentTimeMillis()
    ): StopCause? {
        prune(nowMs)
        val targets = mineTargets(names)
        return mineAborts.lastOrNull {
            it.dimension == dimension && it.targets == targets && it.from.distSqr(current) < 9.0
        }?.cause
    }

    // A route stall reports the player's feet. Never approach a hazard or keep felling logs over stuck drops.
    @Synchronized
    internal fun tryInPlaceOnce(cause: StopCause, current: BlockPos): Boolean {
        val abort = mineAborts.lastOrNull { it.cause === cause } ?: return false
        if (abort.triedInPlace || cause.pos != current || abort.from != current) return false
        abort.triedInPlace = true
        return true
    }

    @Synchronized
    fun recordYAbort(targetY: Int, startY: Int, hazardPos: BlockPos, detail: String, nowMs: Long = System.currentTimeMillis()) {
        prune(nowMs)
        val dir = (targetY - startY).let { d -> if (d == 0) (targetY - hazardPos.y) else d }.coerceIn(-1, 1)
        yAborts.removeIf { it.targetY == targetY && horizontalDistSq(it.hazardPos, hazardPos) <= 4 }
        yAborts.add(YAbort(targetY, dir, hazardPos, detail, nowMs))
    }

    // A worker can take longer than the refusal cooldown to relocate. Keep just the last
    // blocked ascent a little longer, to avoid taking the same staircase back to the lava.
    @Synchronized
    internal fun rememberClimb(dimension: String, targetY: Int, hazard: BlockPos, atMs: Long) {
        lastClimb = dimension to YAbort(targetY, 1, hazard.immutable(), "lava", atMs)
    }

    @Synchronized
    internal fun climbTarget(dimension: String, current: BlockPos, y: Int, now: Long): BlockPos? {
        val (where, abort) = lastClimb ?: return null
        if (where != dimension || now - abort.atMs !in 0..180_000L ||
            y <= current.y || y <= abort.hazardPos.y || current.y > abort.hazardPos.y + 1 ||
            abs(abort.hazardPos.y - current.y) > yClearanceBlocks) return null
        val distance = horizontalDistSq(abort.hazardPos, current)
        if (distance !in yClearanceBlocks.toLong() * yClearanceBlocks..48L * 48) return null
        return BlockPos(current.x, y, current.z)
    }

    @Synchronized
    fun recentYAbort(targetY: Int, current: BlockPos, nowMs: Long = System.currentTimeMillis()): YAbort? {
        prune(nowMs)
        val reqDir = (targetY - current.y).coerceIn(-1, 1)
        val clearSq = yClearanceBlocks.toLong() * yClearanceBlocks
        return yAborts.lastOrNull { abort ->
            horizontalDistSq(abort.hazardPos, current) < clearSq &&
                abs(abort.hazardPos.y - current.y) <= yClearanceBlocks &&
                (abort.targetY == targetY || (reqDir != 0 && reqDir == abort.direction))
        }
    }

    @Synchronized
    fun recordBlockAbort(target: BlockPos, hazardPos: BlockPos, detail: String, nowMs: Long = System.currentTimeMillis()) {
        prune(nowMs)
        blockAborts.removeIf { it.target.distManhattan(target) <= 2 }
        blockAborts.add(BlockAbort(target, hazardPos, detail, nowMs))
    }

    @Synchronized
    fun recentBlockAbort(target: BlockPos, current: BlockPos, nowMs: Long = System.currentTimeMillis()): BlockAbort? {
        prune(nowMs)
        val clearSq = blockClearanceBlocks.toLong() * blockClearanceBlocks
        return blockAborts.lastOrNull { abort ->
            abort.target.distManhattan(target) <= 2 &&
                horizontalDistSq(abort.hazardPos, current) < clearSq &&
                abs(abort.hazardPos.y - current.y) <= blockClearanceBlocks
        }
    }

    @Synchronized
    fun clear() {
        yAborts.clear()
        lastClimb = null
        blockAborts.clear()
        mineAborts.clear()
    }

    private fun prune(nowMs: Long) {
        yAborts.removeIf { nowMs - it.atMs > ttlMs }
        blockAborts.removeIf { nowMs - it.atMs > ttlMs }
        mineAborts.removeIf { nowMs - it.cause.atMs > ttlMs }
    }

    private fun horizontalDistSq(a: BlockPos, b: BlockPos): Long {
        val dx = (a.x - b.x).toLong()
        val dz = (a.z - b.z).toLong()
        return dx * dx + dz * dz
    }

    companion object {
        // Cooldowns survive a Fair play toggle, including details recorded in ordinary mode.
        private fun cooldownDescription(detail: String, pos: BlockPos, fairPlay: Boolean) =
            if (fairPlay) NEARBY_HAZARD else "$detail at (${pos.x}, ${pos.y}, ${pos.z})"

        const val DEFAULT_TTL_MS = 60_000L
        const val DEFAULT_Y_CLEARANCE = 12
        const val DEFAULT_BLOCK_CLEARANCE = 12
    }
}
