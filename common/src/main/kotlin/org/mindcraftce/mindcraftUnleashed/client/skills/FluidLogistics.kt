package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlockContainer
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.MiningRequirements
import kotlin.math.abs
import kotlin.math.hypot

enum class FluidKind(val fluidId: String, val filledBucketId: String) {
    WATER("water", "water_bucket"),
    LAVA("lava", "lava_bucket"),
}

data class ScoopSpot(
    val stand: BlockPos,
    val source: BlockPos,
    val aim: Vec3,
    val sneak: Boolean,
    val dy: Int,
    val horizSq: Int,
    val cardinal: Boolean,
    val escapeNeighbors: Int,
)

data class FluidPool(
    val y: Int,
    val sourceCount: Int,
    val centroid: BlockPos,
    val spots: List<ScoopSpot>,
    val score: Double,
)

data class WellSite(
    val stand: BlockPos,
    val cells: List<BlockPos>,
    val pourA: BlockPos,
    val pourB: BlockPos,
)

internal object FluidScoop {
    val AIM_HEIGHTS = doubleArrayOf(0.55, 0.74, 0.35)

    fun standOffsets(isLava: Boolean): List<Triple<Int, Int, Int>> = buildList {
        val dys = if (isLava) intArrayOf(1, 2, 0) else intArrayOf(1, 0, 2)
        for (dy in dys) {
            for (dx in -2..2) for (dz in -2..2) {
                val hSq = dx * dx + dz * dz
                if (hSq !in 1..5) continue
                // at dy == 0 near lava stay 2+ away, outside DangerAvoidanceMode's 3x2x3 box
                if (isLava && dy == 0 && maxOf(abs(dx), abs(dz)) < 2) continue
                add(Triple(dx, dy, dz))
            }
        }
    }

    fun isSafeStand(
        pos: BlockPos,
        isLava: Boolean,
        sturdyFloor: (BlockPos) -> Boolean,
        unsafeFloor: (BlockPos) -> Boolean,
        passable: (BlockPos) -> Boolean,
        isBurnHazard: (BlockPos) -> Boolean,
        isFluid: (BlockPos) -> Boolean,
    ): Boolean {
        val floor = pos.below()
        if (!sturdyFloor(floor) || unsafeFloor(floor)) return false
        if (!passable(pos) || !passable(pos.above())) return false
        if (isLava && (isFluid(pos) || isFluid(pos.above()))) return false
        if (isBurnHazard(pos.above(2))) return false
        for (dx in -1..1) for (dz in -1..1) {
            if (isBurnHazard(pos.offset(dx, 0, dz)) || isBurnHazard(pos.offset(dx, 1, dz))) return false
        }
        return true
    }

    fun escapeNeighbors(pos: BlockPos, standOk: (BlockPos) -> Boolean, passable: (BlockPos) -> Boolean): Int {
        var count = 0
        for (dir in Direction.Plane.HORIZONTAL) {
            val ok = (-1..1).any { dy ->
                val next = pos.relative(dir).above(dy)
                val clearHead = when (dy) {
                    1 -> passable(pos.above(2))
                    -1 -> passable(next.above(2))
                    else -> true
                }
                clearHead && standOk(next)
            }
            if (ok) count++
        }
        return count
    }

    fun rankSpots(spots: List<ScoopSpot>, playerPos: BlockPos, isLava: Boolean): List<ScoopSpot> =
        spots.sortedWith(
            compareBy<ScoopSpot> { dyRank(it.dy, isLava) }
                .thenBy { -it.escapeNeighbors }
                .thenBy { !it.cardinal }
                .thenBy { it.horizSq }
                .thenBy { it.stand.distSqr(playerPos) }
        )

    private fun dyRank(dy: Int, isLava: Boolean): Int = when {
        isLava && dy == 1 -> 0
        isLava && dy == 2 -> 1
        isLava -> 2
        dy == 1 -> 0
        dy == 0 -> 1
        else -> 2
    }

