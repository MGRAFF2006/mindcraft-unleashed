package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.chunk.status.ChunkStatus
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import kotlin.math.abs

enum class ObsidianTier {
    DRY_SOLID,
    SHALLOW_DROP,
    LAVA_CRUST_WET,
    LAVA_CRUST_DRY,
    UNSAFE,
}

data class UnlitPortal(val anchor: BlockPos, val axis: Direction.Axis, val floor: List<BlockPos>)

internal object PortalProtection {
    private const val MAX_SPAN = 21
    private const val MAX_INTERIOR = MAX_SPAN * MAX_SPAN

    // closed 2x3+ air rectangle framed by obsidian on all 4 sides in XY or ZY
    fun isIntactPortalFrame(pos: BlockPos, isObsidian: (BlockPos) -> Boolean, isAir: (BlockPos) -> Boolean): Boolean {
        for (axis in listOf(Direction.Axis.X, Direction.Axis.Z)) {
            val right = if (axis == Direction.Axis.X) Direction.EAST else Direction.SOUTH
            for (du in -1..1) for (dy in -1..1) {
                if (du == 0 && dy == 0) continue
                val seed = pos.relative(right, du).above(dy)
                if (!isAir(seed)) continue
                if (closedObsidianRect(seed, right, isObsidian, isAir) != null) return true
            }
        }
        return false
    }

    fun findUnlitPortal(
        candidates: Iterable<BlockPos>,
        isObsidian: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
    ): UnlitPortal? {
        val checkedAir = HashSet<Pair<BlockPos, Direction.Axis>>()
        for (obs in candidates) {
            for (axis in listOf(Direction.Axis.X, Direction.Axis.Z)) {
                val right = if (axis == Direction.Axis.X) Direction.EAST else Direction.SOUTH
                for (dir in listOf(Direction.UP, right, right.opposite)) {
                    val seed = obs.relative(dir)
                    if (!isAir(seed) || !checkedAir.add(seed to axis)) continue
                    val rect = closedObsidianRect(seed, right, isObsidian, isAir) ?: continue
                    val (anchor, width, _) = rect
                    val floor = (0 until width).map { anchor.relative(right, it).below() }
                    return UnlitPortal(anchor, axis, floor)
                }
            }
        }
        return null
    }

    private fun closedObsidianRect(
        seed: BlockPos,
        right: Direction,
        isObsidian: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
    ): Triple<BlockPos, Int, Int>? {
        val cells = HashSet<BlockPos>()
        val queue = ArrayDeque<BlockPos>()
        queue.add(seed)
        cells.add(seed)
        var minU = 0
        var maxU = 0
        var minY = 0
        var maxY = 0

        fun localU(p: BlockPos) = (p.x - seed.x) * right.stepX + (p.z - seed.z) * right.stepZ

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (nb in listOf(cur.relative(right), cur.relative(right.opposite), cur.above(), cur.below())) {
                if (nb in cells || isObsidian(nb)) continue
                if (!isAir(nb)) return null
                val u = localU(nb)
                val y = nb.y - seed.y
                minU = minOf(minU, u)
                maxU = maxOf(maxU, u)
                minY = minOf(minY, y)
                maxY = maxOf(maxY, y)
                if (maxU - minU + 1 > MAX_SPAN || maxY - minY + 1 > MAX_SPAN || cells.size >= MAX_INTERIOR) return null
                cells.add(nb)
                queue.add(nb)
            }
        }

        val width = maxU - minU + 1
        val height = maxY - minY + 1
        if (width < 2 || height < 3 || cells.size != width * height) return null
        val anchor = seed.relative(right, minU).above(minY)
        for (u in 0 until width) {
            if (!isObsidian(anchor.relative(right, u).below())) return null
            if (!isObsidian(anchor.relative(right, u).above(height))) return null
        }
        for (y in 0 until height) {
            if (!isObsidian(anchor.relative(right, -1).above(y))) return null
            if (!isObsidian(anchor.relative(right, width).above(y))) return null
        }
        return Triple(anchor, width, height)
    }

    fun classify(
        pos: BlockPos,
        isSolid: (BlockPos) -> Boolean,
        isLava: (BlockPos) -> Boolean,
        waterBacked: Boolean,
        dropBelow: Int,
        landingSafe: Boolean,
        isNether: Boolean,
    ): ObsidianTier {
        if (isLava(pos.above())) return ObsidianTier.UNSAFE
        if (Direction.Plane.HORIZONTAL.any { isLava(pos.relative(it)) }) return ObsidianTier.UNSAFE
        if (isSolid(pos.below())) return ObsidianTier.DRY_SOLID
        if (isLava(pos.below())) {
            if (isNether) return ObsidianTier.UNSAFE
            return if (waterBacked) ObsidianTier.LAVA_CRUST_WET else ObsidianTier.LAVA_CRUST_DRY
        }
        return if (dropBelow <= Hazards.SAFE_DROP && landingSafe) ObsidianTier.SHALLOW_DROP else ObsidianTier.UNSAFE
    }

    // main thread only
    fun protectedObsidian(agent: Agent, world: Level, center: BlockPos, radius: Int): Set<BlockPos> {
        val protected = HashSet<BlockPos>()
        val scanRadius = radius + 24
        val cr = (scanRadius + 15) / 16
        val bcx = center.x shr 4
        val bcz = center.z shr 4
        val secCount = world.sectionsCount

        for (dcx in -cr..cr) for (dcz in -cr..cr) {
            val chunk = world.chunkSource.getChunk(bcx + dcx, bcz + dcz, ChunkStatus.FULL, false) ?: continue
            for (si in 0 until secCount) {
                val cs = chunk.getSection(si)
                if (cs.hasOnlyAir() || !cs.maybeHas { it.`is`(Blocks.NETHER_PORTAL) }) continue
                val minY = world.getSectionYFromSectionIndex(si) shl 4
                for (ly in 0..15) for (lz in 0..15) for (lx in 0..15) {
                    if (!cs.getBlockState(lx, ly, lz).`is`(Blocks.NETHER_PORTAL)) continue
                    val portalPos = BlockPos(((bcx + dcx) shl 4) + lx, minY + ly, ((bcz + dcz) shl 4) + lz)
                    for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
                        protected.add(portalPos.offset(dx, dy, dz))
                    }
                }
            }
        }

        val anchors = buildList {
            agent.memoryBank.recall("portal_overworld_side")?.let(::add)
            agent.memoryBank.recall("portal_nether_side")?.let(::add)
            if (agent.navigation.isAvailable) {
                agent.navigation.getWaypoints()
                    .filter { it.name.contains("portal", ignoreCase = true) }
                    .forEach { add(BlockPos(it.location.x, it.location.y, it.location.z)) }
            }
        }
        for (a in anchors) {
            if (abs(a.x - center.x) > scanRadius || abs(a.z - center.z) > scanRadius) continue
            for (dx in -6..6) for (dz in -6..6) for (dy in -2..6) {
                val p = a.offset(dx, dy, dz)
                if (world.getBlockState(p).`is`(Blocks.OBSIDIAN)) protected.add(p)
            }
        }

        return protected
    }
}
