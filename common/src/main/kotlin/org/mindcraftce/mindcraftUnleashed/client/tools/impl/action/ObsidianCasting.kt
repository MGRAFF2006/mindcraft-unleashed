package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.LiquidBlockContainer
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidKind
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidLogistics
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidScoop
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianHold
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianTier
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacementCells
import org.mindcraftce.mindcraftUnleashed.client.skills.PortalProtection
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.skills.releaseMovementKeys
import org.mindcraftce.mindcraftUnleashed.client.skills.yawToward
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import kotlin.math.abs
import kotlin.math.sqrt

enum class MoldKind { SUNKEN, ABOVE_GROUND }

// rotatable 2-cell level trough: W_FRT | CAST | WATER | W_BCK at dy=0, walled on all 6 sides, STAND at (-1, +1, 0)
// water stays in WATER the whole time and cools lava in CAST on tick 0 with no spill
object ObsidianCastGeometry {
    private fun local(cast: BlockPos, facing: Direction, df: Int, dy: Int, dr: Int): BlockPos {
        val right = facing.clockWise
        return cast.relative(facing, df).above(dy).relative(right, dr)
    }

    private fun aimLocal(cast: BlockPos, facing: Direction, df: Double, dy: Double, dr: Double): Vec3 {
        val right = facing.clockWise
        return Vec3(
            cast.x + 0.5 + facing.stepX * df + right.stepX * dr,
            cast.y + 0.5 + dy,
            cast.z + 0.5 + facing.stepZ * df + right.stepZ * dr,
        )
    }

    fun waterCell(cast: BlockPos, facing: Direction = Direction.EAST): BlockPos = local(cast, facing, 1, 0, 0)

    fun standPosition(cast: BlockPos, facing: Direction = Direction.EAST): BlockPos = local(cast, facing, -1, 1, 0)

    fun approachPosition(cast: BlockPos, facing: Direction = Direction.EAST): BlockPos = local(cast, facing, -2, 1, 0)

    fun backWall(cast: BlockPos, facing: Direction = Direction.EAST): BlockPos = local(cast, facing, 2, 0, 0)

    fun troughFloor(cast: BlockPos, facing: Direction = Direction.EAST): List<BlockPos> =
        listOf(cast.below(), waterCell(cast, facing).below())

    // far to near so the bot never blocks its own reach
    fun wallPositions(cast: BlockPos, facing: Direction = Direction.EAST): List<BlockPos> = listOf(
        local(cast, facing, 2, 0, 0),
        local(cast, facing, 1, 0, -1),
        local(cast, facing, 1, 0, 1),
        local(cast, facing, 0, 0, -1),
        local(cast, facing, 0, 0, 1),
        local(cast, facing, -1, 0, 0),
    )

    fun floorPositions(cast: BlockPos, facing: Direction = Direction.EAST): List<BlockPos> =
        troughFloor(cast, facing) + wallPositions(cast, facing).map { it.below() }

    fun clearCells(cast: BlockPos, facing: Direction = Direction.EAST): List<BlockPos> {
        val stand = standPosition(cast, facing)
        return listOf(stand, stand.above(), cast.above(), waterCell(cast, facing).above())
    }

    fun waterAims(cast: BlockPos, facing: Direction = Direction.EAST): List<Pair<BlockPos, Vec3>> = listOf(
        backWall(cast, facing) to aimLocal(cast, facing, 1.51, 0.0, 0.0),
        waterCell(cast, facing).below() to aimLocal(cast, facing, 1.0, -0.51, 0.0),
    )

    fun lavaAims(cast: BlockPos, facing: Direction = Direction.EAST): List<Vec3> = listOf(
        aimLocal(cast, facing, 0.15, -0.51, 0.0),
        aimLocal(cast, facing, 0.25, -0.51, 0.0),
        aimLocal(cast, facing, 0.0, -0.51, 0.0),
    )

    fun scoopAims(cast: BlockPos, facing: Direction = Direction.EAST): List<Vec3> = listOf(
        aimLocal(cast, facing, 1.0, 0.0, 0.0),
        aimLocal(cast, facing, 1.0, 0.20, 0.0),
        aimLocal(cast, facing, 1.0, -0.20, 0.0),
    )

    private fun standHazardFree(stand: BlockPos, isBurnHazard: (BlockPos) -> Boolean): Boolean {
        if (isBurnHazard(stand.above(2))) return false
        for (dx in -1..1) for (dz in -1..1) {
            if (isBurnHazard(stand.offset(dx, 0, dz)) || isBurnHazard(stand.offset(dx, 1, dz))) return false
        }
        return true
    }

    fun isSunkenValid(
        cast: BlockPos,
        facing: Direction,
        isSolid: (BlockPos) -> Boolean,
        isDiggableOrAir: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
        isBurnHazard: (BlockPos) -> Boolean = { false },
    ): Boolean {
        val water = waterCell(cast, facing)
        val stand = standPosition(cast, facing)
        if (!troughFloor(cast, facing).all(isSolid)) return false
        if (!wallPositions(cast, facing).all(isSolid)) return false
        if (!isDiggableOrAir(cast) || !isDiggableOrAir(water)) return false
        if (!clearCells(cast, facing).all(isAir)) return false
        return standHazardFree(stand, isBurnHazard)
    }

    fun isAboveGroundValid(
        cast: BlockPos,
        facing: Direction,
        isSolid: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
        isBurnHazard: (BlockPos) -> Boolean = { false },
    ): Boolean {
        val water = waterCell(cast, facing)
        val stand = standPosition(cast, facing)
        if (!floorPositions(cast, facing).all(isSolid)) return false
        if (!wallPositions(cast, facing).all { isSolid(it) || isAir(it) }) return false
        if (!isAir(cast) || !isAir(water)) return false
        if (!clearCells(cast, facing).all(isAir)) return false
        return standHazardFree(stand, isBurnHazard)
    }
}

internal object PoolFloodPlanner {
    data class RimPour(
        val rim: BlockPos,
        val waterCell: BlockPos,
        val stand: BlockPos,
        val entry: BlockPos,
        val aim: Vec3,
        val estimatedSources: Int,
    )