    fun scorePool(best: ScoopSpot, spotCount: Int, sourceCount: Int, playerPos: BlockPos, desiredSources: Int): Double {
        val hDist = hypot((best.stand.x - playerPos.x).toDouble(), (best.stand.z - playerPos.z).toDouble())
        val vDist = abs(best.stand.y - playerPos.y).toDouble()
        val sizeTerm = when {
            sourceCount >= desiredSources -> -30.0 - minOf(sourceCount, 32) * 0.8
            desiredSources == 1 && sourceCount == 1 -> 15.0
            else -> (desiredSources - sourceCount) * 8.0
        }
        val shoreTerm = (if (best.escapeNeighbors >= 2) -10.0 else 10.0) - minOf(spotCount, 10) * 1.5
        return hDist + 1.5 * vDist + sizeTerm + shoreTerm
    }

    // exact number of empty buckets we can fill without dropping a full one
    fun maxBatchFill(stackSizes: List<Int>, freeSlots: Int, want: Int): Int {
        if (want <= 0 || stackSizes.isEmpty()) return 0
        var slots = freeSlots
        var filled = 0
        for (size in stackSizes.sorted()) {
            var left = size
            while (left > 0 && filled < want) {
                if (left == 1) {
                    left = 0
                    filled++
                } else if (slots > 0) {
                    slots--
                    left--
                    filled++
                } else {
                    break
                }
            }
        }
        return filled
    }

    fun findWellSite(
        origin: BlockPos,
        radius: Int,
        isSolid: (BlockPos) -> Boolean,
        isDiggableOrAir: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
        isHazard: (BlockPos) -> Boolean,
    ): WellSite? {
        for (r in 2..radius) {
            for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dz)) != r) continue
                for (dy in -2..2) {
                    val base = origin.offset(dx, dy, dz)
                    val cells = listOf(base, base.east(), base.south(), base.east().south())
                    if (!cells.all { isDiggableOrAir(it) && isSolid(it.below()) && isAir(it.above()) }) continue
                    val perimeter = listOf(
                        base.north(), base.east().north(),
                        base.west(), base.south().west(),
                        base.east(2), base.south().east(2),
                        base.south(2), base.east().south(2),
                    )
                    if (!perimeter.all(isSolid)) continue
                    val stand = base.west().above()
                    if (!isAir(stand) || !isAir(stand.above()) || !isSolid(stand.below())) continue
                    val nearHazard = (-2..3).any { hx ->
                        (-2..3).any { hz ->
                            (-1..2).any { hy -> isHazard(base.offset(hx, hy, hz)) }
                        }
                    }
                    if (nearHazard) continue
                    return WellSite(stand, cells, cells[0], cells[3])
                }
            }
        }
        return null
    }
}

object FluidLogistics {
    private val EMPTY_BUCKET = Identifier.parse("minecraft:bucket")
    private val WATER_BUCKET = Identifier.parse("minecraft:water_bucket")
    private const val SLICE_BUDGET_NS = 2_000_000L
    private const val POOL_CAP = 64
    private const val MAX_EDGE_SOURCES = 2048
    private const val MAX_POOLS_TRY = 4
    private const val MAX_SPOTS_PER_POOL = 3
    private const val LAVA_STAGE_STEP = 24