    fun findRimPour(
        poolCells: Set<BlockPos>,
        isSource: (BlockPos) -> Boolean,
        isSolidNonWaterlog: (BlockPos) -> Boolean,
        isWaterPassable: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
        isLava: (BlockPos) -> Boolean,
        standOk: (BlockPos) -> Boolean,
        canPourAndScoop: (stand: BlockPos, rim: BlockPos, water: BlockPos, aim: Vec3) -> Boolean,
        playerPos: BlockPos,
        needed: Int,
    ): RimPour? {
        if (poolCells.isEmpty()) return null
        val sources = poolCells.count(isSource)
        if (sources < minOf(needed, 2)) return null
        if (sources.toDouble() / poolCells.size < 0.75) return null
        val lavaY = poolCells.first().y

        fun reachableSources(waterOrigin: BlockPos): Int {
            val seen = HashSet<BlockPos>()
            val q = ArrayDeque<Pair<BlockPos, Int>>()
            q.add(waterOrigin to 0)
            seen.add(waterOrigin)
            var count = 0
            while (q.isNotEmpty()) {
                val (cur, d) = q.removeFirst()
                val below = cur.below()
                if (below in poolCells && isSource(below)) count++
                if (d >= 7) continue
                for (dir in Direction.Plane.HORIZONTAL) {
                    val nxt = cur.relative(dir)
                    if (nxt in seen || !isWaterPassable(nxt)) continue
                    if (nxt.below() !in poolCells) continue
                    seen.add(nxt)
                    q.add(nxt to d + 1)
                }
            }
            return count
        }

        val candidates = ArrayList<RimPour>()
        for (cell in poolCells) {
            if (!isSource(cell)) continue
            for (dir in Direction.Plane.HORIZONTAL) {
                // mode A: flush rim at lavaY
                val flushRim = cell.relative(dir)
                if (flushRim !in poolCells && isSolidNonWaterlog(flushRim) && isWaterPassable(flushRim.above())) {
                    val hasDrainDrop = Direction.Plane.HORIZONTAL.any { d ->
                        val nb = flushRim.relative(d)
                        nb !in poolCells && !isLava(nb) && isAir(nb)
                    }
                    if (!hasDrainDrop) {
                        val water = flushRim.above()
                        val aim = Vec3(flushRim.x + 0.5, flushRim.y + 0.99, flushRim.z + 0.5)
                        val stand = pickStand(flushRim, water, dir, standOk) { s -> canPourAndScoop(s, flushRim, water, aim) }
                        if (stand != null) {
                            candidates.add(RimPour(flushRim, water, stand, cell, aim, reachableSources(water)))
                        }
                    }
                }
                // mode B: 1 block sunken bank at lavaY + 1
                val highRim = cell.relative(dir).above()
                if (isSolidNonWaterlog(highRim) && isWaterPassable(highRim.above()) &&
                    isWaterPassable(cell.above()) && isWaterPassable(cell.above(2))
                ) {
                    val water = highRim.above()
                    val aim = Vec3(highRim.x + 0.5, highRim.y + 0.99, highRim.z + 0.5)
                    val stand = pickStand(highRim, water, dir, standOk) { s -> canPourAndScoop(s, highRim, water, aim) }
                    if (stand != null) {
                        candidates.add(RimPour(highRim, water, stand, cell, aim, reachableSources(cell.above())))
                    }
                }
            }
        }

        return candidates.maxWithOrNull(
            compareBy<RimPour> { minOf(it.estimatedSources, needed) * 12.0 - sqrt(it.stand.distSqr(playerPos)) }
                .thenBy { if (it.rim.y == lavaY) 1 else 0 }
        )
    }

    private fun pickStand(
        rim: BlockPos,
        water: BlockPos,
        awayFromPool: Direction,
        standOk: (BlockPos) -> Boolean,
        canClick: (BlockPos) -> Boolean,
    ): BlockPos? {
        val offsets = listOf(
            rim.relative(awayFromPool).above(),
            rim.relative(awayFromPool).above(2),
            rim.relative(awayFromPool.clockWise).above(),
            rim.relative(awayFromPool.counterClockWise).above(),
            rim.relative(awayFromPool, 2).above(),
        )
        return offsets.firstOrNull { s -> s != water && standOk(s) && canClick(s) }
    }

    // bfs out from the entry so the first mined block drains lavaY+1 and feeds a water trench at lavaY
    fun trenchOrder(entry: BlockPos, eligible: Set<BlockPos>, isSolidBelow: (BlockPos) -> Boolean): List<BlockPos> {
        if (entry !in eligible) return eligible.sortedBy { if (isSolidBelow(it)) 0 else 1 }
        val order = ArrayList<Pair<BlockPos, Int>>()
        val seen = HashSet<BlockPos>()
        val q = ArrayDeque<Pair<BlockPos, Int>>()
        q.add(entry to 0)
        seen.add(entry)
        while (q.isNotEmpty()) {
            val (cur, depth) = q.removeFirst()
            order.add(cur to depth)
            if (depth >= 7) continue
            for (dir in Direction.Plane.HORIZONTAL) {
                val nxt = cur.relative(dir)
                if (nxt in eligible && seen.add(nxt)) q.add(nxt to depth + 1)
            }
        }
        return order.sortedWith(
            compareBy<Pair<BlockPos, Int>> { if (it.first == entry) 0 else 1 }
                .thenBy { it.second }
                .thenBy { if (isSolidBelow(it.first)) 0 else 1 }
        ).map { it.first }
    }
}

// One exposed sheet can yield 128 candidates. Check between attempts so a productive
// trip or water recovery is never interrupted just because the clock ran out.
internal class ObsidianScan {
    enum class Decision { TRY, SKIP, EXHAUSTED }

    private var bestGain = -1
    private var lastGainMs = 0L

    fun next(
        gained: Int, nowMs: Long, alreadyThere: Boolean, failedRoute: Boolean, hazard: Boolean = false,
    ): Decision {
        if (gained > bestGain) {
            bestGain = gained
            lastGainMs = nowMs
        }
        if (nowMs - lastGainMs >= 60_000L) return Decision.EXHAUSTED
        if (hazard || (!alreadyThere && failedRoute)) return Decision.SKIP
        return Decision.TRY
    }
}

object ObsidianCasting {
    private const val EXISTING_SCAN_RADIUS = 64
    private const val SITE_SEARCH_RADIUS = 12
    private val OBSIDIAN = Identifier.parse("obsidian")
    private val WATER_BUCKET = Identifier.parse("minecraft:water_bucket")
    private val LAVA_BUCKET = Identifier.parse("minecraft:lava_bucket")
    private val EMPTY_BUCKET = Identifier.parse("minecraft:bucket")
    private val IRON_INGOT = Identifier.parse("minecraft:iron_ingot")

    // Tunnelling or crossing a discarded pile can fill a slot after obtain's initial check.
    private suspend fun tripBlocker(agent: Agent) = ObtainTool.pickupBlocker(agent, OBSIDIAN)

    suspend fun cast(
        agent: Agent,
        n: Int,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        val world = agent.client.level ?: return "Not connected"
        if (!agent.navigation.isAvailable) return "casting obsidian needs Baritone for navigation"

        fun have() = agent.inventoryOps.countItem(OBSIDIAN)

        if (world.dimension() == Level.NETHER) {
            return acquireInNether(agent, n, log, ::have)
        }

        ensurePickaxe(agent, log, obtainSub)?.let { return it }
        tripBlocker(agent)?.let { return it }

        mineExistingSafe(agent, n - have(), setOf(ObsidianTier.DRY_SOLID, ObsidianTier.SHALLOW_DROP), log)?.let { return it }
        if (have() >= n) return null

        tripBlocker(agent)?.let { return it }
        ensureFilledBucket(agent, "water_bucket", log, obtainSub)?.let { return it }
        tripBlocker(agent)?.let { return it }

        mineExistingSafe(agent, n - have(), setOf(ObsidianTier.LAVA_CRUST_WET, ObsidianTier.LAVA_CRUST_DRY), log)?.let { return it }
        if (have() >= n) return null

        tripBlocker(agent)?.let { return it }
        if (agent.inventoryOps.countItem(LAVA_BUCKET) == 0 || n - have() >= 2) {
            castFromPool(agent, n, log, ::have)
            if (have() >= n) return null
        }

        tripBlocker(agent)?.let { return it }
        return castInTroughMold(agent, n, log, obtainSub, ::have)
    }

    private suspend fun acquireInNether(
        agent: Agent,
        n: Int,
        log: MutableList<String>,
        have: () -> Int,
    ): String? {
        if (MiningRequirements.check(agent, "obsidian").requiredTool == null) {
            mineExistingSafe(agent, n - have(), setOf(ObsidianTier.DRY_SOLID, ObsidianTier.SHALLOW_DROP), log)?.let { return it }
            if (have() >= n) return null
        }
        tripBlocker(agent)?.let { return it }
        val gold = agent.inventoryOps.countItem(Identifier.parse("gold_ingot"))
        val blocks = agent.inventoryOps.countItem(Identifier.parse("gold_block"))
        val nuggets = agent.inventoryOps.countItem(Identifier.parse("gold_nugget"))
        val liquidGold = gold + blocks * 9 + nuggets / 9
        if (liquidGold > 0) {
            val needed = n - have()
            val budget = minOf(liquidGold, (needed * 20).coerceIn(16, 160))
            val r = PiglinBarter.barter(agent, OBSIDIAN, needed, maxGold = budget)
            log += "piglin barter for obsidian: ${r.firstLine()}"
            if (have() >= n) return null
        }
        return "water evaporates in the Nether, so obsidian can't be cast here: " +
            (if (liquidGold > 0) "bartering fell short; " else "") +
            "barter gold with piglins (barterPiglins, needs gold ingots + gold armor), " +
            "mine safe non-portal obsidian with a diamond pickaxe, or cast in the Overworld"
    }

    // A faster golden pickaxe cannot harvest obsidian. Keep the exact slot for customized tools.
    internal fun <T> harvestSlot(
        stacks: List<IndexedValue<T>>, canHarvest: (T) -> Boolean, speed: (T) -> Float,
    ): Int? = stacks.filter { it.index in 0..35 && canHarvest(it.value) }
        .maxByOrNull { speed(it.value) }?.index

    internal suspend fun digObsidianSafe(
        agent: Agent, pos: BlockPos, face: Direction = Direction.UP, requiredStand: BlockPos? = null,
    ): Boolean {
        val helper = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
        if (requiredStand != null && !helper) return false
        if (helper) {
            val slot = onMainThread {
                val player = agent.client.player ?: return@onMainThread null
                if (player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty) return@onMainThread null
                val state = Blocks.OBSIDIAN.defaultBlockState()
                harvestSlot(player.inventory.nonEmptyStacks(), { it.isCorrectToolForDrops(state) }, { it.getDestroySpeed(state) })
            } ?: return false
            if (!agent.inventoryOps.selectInHotbar(slot)) return false
        } else {
            agent.inventoryOps.equipBestTool(Blocks.OBSIDIAN)
        }
        var penalizedSince = 0L
        fun unsafe(): Boolean {
            val p = agent.client.player ?: return true
            if (p.isInLava || p.isOnFire) return true
            if (requiredStand != null && p.blockPosition() != requiredStand) return true
            if (p.onGround() && !p.isUnderWater) {
                penalizedSince = 0L
                return false
            }
            val now = System.currentTimeMillis()
            if (penalizedSince == 0L) penalizedSince = now
            return now - penalizedSince > 350L
        }
        if (helper) return holdObsidian(agent, pos, ::unsafe)
        return agent.blockInteraction.dig(
            pos = pos, face = face, timeoutMs = 20_000L, abortIf = ::unsafe,
            done = { !it.`is`(Blocks.OBSIDIAN) },
        )
    }

    // Polling continueDestroyBlock competes with the client's attack release every tick.
    private suspend fun holdObsidian(agent: Agent, pos: BlockPos, unsafe: () -> Boolean): Boolean {
        val client = agent.client
        val player = client.player ?: return false
        val world = client.level ?: return false
        val context = currentCoroutineContext()
        val directive = agent.currentDirective
        val deadline = System.currentTimeMillis() + 20_000L
        val hold = ObsidianHold(ready = {
            context.isActive && !agent.disconnected && !BrainEventBus.isPaused.get() &&
                agent.currentDirective === directive && client.level === world && client.player === player &&
                agent.inventoryOps.privateSurvivalHelper() && !client.isPaused && client.currentScreen() == null &&
                player.isAlive && !player.isUsingItem && player.containerMenu === player.inventoryMenu &&
                player.inventoryMenu.carried.isEmpty && !unsafe() && System.currentTimeMillis() < deadline &&
                world.getBlockState(pos).`is`(Blocks.OBSIDIAN) && player.mainHandItem.isCorrectToolForDrops(Blocks.OBSIDIAN.defaultBlockState())
        }, aimed = {
            val hit = client.hitResult
            hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
        }, begin = {
            val hit = client.hitResult as BlockHitResult
            client.gameMode?.startDestroyBlock(pos, hit.direction) == true
        })
        try {
            val started = onMainThread {
                if (!hold.start()) return@onMainThread false
                player.aimAt(Vec3.atCenterOf(pos))
                true
            }
            if (!started) return false
            if (!awaitUntil(1_000L, 50L) { onMainThread { hold.acquired || !hold.running() } }) return false
            awaitUntil(20_000L, 50L) { onMainThread { !hold.running() } }
            return onMainThread { client.level === world && !world.getBlockState(pos).`is`(Blocks.OBSIDIAN) }
        } finally {
            cleanup { onMainThread { hold.release() } }
        }
    }

    internal suspend fun mineExistingSafe(
        agent: Agent,
        needed: Int,
        allowedTiers: Set<ObsidianTier>,
        log: MutableList<String>,
        avoidUnderfoot: Boolean = false,
    ): String? {
        if (needed <= 0) return null
        val world = agent.client.level ?: return null
        val raw = agent.worldReader.findBlocksFast(OBSIDIAN, 128, EXISTING_SCAN_RADIUS)
        if (raw.isEmpty()) return null

        val isNether = world.dimension() == Level.NETHER
        val candidates = onMainThread {
            val player = agent.client.player ?: return@onMainThread emptyList()
            val protected = PortalProtection.protectedObsidian(agent, world, player.blockPosition(), EXISTING_SCAN_RADIUS)
            val isObs = { p: BlockPos -> world.getBlockState(p).`is`(Blocks.OBSIDIAN) }
            val isAir = { p: BlockPos -> world.getBlockState(p).isAir }
            val isSolid = { p: BlockPos -> Hazards.isSolid(world, p) }
            val isLava = { p: BlockPos -> Hazards.isLava(world, p) }

            raw.mapNotNull { pos ->
                if (pos in protected || agent.blockInteraction.isOwnBlock(pos)) return@mapNotNull null
                val exposed = Direction.entries.any { d ->
                    val s = world.getBlockState(pos.relative(d))
                    s.isAir || Hazards.isWater(world, pos.relative(d))
                }
                if (!exposed) return@mapNotNull null
                if (PortalProtection.isIntactPortalFrame(pos, isObs, isAir)) return@mapNotNull null

                val waterBacked = isWaterBacked(world, pos)
                val drop = Hazards.dropBelow(pos, isSolid, maxScan = 5)
                val land = pos.below(drop + 1)
                val landingSafe = drop <= Hazards.SAFE_DROP && !isLava(land) &&
                    Direction.Plane.HORIZONTAL.none { isLava(land.above().relative(it)) }
                val tier = PortalProtection.classify(pos, isSolid, isLava, waterBacked, drop, landingSafe, isNether)
                if (tier !in allowedTiers) null else pos to tier
            }.sortedWith(compareBy<Pair<BlockPos, ObsidianTier>> { it.second.ordinal }.thenBy { it.first.distSqr(player.blockPosition()) })
        }
        if (candidates.isEmpty()) return null

        val scan = onMainThread { if (agent.inventoryOps.privateSurvivalHelper()) ObsidianScan() else null }
        val initial = agent.inventoryOps.countItem(OBSIDIAN)
        var gained = 0
        for ((pos, tier) in candidates) {
            // Include late pickups while moving between blocks.
            if (scan != null) gained = agent.inventoryOps.countItem(OBSIDIAN) - initial
            if (gained >= needed || tripBlocker(agent) != null) break
            if (onMainThread { !world.getBlockState(pos).`is`(Blocks.OBSIDIAN) }) continue
            val avoidTop = avoidUnderfoot || tier == ObsidianTier.SHALLOW_DROP || tier == ObsidianTier.LAVA_CRUST_DRY
            val stand = onMainThread { findDryMiningStand(agent, world, pos, avoidTop) } ?: continue
            if (scan != null) {
                val here = onMainThread { agent.client.player?.blockPosition() } ?: return "Not connected"
                val decision = scan.next(
                    gained, System.nanoTime() / 1_000_000L, alreadyThere = here == stand,
                    failedRoute = agent.navigation.recentFailCount(stand) > 0,
                    hazard = agent.navigation.recentBlockHazardAbort(stand, here) != null,
                )
                when (decision) {
                    ObsidianScan.Decision.SKIP -> continue
                    ObsidianScan.Decision.EXHAUSTED -> {
                        log += "stopped scanning exposed obsidian after a minute without a pickup"
                        break
                    }
                    ObsidianScan.Decision.TRY -> Unit
                }
            }
            val nav = agent.navigation.goToOutcome(stand, 25_000)
            if (scan != null && nav.result == PathResult.CANCELLED) {
                if (nav.cause?.kind == StopKind.HAZARD) {
                    onMainThread { agent.client.player?.blockPosition() }?.let {
                        agent.navigation.recordBlockHazardAbort(stand, it, nav.cause)
                    }
                }
                return nav.cause?.detail ?: "Obsidian approach cancelled"
            }
            if (nav.result != PathResult.SUCCESS &&
                onMainThread { agent.client.player?.blockPosition()?.distManhattan(stand) ?: 99 } > 1
            ) continue

            if (avoidUnderfoot && onMainThread { agent.client.player?.blockPosition() != stand }) continue
            if (tripBlocker(agent) != null) break
            val before = agent.inventoryOps.countItem(OBSIDIAN)
            if (scan != null && before - initial >= needed) break
            val waterPlaced = if (tier == ObsidianTier.LAVA_CRUST_DRY) placeCrustWater(agent, world, pos) else null
            if (tier == ObsidianTier.LAVA_CRUST_DRY && waterPlaced == null) continue

            try {
                if (!digObsidianSafe(agent, pos, requiredStand = if (avoidUnderfoot) stand else null)) {
                    if (scan != null) {
                        val check = onMainThread { MiningRequirements.check(agent, "obsidian") }
                        if (check.requiredTool != null) return check.hardMessage
                    }
                    continue
                }
                if (tier == ObsidianTier.LAVA_CRUST_WET || tier == ObsidianTier.LAVA_CRUST_DRY) delay(350)
                if (!awaitUntil(900, 50) { agent.inventoryOps.countItem(OBSIDIAN) > before }) {
                    DropPickup.collect(agent, 5.0) { it.item.itemId == OBSIDIAN }
                }
            } finally {
                if (waterPlaced != null) {
                    recoverWaterAt(agent, world, waterPlaced)
                }
            }
            val delta = agent.inventoryOps.countItem(OBSIDIAN) - before
            if (delta > 0) gained += delta
        }
        if (scan != null) gained = agent.inventoryOps.countItem(OBSIDIAN) - initial
        if (gained > 0) log += "mined $gained safe exposed obsidian"
        return null
    }