    suspend fun findPools(
        agent: Agent,
        kind: FluidKind,
        radius: Int = 128,
        desiredSources: Int = 1,
        yRange: IntRange? = null,
    ): List<FluidPool> {
        val world = agent.client.level ?: return emptyList()
        val center = onMainThread { agent.client.player?.blockPosition() } ?: return emptyList()
        val targetState = if (kind == FluidKind.LAVA) Blocks.LAVA.defaultBlockState() else Blocks.WATER.defaultBlockState()
        val isLava = kind == FluidKind.LAVA
        if (agent.fairPlay) return onMainThread {
            val player = agent.client.player ?: return@onMainThread emptyList()
            val visited = HashSet<Long>()
            agent.worldReader.visibleBlocks().asSequence().filter { (pos, state) ->
                state === targetState && (yRange == null || pos.y in yRange) &&
                    pos.distSqr(center) <= radius.toDouble() * radius && world.getBlockState(pos.above()).isAir
            }.mapNotNull { (pos, _) ->
                if (pos.asLong() in visited) null
                else clusterPool(agent, world, player, center, pos, targetState, kind, desiredSources, visited)
            }.sortedBy { it.score }.toList()
        }
        val chunkRadius = (radius + 15) / 16
        val radiusSq = radius.toLong() * radius
        val perChunkCap = if (isLava) 96 else 64

        val rings = (0..chunkRadius).map { ring ->
            buildList {
                for (dcx in -ring..ring) for (dcz in -ring..ring) {
                    if (maxOf(abs(dcx), abs(dcz)) == ring) add(dcx to dcz)
                }
            }.sortedBy { (x, z) -> x * x + z * z }
        }

        val edgeSources = ArrayList<BlockPos>()
        val visitedPool = HashSet<Long>()
        val pools = ArrayList<FluidPool>()
        val baseCx = center.x shr 4
        val baseCz = center.z shr 4
        val playerSecY = world.getSectionIndex(center.y)

        for ((ringIdx, ring) in rings.withIndex()) {
            var idx = 0
            while (idx < ring.size && edgeSources.size < MAX_EDGE_SOURCES) {
                onMainThread {
                    val startNs = System.nanoTime()
                    while (idx < ring.size && edgeSources.size < MAX_EDGE_SOURCES) {
                        val (dcx, dcz) = ring[idx++]
                        val cx = baseCx + dcx
                        val cz = baseCz + dcz
                        val chunk = world.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue
                        val secCount = world.sectionsCount
                        val secOrder = (0 until secCount).sortedBy { abs(it - playerSecY) }
                        var chunkHits = 0
                        for (secIdx in secOrder) {
                            val secY = world.getSectionYFromSectionIndex(secIdx)
                            val minY = secY shl 4
                            val maxY = minY + 15
                            if (yRange != null && (maxY < yRange.first || minY > yRange.last)) continue
                            val cs = chunk.getSection(secIdx)
                            if (cs.hasOnlyAir() || !cs.hasFluid()) continue
                            if (!cs.maybeHas { it === targetState }) continue
                            val aboveSec = if (secIdx + 1 < secCount) chunk.getSection(secIdx + 1) else null
                            for (ly in 15 downTo 0) {
                                val wy = minY + ly
                                if (yRange != null && wy !in yRange) continue
                                for (lz in 0..15) for (lx in 0..15) {
                                    if (cs.getBlockState(lx, ly, lz) !== targetState) continue
                                    val above = if (ly < 15) cs.getBlockState(lx, ly + 1, lz)
                                        else aboveSec?.getBlockState(lx, 0, lz) ?: Blocks.AIR.defaultBlockState()
                                    if (!above.isAir) continue
                                    val wx = (cx shl 4) + lx
                                    val wz = (cz shl 4) + lz
                                    val dx = (wx - center.x).toLong()
                                    val dz = (wz - center.z).toLong()
                                    if (dx * dx + dz * dz > radiusSq) continue
                                    val pos = BlockPos(wx, wy, wz)
                                    val isShore = Direction.Plane.HORIZONTAL.any { d ->
                                        world.getBlockState(pos.relative(d)) !== targetState ||
                                            world.getBlockState(pos.relative(d, 2)) !== targetState
                                    }
                                    if (!isShore) continue
                                    edgeSources.add(pos)
                                    if (++chunkHits >= perChunkCap || edgeSources.size >= MAX_EDGE_SOURCES) break
                                }
                                if (chunkHits >= perChunkCap || edgeSources.size >= MAX_EDGE_SOURCES) break
                            }
                            if (chunkHits >= perChunkCap || edgeSources.size >= MAX_EDGE_SOURCES) break
                        }
                        if (System.nanoTime() - startNs > SLICE_BUDGET_NS) break
                    }
                }
                if (idx < ring.size) delay(20)
            }

            if (edgeSources.isNotEmpty()) {
                val batch = edgeSources.toList()
                edgeSources.clear()
                onMainThread {
                    val player = agent.client.player ?: return@onMainThread
                    val playerPos = player.blockPosition()
                    for (seed in batch) {
                        if (seed.asLong() in visitedPool) continue
                        clusterPool(agent, world, player, playerPos, seed, targetState, kind, desiredSources, visitedPool)
                            ?.let { pools.add(it) }
                    }
                }
            }

            val goodNear = pools.count { it.sourceCount >= desiredSources && abs(it.y - center.y) <= 24 }
            if (ringIdx >= 2 && goodNear >= 1) break
            if (ringIdx >= 4 && pools.size >= 3 && pools.any { it.sourceCount >= desiredSources }) break
        }

        return pools.sortedBy { it.score }
    }

    private fun clusterPool(
        agent: Agent,
        world: Level,
        player: LocalPlayer,
        playerPos: BlockPos,
        seed: BlockPos,
        targetState: BlockState,
        kind: FluidKind,
        desiredSources: Int,
        visitedPool: MutableSet<Long>,
    ): FluidPool? {
        val queue = ArrayDeque<BlockPos>()
        val comp = ArrayList<BlockPos>()
        val edges = ArrayList<BlockPos>()
        queue.add(seed)
        visitedPool.add(seed.asLong())

        while (queue.isNotEmpty() && comp.size < POOL_CAP) {
            val cur = queue.removeFirst()
            comp.add(cur)
            var isEdge = false
            for (dir in Direction.Plane.HORIZONTAL) {
                val next = cur.relative(dir)
                if (!agent.worldReader.canSee(next)) {
                    isEdge = true
                    continue
                }
                val st = world.getBlockState(next)
                if (st === targetState && world.getBlockState(next.above()).isAir) {
                    if (visitedPool.add(next.asLong())) queue.add(next)
                } else {
                    isEdge = true
                }
            }
            if (isEdge) edges.add(cur)
        }
        if (edges.isEmpty()) edges.add(seed)

        val step = maxOf(1, edges.size / 32)
        val byStand = HashMap<BlockPos, ScoopSpot>()
        val isLava = kind == FluidKind.LAVA
        for (i in edges.indices step step) {
            for (spot in findSpotsAround(agent, world, player, edges[i], isLava)) {
                val existing = byStand[spot.stand]
                if (existing == null || spot.horizSq < existing.horizSq) byStand[spot.stand] = spot
            }
        }
        if (byStand.isEmpty()) return null

        val ranked = FluidScoop.rankSpots(byStand.values.toList(), playerPos, isLava)
        val cx = comp.sumOf { it.x } / comp.size
        val cz = comp.sumOf { it.z } / comp.size
        val score = FluidScoop.scorePool(ranked.first(), ranked.size, comp.size, playerPos, desiredSources)
        return FluidPool(seed.y, comp.size, BlockPos(cx, seed.y, cz), ranked, score)
    }

    fun findScoopSpotFor(agent: Agent, sourcePos: BlockPos, kind: FluidKind): ScoopSpot? {
        val world = agent.client.level ?: return null
        val player = agent.client.player ?: return null
        if (!agent.worldReader.canSee(sourcePos)) return null
        val spots = findSpotsAround(agent, world, player, sourcePos, kind == FluidKind.LAVA)
        return FluidScoop.rankSpots(spots, player.blockPosition(), kind == FluidKind.LAVA).firstOrNull()
    }