    private suspend fun placeCrustWater(agent: Agent, world: Level, obsidianPos: BlockPos): BlockPos? {
        val above = obsidianPos.above()
        if (!onMainThread { world.getBlockState(above).isAir }) return null
        if (!agent.inventoryOps.equip(WATER_BUCKET)) return null
        val aim = Vec3(obsidianPos.x + 0.5, obsidianPos.y + 0.99, obsidianPos.z + 0.5)
        val ok = agent.blockInteraction.useBucketAt(WATER_BUCKET, aim, ClipContext.Fluid.NONE) { hit ->
            hit.blockPos == obsidianPos && hit.direction == Direction.UP
        }
        if (!ok) return null
        return if (awaitUntil(800, 50) { onMainThread { world.getFluidState(above).isSource && Hazards.isWater(world, above) } }) above
        else null
    }

    private suspend fun castFromPool(
        agent: Agent,
        n: Int,
        log: MutableList<String>,
        have: () -> Int,
    ) {
        val world = agent.client.level ?: return
        val pools = FluidLogistics.findPools(agent, FluidKind.LAVA, radius = 64, desiredSources = minOf(n - have(), 4))
            .ifEmpty { FluidLogistics.findPools(agent, FluidKind.LAVA, radius = 128, desiredSources = minOf(n - have(), 4)) }
        if (pools.isEmpty()) return

        for (pool in pools.take(2)) {
            if (have() >= n || tripBlocker(agent) != null) return
            val rimPour = onMainThread {
                val player = agent.client.player ?: return@onMainThread null
                val lavaCells = collectPoolSurface(agent, world, pool.spots.first().source)
                PoolFloodPlanner.findRimPour(
                    poolCells = lavaCells,
                    isSource = { world.getFluidState(it).isSource },
                    isSolidNonWaterlog = { p ->
                        val st = world.getBlockState(p)
                        st.isFaceSturdy(world, p, Direction.UP) && st.block !is LiquidBlockContainer
                    },
                    isWaterPassable = { p ->
                        val st = world.getBlockState(p)
                        st.isAir || (st.canBeReplaced() && st.fluidState.isEmpty)
                    },
                    isAir = { world.getBlockState(it).isAir },
                    isLava = { Hazards.isLava(world, it) },
                    standOk = { s ->
                        FluidScoop.isSafeStand(
                            pos = s,
                            isLava = true,
                            sturdyFloor = { world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
                            unsafeFloor = { Hazards.isBurnHazard(world, it) },
                            passable = { Hazards.isPassable(world, it) },
                            isBurnHazard = { Hazards.isBurnHazard(world, it) },
                            isFluid = { !world.getFluidState(it).isEmpty },
                        )
                    },
                    canPourAndScoop = { stand, rim, water, aim ->
                        val eye = Vec3(stand.x + 0.5, stand.y + 1.62, stand.z + 0.5)
                        val reach = minOf(player.blockInteractionRange(), 4.5) - 0.15
                        if (eye.distanceToSqr(aim) > reach * reach) return@findRimPour false
                        val end = eye.add(aim.subtract(eye).normalize().scale(reach))
                        val pourHit = world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
                        if (pourHit.type != HitResult.Type.BLOCK || pourHit.blockPos != rim || pourHit.direction != Direction.UP) return@findRimPour false
                        val scoopAim = Vec3.atCenterOf(water)
                        eye.distanceToSqr(scoopAim) <= reach * reach
                    },
                    playerPos = player.blockPosition(),
                    needed = n - have(),
                )
            } ?: continue

            agent.navigation.preservingFluids {
                val nav = agent.navigation.goToOutcome(rimPour.stand, 45_000)
                if (nav.result != PathResult.SUCCESS && onMainThread { agent.client.player?.blockPosition() } != rimPour.stand) return@preservingFluids
                agent.building.centerOn(rimPour.stand)

                if (tripBlocker(agent) != null || !agent.inventoryOps.equip(WATER_BUCKET)) return@preservingFluids
                val poured = agent.blockInteraction.useBucketAt(WATER_BUCKET, rimPour.aim, ClipContext.Fluid.NONE) { hit ->
                    hit.blockPos == rimPour.rim && hit.direction == Direction.UP
                }
                if (!poured || !awaitUntil(900, 50) { onMainThread { world.getFluidState(rimPour.waterCell).isSource && Hazards.isWater(world, rimPour.waterCell) } }) {
                    return@preservingFluids
                }

                try {
                    waitPoolSolidify(agent, world, rimPour.entry.y, rimPour.waterCell, n - have())
                    val mined = mineFloodedSheet(agent, world, rimPour, n, have)
                    if (mined > 0) log += "flood-mined $mined obsidian from lava pool at Y=${rimPour.entry.y} (have ${have()}/$n)"
                } finally {
                    recoverWaterAt(agent, world, rimPour.waterCell)
                }
            }
        }
    }

    private fun collectPoolSurface(agent: Agent, world: Level, seed: BlockPos): Set<BlockPos> {
        val cells = HashSet<BlockPos>()
        val q = ArrayDeque<BlockPos>()
        val y = seed.y
        if (!Hazards.isLava(world, seed) || !agent.worldReader.canSee(seed)) return cells
        q.add(seed)
        cells.add(seed)
        while (q.isNotEmpty() && cells.size < 128) {
            val cur = q.removeFirst()
            for (dir in Direction.Plane.HORIZONTAL) {
                val nxt = cur.relative(dir)
                if (nxt.y != y || nxt in cells) continue
                if (!Hazards.isLava(world, nxt) || !agent.worldReader.canSee(nxt)) continue
                val above = world.getBlockState(nxt.above())
                if (!above.isAir && !(above.canBeReplaced() && above.fluidState.isEmpty)) continue
                // skip cells under lava drips
                if (Hazards.isLava(world, nxt.above(2))) continue
                cells.add(nxt)
                q.add(nxt)
            }
        }
        return cells
    }

    private suspend fun waitPoolSolidify(agent: Agent, world: Level, lavaY: Int, waterCell: BlockPos, needed: Int) {
        var lastCount = -1
        var stableSince = System.currentTimeMillis()
        val deadline = stableSince + 2_500L
        while (System.currentTimeMillis() < deadline) {
            val count = onMainThread {
                var c = 0
                for (dx in -7..7) for (dz in -7..7) {
                    if (abs(dx) + abs(dz) > 8) continue
                    val cell = BlockPos(waterCell.x + dx, lavaY, waterCell.z + dz)
                    if (world.getBlockState(cell).`is`(Blocks.OBSIDIAN) && agent.worldReader.canSee(cell)) c++
                }
                c
            }
            val now = System.currentTimeMillis()
            if (count != lastCount) {
                lastCount = count
                stableSince = now
            } else if (count >= needed && now - stableSince >= 350L) {
                return
            }
            delay(100)
        }
    }

    private suspend fun mineFloodedSheet(
        agent: Agent,
        world: Level,
        rimPour: PoolFloodPlanner.RimPour,
        goalTotal: Int,
        have: () -> Int,
    ): Int {
        val lavaY = rimPour.entry.y
        val ordered = onMainThread {
            val eligible = HashSet<BlockPos>()
            for (dx in -7..7) for (dz in -7..7) {
                if (abs(dx) + abs(dz) > 8) continue
                val p = BlockPos(rimPour.waterCell.x + dx, lavaY, rimPour.waterCell.z + dz)
                if (p == rimPour.waterCell.below()) continue
                if (!world.getBlockState(p).`is`(Blocks.OBSIDIAN) || !agent.worldReader.canSee(p)) continue
                if (world.getBlockState(p.below()).isAir) continue
                if (Direction.Plane.HORIZONTAL.any { Hazards.isLava(world, p.relative(it)) }) continue
                eligible.add(p)
            }
            PoolFloodPlanner.trenchOrder(rimPour.entry, eligible) { Hazards.isSolid(world, it.below()) }
        }

        var mined = 0
        for (target in ordered) {
            if (have() >= goalTotal || tripBlocker(agent) != null) break
            val ready = onMainThread {
                if (!world.getBlockState(target).`is`(Blocks.OBSIDIAN)) return@onMainThread false
                if (Direction.Plane.HORIZONTAL.any { Hazards.isLava(world, target.relative(it)) }) return@onMainThread false
                !Hazards.isLava(world, target.below()) || isWaterBacked(world, target)
            }
            if (!ready) continue

            val stand = onMainThread {
                if (target == rimPour.entry && canStandReach(agent, world, rimPour.stand, target)) rimPour.stand
                else findDryMiningStand(agent, world, target, avoidTop = true, minY = lavaY + 1)
            } ?: continue

            if (onMainThread { agent.client.player?.blockPosition() } != stand) {
                val nav = agent.navigation.goToOutcome(stand, 15_000)
                if (nav.result != PathResult.SUCCESS && onMainThread { agent.client.player?.blockPosition()?.distManhattan(stand) ?: 99 } > 1) {
                    continue
                }
            }
            agent.building.centerOn(stand)

            if (tripBlocker(agent) != null) break
            val lavaBelow = onMainThread { Hazards.isLava(world, target.below()) }
            val before = have()
            if (!digObsidianSafe(agent, target)) continue
            if (lavaBelow) {
                awaitUntil(500, 50) { onMainThread { Hazards.isSolid(world, target.below()) } }
            }
            collectNearTarget(agent, world, target, stand, before, have)
            if (have() > before) mined += have() - before
        }
        return mined
    }

    private suspend fun collectNearTarget(
        agent: Agent,
        world: Level,
        target: BlockPos,
        stand: BlockPos,
        before: Int,
        have: () -> Int,
    ) {
        if (awaitUntil(900, 50) { have() > before }) return
        val itemPos = onMainThread {
            agent.client.level?.entitiesForRendering()
                ?.filterIsInstance<ItemEntity>()
                ?.filter { !it.isRemoved && it.item.itemId == OBSIDIAN && it.blockPosition().distSqr(target) <= 36.0 }
                ?.filter { agent.worldReader.canSee(it) }
                ?.minByOrNull { it.blockPosition().distSqr(target) }
                ?.blockPosition()
        } ?: return

        val safeStep = onMainThread {
            Hazards.isSolid(world, itemPos.below()) &&
                !Hazards.isBurnHazard(world, itemPos) &&
                Direction.Plane.HORIZONTAL.none { Hazards.isLava(world, itemPos.relative(it)) }
        }
        if (!safeStep) return

        // walk straight into the safe trench cell without baritone breaking stuff, then come back
        walkBrieflyToward(agent, itemPos, 900L) { have() > before }
        if (onMainThread { agent.client.player?.blockPosition() } != stand) {
            walkBrieflyToward(agent, stand, 1_000L, jump = true) {
                onMainThread { agent.client.player?.blockPosition() == stand }
            }
        }
    }

    private suspend fun walkBrieflyToward(
        agent: Agent,
        dest: BlockPos,
        maxMs: Long,
        jump: Boolean = false,
        stop: suspend () -> Boolean,
    ) {
        val target = Vec3.atBottomCenterOf(dest)
        val deadline = System.currentTimeMillis() + maxMs
        try {
            while (System.currentTimeMillis() < deadline) {
                if (stop()) return
                onMainThread {
                    val p = agent.client.player ?: return@onMainThread
                    p.yRot = yawToward(target.x - p.x, target.z - p.z)
                    agent.client.options.keyUp.isDown = true
                    agent.client.options.keyJump.isDown = jump && p.horizontalCollision
                }
                delay(50)
            }
        } finally {
            cleanup { onMainThread { agent.client.options.releaseMovementKeys() } }
        }
    }

    private suspend fun castInTroughMold(
        agent: Agent,
        n: Int,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
        have: () -> Int,
    ): String? {
        val world = agent.client.level ?: return "Not connected"
        val ready: suspend () -> Boolean = { tripBlocker(agent) == null }
        var pools = if (agent.inventoryOps.countItem(LAVA_BUCKET) > 0) emptyList()
        else FluidLogistics.ensureLavaPool(agent, desiredSources = minOf(n - have(), 10), log = log, ready = ready)
        tripBlocker(agent)?.let { return it }

        if (pools.isEmpty() && agent.inventoryOps.countItem(LAVA_BUCKET) == 0) {
            return "no reachable lava source within 128 blocks; explore or dig down to find lava, then call obtain again"
        }

        craftExtraBuckets(agent, n - have())

        val nearAnchor = pools.firstOrNull()?.spots?.firstOrNull()?.stand
            ?: onMainThread { agent.client.player?.blockPosition() }
            ?: return "Not connected"
        maybeMakeInfiniteWater(agent, nearAnchor, n - have(), log)

        var site: Pair<BlockPos, Direction>? = null
        var siteKind: MoldKind? = null
        val triedSites = HashSet<BlockPos>()
        var attempts = 0
        val maxAttempts = n * 2 + 4
        var lastBlocker: String? = null
        var waterInMold = false

        try {
            while (have() < n && attempts++ < maxAttempts) {
                tripBlocker(agent)?.let { return it }
                val currentSite = site?.takeIf { (c, f) -> onMainThread { isMoldIntact(world, c, f) } }
                    ?: run {
                        val prev = site
                        if (waterInMold && prev != null) {
                            recoverWaterAt(agent, world, ObsidianCastGeometry.waterCell(prev.first, prev.second))
                            waterInMold = false
                        }
                        val found = onMainThread { findMoldSite(agent, world, triedSites) }
                            ?: return "no flat spot within $SITE_SEARCH_RADIUS blocks to build the obsidian mold; move to open ground and call obtain again"
                        siteKind = found.third
                        found.first to found.second
                    }
                site = currentSite
                val (cast, facing) = currentSite
                triedSites += cast

                prepareMold(agent, world, cast, facing, siteKind ?: MoldKind.ABOVE_GROUND, log, obtainSub)?.let {
                    lastBlocker = it
                    site = null
                    continue
                }

                val stand = ObsidianCastGeometry.standPosition(cast, facing)
                val approach = ObsidianCastGeometry.approachPosition(cast, facing)
                val waterCell = ObsidianCastGeometry.waterCell(cast, facing)
                waterInMold = onMainThread { world.getFluidState(waterCell).isSource && Hazards.isWater(world, waterCell) }

                // water in the trough before scooping lava so one bucket can do water first then carry lava
                if (!waterInMold) {
                    ensureFilledBucket(agent, "water_bucket", log, obtainSub)?.let { return it }
                    if (!moveToMoldStand(agent, world, stand, approach)) {
                        lastBlocker = "couldn't reach the mold standing block"
                        site = null
                        continue
                    }
                    tripBlocker(agent)?.let { return it }
                    if (!pourMoldWater(agent, world, cast, facing)) {
                        lastBlocker = "couldn't pour water into the mold"
                        site = null
                        continue
                    }
                    waterInMold = true
                }

                if (agent.inventoryOps.countItem(LAVA_BUCKET) == 0) {
                    suspend fun fetchLava() = FluidLogistics.scoop(agent, FluidKind.LAVA,
                        count = minOf(n - have(), 4), desiredPoolSources = n - have(),
                        knownPools = pools.ifEmpty { null }, ready = ready)
                    tripBlocker(agent)?.let { return it }
                    if (fetchLava() == 0) {
                        tripBlocker(agent)?.let { return it }
                        pools = FluidLogistics.ensureLavaPool(agent, n - have(), log, ready)
                        if (pools.isEmpty() || fetchLava() == 0) {
                            return tripBlocker(agent) ?: "casting obsidian needs a lava_bucket and scooping lava failed"
                        }
                    }
                }

                tripBlocker(agent)?.let { return it }
                if (!moveToMoldStand(agent, world, stand, approach)) {
                    lastBlocker = "couldn't reach the mold standing block"
                    site = null
                    continue
                }

                if (!onMainThread { world.getFluidState(waterCell).isSource && Hazards.isWater(world, waterCell) }) {
                    waterInMold = false
                    continue
                }

                while (have() < n && agent.inventoryOps.countItem(LAVA_BUCKET) > 0) {
                    tripBlocker(agent)?.let { return it }
                    if (!onMainThread { world.getBlockState(cast).`is`(Blocks.OBSIDIAN) }) {
                        if (!pourMoldLava(agent, world, cast, facing)) {
                            lastBlocker = "lava pour missed the mold cell"
                            break
                        }
                        val cooled = awaitUntil(2_000, 50) { onMainThread { world.getBlockState(cast).`is`(Blocks.OBSIDIAN) } }
                        if (!cooled) {
                            lastBlocker = "poured lava but the mold cell didn't cool to obsidian"
                            break
                        }
                    }

                    val before = have()
                    if (!digObsidianSafe(agent, cast)) {
                        lastBlocker = "cast obsidian at (${cast.x}, ${cast.y}, ${cast.z}) but couldn't mine it"
                        break
                    }
                    collectMoldDrop(agent, world, cast, stand, facing, before, have)
                    log += "cast + mined obsidian at (${cast.x}, ${cast.y}, ${cast.z}) (have ${have()}/$n)"
                }
            }
        } finally {
            val prev = site
            if (waterInMold && prev != null) {
                recoverWaterAt(agent, world, ObsidianCastGeometry.waterCell(prev.first, prev.second))
            }
        }

        return if (have() >= n) null else lastBlocker ?: "could not cast $n obsidian"
    }

    private suspend fun moveToMoldStand(agent: Agent, world: Level, stand: BlockPos, approach: BlockPos): Boolean {
        if (onMainThread { agent.client.player?.blockPosition() } != stand) {
            agent.navigation.preservingFluids {
                if (onMainThread { Hazards.isPassable(world, approach) && Hazards.isPassable(world, approach.above()) && Hazards.holds(world, approach.below()) }) {
                    agent.navigation.goTo(approach, 20_000)
                }
                agent.navigation.goTo(stand, 20_000)
            }
            if (onMainThread { agent.client.player?.blockPosition() } != stand) return false
        }
        agent.building.centerOn(stand)
        return true
    }

    private suspend fun craftExtraBuckets(agent: Agent, remainingObsidian: Int) {
        if (remainingObsidian <= 1) return
        val heldWater = agent.inventoryOps.countItem(WATER_BUCKET)
        val heldLava = agent.inventoryOps.countItem(LAVA_BUCKET)
        val heldEmpty = agent.inventoryOps.countItem(EMPTY_BUCKET)
        val (_, free) = onMainThread { FluidLogistics.emptyBucketStackSizes(agent) }
        val targetLava = minOf(remainingObsidian, 4, maxOf(1, free - 2))
        val usableLava = heldLava + maxOf(0, heldEmpty - if (heldWater > 0) 0 else 1)
        if (usableLava >= targetLava) return
        val spareIron = maxOf(0, agent.inventoryOps.countItem(IRON_INGOT) - 1)
        val extra = minOf(targetLava - usableLava, spareIron / 3)
        if (extra > 0) agent.crafting.craft(EMPTY_BUCKET, extra)
    }

    private suspend fun maybeMakeInfiniteWater(agent: Agent, near: BlockPos, remaining: Int, log: MutableList<String>) {
        if (remaining < 4) return
        if (agent.inventoryOps.countItem(WATER_BUCKET) < 2) return
        val nearWater = FluidLogistics.findPools(agent, FluidKind.WATER, radius = 32, desiredSources = 1)
        if (nearWater.any { abs(it.y - near.y) <= 16 }) return
        FluidLogistics.buildInfiniteWaterWell(agent, near, log)
    }

    private fun findMoldSite(agent: Agent, world: Level, tried: Set<BlockPos>): Triple<BlockPos, Direction, MoldKind>? {
        val base = agent.client.player?.blockPosition() ?: return null
        val isSolid = { p: BlockPos ->
            val st = world.getBlockState(p)
            st.isFaceSturdy(world, p, Direction.UP) && st.block !is LiquidBlockContainer
        }
        val isAir = { p: BlockPos ->
            val st = world.getBlockState(p)
            st.isAir || (st.canBeReplaced() && st.fluidState.isEmpty)
        }
        val isDiggable = { p: BlockPos ->
            val st = world.getBlockState(p)
            isAir(p) || (st.fluidState.isEmpty && !agent.blockInteraction.isOwnBlock(p) &&
                st.getDestroySpeed(world, p) in 0f..5f && world.getBlockState(p.above()).block !is FallingBlock)
        }
        val isBurn = { p: BlockPos -> Hazards.isBurnHazard(world, p) }

        for (r in 2..SITE_SEARCH_RADIUS) {
            for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dz)) != r) continue
                val groundY = findGroundY(world, base.x + dx, base.y, base.z + dz) ?: continue
                val cast = BlockPos(base.x + dx, groundY, base.z + dz)
                if (cast in tried) continue
                for (facing in Direction.Plane.HORIZONTAL) {
                    if (ObsidianCastGeometry.isSunkenValid(cast, facing, isSolid, isDiggable, isAir, isBurn)) {
                        return Triple(cast, facing, MoldKind.SUNKEN)
                    }
                }
            }
        }
        for (r in 2..SITE_SEARCH_RADIUS) {
            for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dz)) != r) continue
                val groundY = findGroundY(world, base.x + dx, base.y, base.z + dz) ?: continue
                val cast = BlockPos(base.x + dx, groundY + 1, base.z + dz)
                if (cast in tried) continue
                for (facing in Direction.Plane.HORIZONTAL) {
                    if (ObsidianCastGeometry.isAboveGroundValid(cast, facing, isSolid, isAir, isBurn)) {
                        return Triple(cast, facing, MoldKind.ABOVE_GROUND)
                    }
                }
            }
        }
        return null
    }

    private fun isMoldIntact(world: Level, cast: BlockPos, facing: Direction): Boolean {
        val isSolid = { p: BlockPos ->
            val st = world.getBlockState(p)
            st.isFaceSturdy(world, p, Direction.UP) && st.block !is LiquidBlockContainer
        }
        val stand = ObsidianCastGeometry.standPosition(cast, facing)
        return ObsidianCastGeometry.troughFloor(cast, facing).all(isSolid) &&
            ObsidianCastGeometry.wallPositions(cast, facing).all(isSolid) &&
            world.getBlockState(stand).isAir && world.getBlockState(stand.above()).isAir
    }

    private suspend fun prepareMold(
        agent: Agent,
        world: Level,
        cast: BlockPos,
        facing: Direction,
        kind: MoldKind,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        val water = ObsidianCastGeometry.waterCell(cast, facing)
        if (kind == MoldKind.SUNKEN) {
            for (cell in listOf(cast, water)) {
                val st = onMainThread { world.getBlockState(cell) }
                if (!st.isAir && st.fluidState.isEmpty) {
                    if (!agent.navigation.isWithinReach(cell, 4.0)) agent.navigation.goNear(cell, 2)
                    agent.inventoryOps.equipBestTool(st.block)
                    if (!agent.blockInteraction.dig(cell)) return "couldn't dig mold cell at (${cell.x}, ${cell.y}, ${cell.z})"
                }
            }
            return null
        }

        val missing = onMainThread {
            ObsidianCastGeometry.wallPositions(cast, facing).filter { world.getBlockState(it).let { s -> s.isAir || s.canBeReplaced() } }
        }
        if (missing.isEmpty()) return null

        var material = pickMoldBlock(agent, missing.size)
        if (material == null) {
            val r = obtainSub(Identifier.parse("cobblestone"), missing.size)
            log += "gather mold blocks: ${r.firstLine()}"
            material = pickMoldBlock(agent, missing.size)
                ?: return "need ${missing.size} solid non-falling blocks for the mold and gathering failed"
        }

        if (!agent.navigation.isWithinReach(cast, 4.0)) agent.navigation.goNear(cast, 3)
        for (pos in missing) {
            val st = onMainThread { world.getBlockState(pos) }
            if (!st.isAir) {
                if (st.canBeReplaced() && st.fluidState.isEmpty) agent.blockInteraction.dig(pos) else continue
            }
            if (onMainThread { PlacementCells.overlapsAny(pos, agent.blockInteraction.nearbyBodies()) }) {
                agent.navigation.goNear(pos, 2)
            }
            var mat = material ?: pickMoldBlock(agent, 1) ?: return "ran out of mold blocks mid-build"
            if (!agent.inventoryOps.equip(mat)) {
                mat = pickMoldBlock(agent, 1) ?: return "ran out of mold blocks mid-build"
                material = mat
                if (!agent.inventoryOps.equip(mat)) return "ran out of mold blocks mid-build"
            }
            if (!agent.blockInteraction.placeBlock(pos)) {
                agent.navigation.goNear(pos, 2)
                agent.inventoryOps.equip(mat)
                if (!agent.blockInteraction.placeBlock(pos)) {
                    return "couldn't place a mold block at (${pos.x}, ${pos.y}, ${pos.z})"
                }
            }
        }
        return null
    }

    private fun pickMoldBlock(agent: Agent, need: Int): Identifier? =
        agent.building.shelterBlocks()
            .firstOrNull { (id, count) ->
                count >= need && BuiltInRegistries.BLOCK.getValue(id).let { it !is LiquidBlockContainer && it !== Blocks.OBSIDIAN }
            }?.first

    private suspend fun pourMoldWater(agent: Agent, world: Level, cast: BlockPos, facing: Direction): Boolean {
        if (!agent.inventoryOps.equip(WATER_BUCKET)) return false
        val water = ObsidianCastGeometry.waterCell(cast, facing)
        for ((support, aim) in ObsidianCastGeometry.waterAims(cast, facing)) {
            val ok = agent.blockInteraction.useBucketAt(WATER_BUCKET, aim, ClipContext.Fluid.NONE) { hit ->
                hit.blockPos == support && hit.blockPos.relative(hit.direction) == water &&
                    world.getBlockState(hit.blockPos).block !is LiquidBlockContainer
            }
            if (ok && awaitUntil(1_000, 50) { onMainThread { world.getFluidState(water).isSource && Hazards.isWater(world, water) } }) {
                return true
            }
        }
        return false
    }

    private suspend fun pourMoldLava(agent: Agent, world: Level, cast: BlockPos, facing: Direction): Boolean {
        if (!agent.inventoryOps.equip(LAVA_BUCKET)) return false
        val floor = cast.below()
        for (aim in ObsidianCastGeometry.lavaAims(cast, facing)) {
            val ok = agent.blockInteraction.useBucketAt(LAVA_BUCKET, aim, ClipContext.Fluid.NONE) { hit ->
                hit.blockPos == floor && hit.direction == Direction.UP
            }
            if (ok) return true
        }
        return false
    }

    private suspend fun collectMoldDrop(
        agent: Agent,
        world: Level,
        cast: BlockPos,
        stand: BlockPos,
        facing: Direction,
        before: Int,
        have: () -> Int,
    ) {
        // water floats the item up and pushes it to the front wall under STAND (~550ms)
        if (awaitUntil(950, 50) { have() > before }) return
        // lean to the front edge of STAND while sneaking so the pickup box covers CAST
        val edge = Vec3(
            stand.x + 0.5 + facing.stepX * 0.28,
            stand.y.toDouble(),
            stand.z + 0.5 + facing.stepZ * 0.28,
        )
        try {
            val deadline = System.currentTimeMillis() + 450L
            while (System.currentTimeMillis() < deadline && have() <= before) {
                onMainThread {
                    val p = agent.client.player ?: return@onMainThread
                    p.yRot = yawToward(edge.x - p.x, edge.z - p.z)
                    agent.client.options.keyShift.isDown = true
                    agent.client.options.keyUp.isDown = true
                }
                delay(50)
            }
        } finally {
            cleanup {
                onMainThread {
                    agent.client.options.releaseMovementKeys()
                    agent.client.options.keyShift.isDown = false
                }
            }
        }
        if (have() > before) return
        if (onMainThread { !Hazards.isLava(world, cast) }) {
            walkBrieflyToward(agent, cast, 700L) { have() > before }
            walkBrieflyToward(agent, stand, 1_000L, jump = true) { onMainThread { agent.client.player?.blockPosition() == stand } }
        }
    }

    // Water recovery is optional work, never a new navigation job from a finally block.
    private suspend fun recoverWaterAt(agent: Agent, world: Level, waterCell: BlockPos) {
        val context = currentCoroutineContext()
        if (!context.isActive || tripBlocker(agent) != null) return
        val player = agent.client.player ?: return
        val directive = agent.currentDirective
        fun ready() = context.isActive && !agent.disconnected && !BrainEventBus.isPaused.get() &&
            agent.currentDirective === directive && agent.client.level === world && agent.client.player === player &&
            player.isAlive && agent.client.currentScreen() == null && player.containerMenu === player.inventoryMenu &&
            player.inventoryMenu.carried.isEmpty && !player.isUsingItem && !player.isInLava && !player.isOnFire &&
            player.blockPosition().distSqr(waterCell) <= 16.0 && world.getFluidState(waterCell).isSource &&
            Hazards.isWater(world, waterCell)
        if (!onMainThread { ready() && agent.inventoryOps.selectIfReady(EMPTY_BUCKET, ::ready) }) return
        val before = agent.inventoryOps.countItem(WATER_BUCKET)
        for (oy in doubleArrayOf(0.5, 0.72, 0.3)) {
            if (!onMainThread { ready() }) return
            val aim = Vec3(waterCell.x + 0.5, waterCell.y + oy, waterCell.z + 0.5)
            val ok = agent.blockInteraction.useBucketAt(EMPTY_BUCKET, aim, ClipContext.Fluid.SOURCE_ONLY) {
                ready() && it.blockPos == waterCell
            }
            if (ok && awaitUntil(700, 50) { agent.inventoryOps.countItem(WATER_BUCKET) > before }) return
        }
    }

    private fun isWaterBacked(world: Level, pos: BlockPos): Boolean {
        if (Hazards.isWater(world, pos.above())) return true
        return Direction.Plane.HORIZONTAL.any { d ->
            val nb = pos.relative(d)
            val fs = world.getFluidState(nb)
            fs.`is`(FluidTags.WATER) && fs.amount >= 2 && Hazards.isSolid(world, nb.below())
        }
    }

    private fun findDryMiningStand(
        agent: Agent,
        world: Level,
        target: BlockPos,
        avoidTop: Boolean,
        minY: Int = Int.MIN_VALUE,
    ): BlockPos? {
        val playerPos = agent.client.player?.blockPosition() ?: return null
        val candidates = ArrayList<BlockPos>()
        for (dx in -3..3) for (dz in -3..3) for (dy in -1..2) {
            val s = target.offset(dx, dy, dz)
            if (s == target || s.y < minY) continue
            if (avoidTop && s == target.above()) continue
            if (!FluidScoop.isSafeStand(
                    pos = s,
                    isLava = false,
                    sturdyFloor = { world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
                    unsafeFloor = { Hazards.isBurnHazard(world, it) },
                    passable = { Hazards.isPassable(world, it) },
                    isBurnHazard = { Hazards.isBurnHazard(world, it) },
                    isFluid = { false },
                )
            ) continue
            if (Hazards.isWater(world, s.above())) continue
            if (!canStandReach(agent, world, s, target)) continue
            candidates.add(s)
        }
        val piles = if (candidates.size > 1 && agent.inventoryOps.privateSurvivalHelper()) {
            world.getEntitiesOfClass(ItemEntity::class.java, AABB(target).inflate(6.0))
                .filter { !it.isRemoved && agent.worldReader.canSee(it) && agent.pickups.recentDump(it.blockPosition(), idString(it.item.itemId)) }
                .map { it.boundingBox }
        } else emptyList()
        return chooseMiningStand(playerPos, candidates, piles) { Hazards.isWater(world, it) }
    }

    // Vanilla picks up discarded stacks even on a trip that never targeted an item.
    // Prefer a clear approach among reachable stands, keeping dry footing first.
    internal fun chooseMiningStand(
        playerPos: BlockPos,
        candidates: List<BlockPos>,
        piles: List<AABB>,
        wet: (BlockPos) -> Boolean,
    ): BlockPos? {
        // Trace the standing player center with half the body size plus the pickup margin.
        val pickupZones = piles.map { it.inflate(1.3, 1.4, 1.3) }
        val from = Vec3.atBottomCenterOf(playerPos).add(0.0, 0.9, 0.0)
        fun crossesPile(stand: BlockPos): Boolean {
            if (pickupZones.isEmpty() || stand == playerPos) return false
            val to = Vec3.atBottomCenterOf(stand).add(0.0, 0.9, 0.0)
            return pickupZones.any { it.contains(to) || it.clip(from, to).isPresent }
        }
        return candidates.minWithOrNull(
            compareBy<BlockPos> { wet(it) }.thenBy { crossesPile(it) }.thenBy { it.distSqr(playerPos) }
        )
    }

    private fun canStandReach(agent: Agent, world: Level, stand: BlockPos, target: BlockPos): Boolean {
        val player = agent.client.player ?: return false
        val eye = Vec3(stand.x + 0.5, stand.y + 1.62, stand.z + 0.5)
        val center = Vec3.atCenterOf(target)
        val reach = minOf(player.blockInteractionRange(), 4.5) - 0.15
        if (eye.distanceToSqr(center) > reach * reach) return false
        val end = eye.add(center.subtract(eye).normalize().scale(reach))
        val hit = world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        return hit.type == HitResult.Type.BLOCK && hit.blockPos == target
    }

    private suspend fun ensurePickaxe(
        agent: Agent,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        if (MiningRequirements.check(agent, "obsidian").requiredTool == null) return null
        val sub = obtainSub(Identifier.parse("diamond_pickaxe"), 1)
        log += "obtain diamond_pickaxe (for obsidian): ${sub.firstLine()}"
        return if (MiningRequirements.check(agent, "obsidian").requiredTool == null) null
        else "cannot obtain obsidian without a diamond pickaxe and obtaining one failed: ${sub.lastLine()}"
    }

    private suspend fun ensureFilledBucket(
        agent: Agent,
        bucketPath: String,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        val id = Identifier.parse(bucketPath)
        if (agent.inventoryOps.countItem(id) > 0) return null
        val r = obtainSub(id, 1)
        log += "ensure $bucketPath: ${r.firstLine()}"
        return if (agent.inventoryOps.countItem(id) > 0) null
        else "casting obsidian needs a $bucketPath and getting one failed: ${r.lastLine()}"
    }

    private fun findGroundY(world: Level, x: Int, yAround: Int, z: Int): Int? {
        for (y in yAround + 2 downTo yAround - 4) {
            val pos = BlockPos(x, y, z)
            val state = world.getBlockState(pos)
            if (state.isAir || !state.fluidState.isEmpty) continue
            if (world.getBlockState(pos.above()).isAir) return y
        }
        return null
    }

    private fun String.firstLine(): String = lineSequence().first().trim()
    private fun String.lastLine(): String = lineSequence().lastOrNull()?.trim() ?: ""
}