    private fun findSpotsAround(
        agent: Agent,
        world: Level,
        player: LocalPlayer,
        sourcePos: BlockPos,
        isLava: Boolean,
    ): List<ScoopSpot> {
        val playerPos = player.blockPosition()
        val maxReach = minOf(player.blockInteractionRange(), 4.5) - 0.15
        val maxReachSq = maxReach * maxReach
        fun standOk(p: BlockPos) = FluidScoop.isSafeStand(
            pos = p,
            isLava = isLava,
            sturdyFloor = { world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
            unsafeFloor = { unsafeFloorBlock(world, it) },
            passable = { Hazards.isPassable(world, it) },
            isBurnHazard = { Hazards.isBurnHazard(world, it) },
            isFluid = { !world.getFluidState(it).isEmpty },
        )

        val out = ArrayList<ScoopSpot>()
        for ((dx, dy, dz) in FluidScoop.standOffsets(isLava)) {
            val stand = sourcePos.offset(dx, dy, dz)
            if (agent.navigation.recentFailCount(stand) >= 2) continue
            if (agent.navigation.recentBlockHazardAbort(stand, playerPos) != null) continue
            if (!standOk(stand)) continue
            val escape = FluidScoop.escapeNeighbors(stand, ::standOk) { Hazards.isPassable(world, it) }
            if (isLava && escape < 1) continue
            val aim = verifyScoopAim(world, player, stand, sourcePos, isLava, maxReach, maxReachSq) ?: continue
            out.add(ScoopSpot(stand, sourcePos, aim.first, aim.second, dy, dx * dx + dz * dz, dx == 0 || dz == 0, escape))
        }
        return out
    }

    private fun unsafeFloorBlock(world: Level, pos: BlockPos): Boolean {
        val st = world.getBlockState(pos)
        return Hazards.isBurnHazard(world, pos) ||
            st.`is`(Blocks.MAGMA_BLOCK) || st.`is`(Blocks.CAMPFIRE) ||
            st.`is`(Blocks.SOUL_CAMPFIRE) || st.`is`(Blocks.CACTUS)
    }

    private fun verifyScoopAim(
        world: Level,
        player: LocalPlayer,
        stand: BlockPos,
        sourcePos: BlockPos,
        isLava: Boolean,
        maxReach: Double,
        maxReachSq: Double,
    ): Pair<Vec3, Boolean>? {
        val poses = if (isLava) listOf(1.27 to true, 1.62 to false) else listOf(1.62 to false)
        for ((eyeH, sneak) in poses) {
            val eye = Vec3(stand.x + 0.5, stand.y + eyeH, stand.z + 0.5)
            for (oy in FluidScoop.AIM_HEIGHTS) {
                val aim = Vec3(sourcePos.x + 0.5, sourcePos.y + oy, sourcePos.z + 0.5)
                if (eye.distanceToSqr(aim) > maxReachSq) continue
                val end = eye.add(aim.subtract(eye).normalize().scale(maxReach))
                val hit = world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.SOURCE_ONLY, player))
                if (hit.type == HitResult.Type.BLOCK && hit.blockPos == sourcePos) return aim to sneak
            }
        }
        return null
    }

    fun emptyBucketStackSizes(agent: Agent): Pair<List<Int>, Int> {
        val inv = agent.client.player?.inventory ?: return emptyList<Int>() to 0
        val sizes = ArrayList<Int>()
        var free = 0
        for (i in 0 until Inventory.INVENTORY_SIZE) {
            val st = inv.getItem(i)
            when {
                st.isEmpty -> free++
                st.itemId == EMPTY_BUCKET -> sizes.add(st.count)
            }
        }
        return sizes to free
    }

    suspend fun scoop(
        agent: Agent,
        kind: FluidKind,
        count: Int = 1,
        desiredPoolSources: Int = count,
        knownPools: List<FluidPool>? = null,
        ready: suspend () -> Boolean = { true },
    ): Int {
        val filledId = Identifier.parse(kind.filledBucketId)
        val (sizes, free) = onMainThread { emptyBucketStackSizes(agent) }
        val targetCount = FluidScoop.maxBatchFill(sizes, free, count)
        if (targetCount <= 0) return 0

        val pools = knownPools ?: findPools(agent, kind, radius = 128, desiredSources = desiredPoolSources)
        if (pools.isEmpty()) return 0

        val isLava = kind == FluidKind.LAVA
        val targetState = if (isLava) Blocks.LAVA.defaultBlockState() else Blocks.WATER.defaultBlockState()
        var filled = 0

        return agent.navigation.preservingFluids {
            for (pool in pools.take(MAX_POOLS_TRY)) {
                if (filled >= targetCount) break
                val chosenSpots = pickDiverseSpots(pool.spots, MAX_SPOTS_PER_POOL)
                for (spot in chosenSpots) {
                    if (filled >= targetCount) break
                    if (!ready()) return@preservingFluids filled
                    val nav = agent.navigation.goToOutcome(spot.stand, 60_000)
                    if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
                        agent.modeRunner.awaitSafetyIdle()
                        onMainThread { agent.client.player?.blockPosition() }?.let {
                            agent.navigation.recordBlockHazardAbort(spot.stand, it, nav.cause)
                        }
                        continue
                    }
                    if (nav.result == PathResult.TOO_FAR) return@preservingFluids filled
                    if (nav.result != PathResult.SUCCESS) {
                        val close = onMainThread { agent.client.player?.blockPosition()?.distManhattan(spot.stand) ?: 99 } <= 1
                        if (!close) continue
                    }

                    if (!ready()) return@preservingFluids filled
                    agent.building.centerOn(spot.stand)
                    filled += scoopFromCurrentStand(agent, targetState, filledId, isLava, spot.source, targetCount - filled)
                }
            }
            filled
        }
    }

    private fun pickDiverseSpots(spots: List<ScoopSpot>, limit: Int): List<ScoopSpot> {
        val picked = ArrayList<ScoopSpot>(limit)
        for (s in spots) {
            if (picked.size >= limit) break
            if (picked.all { it.stand.distSqr(s.stand) >= 9.0 }) picked.add(s)
        }
        for (s in spots) {
            if (picked.size >= limit) break
            if (s !in picked) picked.add(s)
        }
        return picked
    }

    private suspend fun scoopFromCurrentStand(
        agent: Agent,
        targetState: BlockState,
        filledId: Identifier,
        isLava: Boolean,
        preferred: BlockPos,
        need: Int,
    ): Int {
        val world = agent.client.level ?: return 0
        var got = 0
        repeat(need) {
            if (agent.inventoryOps.countItem(EMPTY_BUCKET) == 0) return got
            val live = onMainThread { findLiveReachableSource(agent, world, targetState, preferred, isLava) } ?: return got
            if (!agent.inventoryOps.equip(EMPTY_BUCKET)) return got
            val before = agent.inventoryOps.countItem(filledId)
            val clicked = agent.blockInteraction.useBucketAt(
                expectedItem = EMPTY_BUCKET,
                aim = live.second,
                fluidMode = ClipContext.Fluid.SOURCE_ONLY,
                sneak = live.third,
            ) { hit -> hit.blockPos == live.first }
            if (!clicked) return got
            if (awaitUntil(650, 50) { agent.inventoryOps.countItem(filledId) > before }) {
                got++
                delay(100)
            } else {
                return got
            }
        }
        return got
    }

    private fun findLiveReachableSource(
        agent: Agent,
        world: Level,
        targetState: BlockState,
        preferred: BlockPos,
        isLava: Boolean,
    ): Triple<BlockPos, Vec3, Boolean>? {
        val player = agent.client.player ?: return null
        val feet = player.blockPosition()
        val maxReach = minOf(player.blockInteractionRange(), 4.5) - 0.1
        val maxReachSq = maxReach * maxReach
        val candidates = buildList {
            add(preferred)
            for (dx in -3..3) for (dz in -3..3) for (dy in -2..0) {
                val p = feet.offset(dx, dy, dz)
                if (p != preferred) add(p)
            }
        }.sortedBy { if (it == preferred) -1.0 else it.distSqr(feet) }

        for (src in candidates) {
            if (!agent.worldReader.canSee(src) || world.getBlockState(src) !== targetState || !world.getBlockState(src.above()).isAir) continue
            val hit = verifyScoopAim(world, player, feet, src, isLava, maxReach, maxReachSq) ?: continue
            return Triple(src, hit.first, hit.second)
        }
        return null
    }

    suspend fun ensureLavaPool(
        agent: Agent, desiredSources: Int, log: MutableList<String>, ready: suspend () -> Boolean = { true }
    ): List<FluidPool> {
        if (!ready()) return emptyList()
        val world = agent.client.level ?: return emptyList()
        val startPos = onMainThread { agent.client.player?.blockPosition() } ?: return emptyList()
        val initial = findPools(agent, FluidKind.LAVA, radius = 128, desiredSources = desiredSources)
        if (initial.any { abs(it.y - startPos.y) <= 40 }) return initial

        val targetY = when {
            world.dimension() == Level.NETHER -> 33
            world.minY < -32 -> -52
            else -> world.minY + 12
        }

        if (MiningRequirements.check(agent, "deepslate").requiredTool != null) {
            val dirs = listOf(160 to 0, 0 to 160)
            for ((dx, dz) in dirs) {
                if (!ready()) return emptyList()
                val here = onMainThread { agent.client.player?.blockPosition() } ?: break
                agent.navigation.exploreUntilFoundOutcome(here.x + dx, here.z + dz, 60_000) {
                    hasNearbySourceFast(agent, Blocks.LAVA.defaultBlockState(), 32)
                }
                val found = findPools(agent, FluidKind.LAVA, radius = 96, desiredSources = desiredSources)
                if (found.isNotEmpty()) return found
            }
            return initial
        }

        if (world.dimension() != Level.NETHER && agent.inventoryOps.countItem(WATER_BUCKET) == 0 &&
            agent.inventoryOps.countItem(EMPTY_BUCKET) > 0
        ) {
            val waterNear = findPools(agent, FluidKind.WATER, radius = 48, desiredSources = 1)
            if (waterNear.isNotEmpty()) {
                val got = scoop(agent, FluidKind.WATER, count = 1, knownPools = waterNear, ready = ready)
                if (got > 0) log += "filled safety water_bucket before descending for lava"
            }
        }

        var lateralShifts = 0
        repeat(8) {
            if (!ready()) return emptyList()
            val cur = onMainThread { agent.client.player?.blockPosition() } ?: return emptyList()
            val local = findPools(agent, FluidKind.LAVA, radius = 64, desiredSources = desiredSources, yRange = (cur.y - 24)..(cur.y + 24))
            if (local.isNotEmpty()) return local
            if (cur.y <= targetY + 4) return@repeat

            val stageY = maxOf(targetY, cur.y - LAVA_STAGE_STEP)
            val recent = agent.navigation.recentYHazardAbort(stageY, cur)
            if (recent != null) {
                if (++lateralShifts > 3) return@repeat
                shiftAwayFrom(agent, cur, recent.hazardPos, lateralShifts)
                return@repeat
            }

            val nav = agent.navigation.goToYLevelOutcome(stageY, 60_000)
            val after = onMainThread { agent.client.player?.blockPosition() } ?: cur
            if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
                agent.modeRunner.awaitSafetyIdle()
                agent.navigation.recordYHazardAbort(stageY, cur.y, after, nav.cause)
                val opp = findPools(agent, FluidKind.LAVA, radius = 32, desiredSources = desiredSources, yRange = (after.y - 12)..(after.y + 12))
                if (opp.isNotEmpty()) return opp
                if (++lateralShifts > 3) return@repeat
                if (!ready()) return emptyList()
                shiftAwayFrom(agent, after, nav.cause.pos ?: after, lateralShifts)
            } else if (nav.result != PathResult.SUCCESS && abs(after.y - cur.y) < 4) {
                if (++lateralShifts > 3) return@repeat
                if (!ready()) return emptyList()
                shiftAwayFrom(agent, after, after, lateralShifts)
            }
        }

        val atDepth = findPools(agent, FluidKind.LAVA, radius = 128, desiredSources = desiredSources)
        if (atDepth.isNotEmpty()) return atDepth

        for ((dx, dz) in listOf(96 to 0, 0 to 96)) {
            if (!ready()) return emptyList()
            val here = onMainThread { agent.client.player?.blockPosition() } ?: break
            agent.navigation.exploreUntilFoundOutcome(here.x + dx, here.z + dz, 45_000) {
                hasNearbySourceFast(agent, Blocks.LAVA.defaultBlockState(), 40)
            }
            val found = findPools(agent, FluidKind.LAVA, radius = 128, desiredSources = desiredSources)
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private suspend fun shiftAwayFrom(agent: Agent, cur: BlockPos, hazard: BlockPos, attempt: Int) {
        val rawDx = cur.x - hazard.x
        val rawDz = cur.z - hazard.z
        val (ux, uz) = when {
            rawDx == 0 && rawDz == 0 -> when (attempt % 4) {
                0 -> 1 to 0
                1 -> 0 to 1
                2 -> -1 to 0
                else -> 0 to -1
            }
            abs(rawDx) >= abs(rawDz) -> (if (rawDx >= 0) 1 else -1) to 0
            else -> 0 to (if (rawDz >= 0) 1 else -1)
        }
        val (sx, sz) = when (attempt % 3) {
            1 -> ux to uz
            2 -> -uz to ux
            else -> uz to -ux
        }
        agent.navigation.exploreOutcome(cur.x + sx * 20, cur.z + sz * 20, 25_000)
    }

    private fun hasNearbySourceFast(
        agent: Agent,
        targetState: BlockState,
        radius: Int,
    ): Boolean {
        val world = agent.client.level ?: return false
        val center = agent.client.player?.blockPosition() ?: return false
        if (agent.fairPlay) return agent.worldReader.visibleBlocks().any { (pos, state) ->
            state === targetState && pos.distSqr(center) <= radius.toDouble() * radius
        }
        val cr = (radius + 15) / 16
        val bcx = center.x shr 4
        val bcz = center.z shr 4
        val minSec = world.getSectionIndex(maxOf(world.minY, center.y - 24))
        val maxSec = world.getSectionIndex(minOf(world.maxY - 1, center.y + 24))
        for (dcx in -cr..cr) for (dcz in -cr..cr) {
            val chunk = world.chunkSource.getChunk(bcx + dcx, bcz + dcz, ChunkStatus.FULL, false) ?: continue
            for (si in minSec..maxSec) {
                val cs = chunk.getSection(si)
                if (cs.hasOnlyAir() || !cs.hasFluid()) continue
                if (cs.maybeHas { it === targetState }) return true
            }
        }
        return false
    }

    suspend fun buildInfiniteWaterWell(agent: Agent, near: BlockPos, log: MutableList<String>): BlockPos? {
        val world = agent.client.level ?: return null
        if (world.dimension() == Level.NETHER) return null
        if (agent.inventoryOps.countItem(WATER_BUCKET) < 2) return null

        val site = onMainThread {
            FluidScoop.findWellSite(
                origin = near,
                radius = 8,
                isSolid = { Hazards.isSolid(world, it) && world.getBlockState(it).block !is LiquidBlockContainer },
                isDiggableOrAir = { p ->
                    val st = world.getBlockState(p)
                    st.isAir || (st.fluidState.isEmpty && !agent.blockInteraction.isOwnBlock(p) &&
                        st.getDestroySpeed(world, p) in 0f..5f)
                },
                isAir = { world.getBlockState(it).isAir },
                isHazard = { Hazards.isBurnHazard(world, it) },
            )
        } ?: return null

        if (agent.navigation.goTo(site.stand, 20_000) != PathResult.SUCCESS &&
            onMainThread { agent.client.player?.blockPosition() } != site.stand
        ) return null
        agent.building.centerOn(site.stand)

        for (cell in site.cells) {
            val st = onMainThread { world.getBlockState(cell) }
            if (!st.isAir) {
                agent.inventoryOps.equipBestTool(st.block)
                if (!agent.blockInteraction.dig(cell)) return null
            }
        }

        for (pour in listOf(site.pourA, site.pourB)) {
            if (!agent.inventoryOps.equip(WATER_BUCKET)) return null
            val floor = pour.below()
            val aim = Vec3(floor.x + 0.5, floor.y + 0.99, floor.z + 0.5)
            val ok = agent.blockInteraction.useBucketAt(WATER_BUCKET, aim, ClipContext.Fluid.NONE) { hit ->
                hit.blockPos == floor && hit.direction == Direction.UP
            }
            if (!ok || !awaitUntil(1_200, 50) { onMainThread { world.getFluidState(pour).isSource && Hazards.isWater(world, pour) } }) {
                return null
            }
        }

        val formed = awaitUntil(1_500, 100) {
            onMainThread { site.cells.all { world.getFluidState(it).isSource && Hazards.isWater(world, it) } }
        }
        if (!formed) return null

        // refill one bucket right away so the bot has a water_bucket plus a spare empty one
        if (agent.inventoryOps.equip(EMPTY_BUCKET)) {
            val before = agent.inventoryOps.countItem(WATER_BUCKET)
            val aim = Vec3.atCenterOf(site.pourA)
            if (agent.blockInteraction.useBucketAt(EMPTY_BUCKET, aim, ClipContext.Fluid.SOURCE_ONLY) { it.blockPos == site.pourA }) {
                awaitUntil(800, 50) { agent.inventoryOps.countItem(WATER_BUCKET) > before }
            }
        }
        log += "created 2x2 infinite water well at (${site.pourA.x}, ${site.pourA.y}, ${site.pourA.z})"
        return site.pourA
    }
}
