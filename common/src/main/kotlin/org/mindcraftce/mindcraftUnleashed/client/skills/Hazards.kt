package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

object Hazards {
    const val SAFE_DROP = 3

    data class DouseTarget(val aim: Vec3, val waterCell: BlockPos)

    data class RetreatPlan(
        val target: BlockPos,
        val extinguishInWater: Boolean = false,
        val immediateStep: BlockPos? = null,
    )

    fun cellAhead(x: Double, y: Int, z: Double, dx: Double, dz: Double, reach: Double = 1.0): BlockPos? {
        val len = hypot(dx, dz)
        if (len < 1e-3) return null
        return BlockPos(floor(x + dx / len * reach).toInt(), y, floor(z + dz / len * reach).toInt())
    }

    fun dropBelow(feet: BlockPos, solid: (BlockPos) -> Boolean, maxScan: Int = 8): Int {
        var n = 0
        var p = feet.below()
        while (n < maxScan && !solid(p)) {
            n++
            p = p.below()
        }
        return n
    }

    fun unsafeStep(cell: BlockPos, lava: (BlockPos) -> Boolean, solid: (BlockPos) -> Boolean): Boolean =
        lava(cell) || lava(cell.above()) || lava(cell.below()) ||
            (!solid(cell.below()) && dropBelow(cell, solid) > SAFE_DROP)

    fun isLava(level: Level, pos: BlockPos): Boolean = level.getBlockState(pos).`is`(Blocks.LAVA)

    fun isFire(level: Level, pos: BlockPos): Boolean = level.getBlockState(pos).let {
        it.`is`(Blocks.FIRE) || it.`is`(Blocks.SOUL_FIRE)
    }

    fun isBurnHazard(level: Level, pos: BlockPos): Boolean = isLava(level, pos) || isFire(level, pos)

    fun isWater(level: Level, pos: BlockPos): Boolean = level.getFluidState(pos).`is`(FluidTags.WATER)

    fun isPassable(level: Level, pos: BlockPos): Boolean = level.getBlockState(pos).let {
        !isBurnHazard(level, pos) && (it.isAir || it.getCollisionShape(level, pos).isEmpty)
    }

    fun isSolid(level: Level, pos: BlockPos): Boolean = level.getBlockState(pos).let {
        !it.isAir && it.fluidState.isEmpty && !it.getCollisionShape(level, pos).isEmpty
    }

    fun holds(level: Level, pos: BlockPos): Boolean = level.getBlockState(pos).let {
        it.isFaceSturdy(level, pos, Direction.UP) || !it.fluidState.isEmpty && !it.`is`(Blocks.LAVA)
    }

    fun unsafeAhead(level: Level, x: Double, y: Int, z: Double, dx: Double, dz: Double): Boolean {
        val cell = cellAhead(x, y, z, dx, dz) ?: return false
        return unsafeStep(cell, { isLava(level, it) }, { holds(level, it) })
    }

    // BucketItem.use() raycasts with Fluid.NONE so aim at a solid face through air/fluid
    fun waterDouseAim(
        feet: BlockPos,
        solid: (BlockPos) -> Boolean,
        maxDepth: Int = 3,
    ): DouseTarget? {
        if (solid(feet.below())) {
            return DouseTarget(Vec3(feet.x + 0.5, feet.y - 0.05, feet.z + 0.5), feet)
        }
        for (depth in 2..maxDepth) {
            val floor = feet.below(depth)
            if (solid(floor)) {
                return DouseTarget(Vec3(floor.x + 0.5, floor.y + 0.95, floor.z + 0.5), floor.above())
            }
        }
        for (level in listOf(feet, feet.below())) {
            if (solid(level)) continue
            for (dir in Direction.Plane.HORIZONTAL) {
                if (solid(level.relative(dir))) {
                    val aim = Vec3.atCenterOf(level).relative(dir, 0.55)
                    return DouseTarget(aim, level)
                }
            }
        }
        return null
    }

    fun findSafeRetreat(
        origin: BlockPos,
        maxRadius: Int = 8,
        preferWater: Boolean = false,
        passable: (BlockPos) -> Boolean,
        holds: (BlockPos) -> Boolean,
        isHazard: (BlockPos) -> Boolean,
        isWater: (BlockPos) -> Boolean = { false },
    ): RetreatPlan? = search(origin, maxRadius, preferWater, passable, holds, isHazard, isWater)

    // Look for a walkable detour after a blocked climb. Unlike emergency retreat,
    // a suggestion must clear the full exclusion zone and must not cross fire or lava.
    internal fun detour(
        origin: BlockPos, passable: (BlockPos) -> Boolean, holds: (BlockPos) -> Boolean,
        isHazard: (BlockPos) -> Boolean, clear: (BlockPos) -> Boolean
    ): BlockPos? = search(origin, HazardAbortGuard.DEFAULT_Y_CLEARANCE + 4, false,
        passable, holds, isHazard, { false }, clear)?.target

    private fun search(
        origin: BlockPos, maxRadius: Int, preferWater: Boolean, passable: (BlockPos) -> Boolean,
        holds: (BlockPos) -> Boolean, isHazard: (BlockPos) -> Boolean, isWater: (BlockPos) -> Boolean,
        destination: ((BlockPos) -> Boolean)? = null
    ): RetreatPlan? {
        val startInHazard = isHazard(origin) || isHazard(origin.above())

        if (destination != null && startInHazard) return null

        fun nearHazard(cell: BlockPos): Boolean {
            if (isHazard(cell.above(2))) return true
            for (dx in -1..1) for (dz in -1..1) for (dy in -1..1) {
                if (isHazard(cell.offset(dx, dy, dz))) return true
            }
            return false
        }

        fun walkable(cell: BlockPos): Boolean =
            !isHazard(cell) && !isHazard(cell.above()) && !isHazard(cell.below()) &&
                passable(cell) && passable(cell.above()) &&
                (holds(cell.below()) || isWater(cell))

        val hazards = buildList {
            for (dx in -4..4) for (dz in -4..4) for (dy in -2..2) {
                val p = origin.offset(dx, dy, dz)
                if (isHazard(p)) add(p)
            }
        }

        data class Node(val pos: BlockPos, val dist: Int, val firstDryStep: BlockPos?, val inHazard: Boolean)
        val queue = ArrayDeque<Node>()
        val visited = HashSet<BlockPos>()
        queue.add(Node(origin, 0, null, startInHazard))
        visited.add(origin)

        val clearCandidates = ArrayList<Node>()
        val emergencyRim = ArrayList<Node>()

        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur.pos != origin && !cur.inHazard) {
                if (destination != null) {
                    if (nearHazard(cur.pos)) continue
                    if (destination(cur.pos)) return RetreatPlan(cur.pos)
                } else if (!nearHazard(cur.pos)) clearCandidates.add(cur)
                else if (startInHazard && holds(cur.pos.below())) emergencyRim.add(cur)
            }
            if (cur.dist >= maxRadius) continue

            for (dir in Direction.Plane.HORIZONTAL) {
                for (dy in intArrayOf(0, 1, -1)) {
                    val next = cur.pos.relative(dir).above(dy)
                    if (next in visited) continue
                    if (abs(next.x - origin.x) > maxRadius ||
                        abs(next.z - origin.z) > maxRadius ||
                        abs(next.y - origin.y) > 4
                    ) continue

                    if (dy == 1 && !passable(cur.pos.above(2)) && !cur.inHazard) continue
                    if (dy == -1 && !passable(next.above(2))) continue

                    if (walkable(next)) {
                        visited.add(next)
                        val firstDry = cur.firstDryStep ?: if (startInHazard && cur.dist <= 2) next else null
                        queue.add(Node(next, cur.dist + 1, firstDry, inHazard = false))
                    } else if (cur.inHazard && cur.dist < 3 && dy <= 0 &&
                        (isHazard(next) || passable(next)) && (isHazard(next.above()) || passable(next.above()))
                    ) {
                        // can wade 1-2 cells out of the lava pool to reach a dry rim
                        visited.add(next)
                        queue.add(Node(next, cur.dist + 1, null, inHazard = true))
                    }
                }
            }
        }

        if (destination != null) return null
        if (preferWater) {
            val water = clearCandidates.filter { isWater(it.pos) || isWater(it.pos.below()) }
                .minByOrNull { it.dist }
            if (water != null) return RetreatPlan(water.pos, extinguishInWater = true, immediateStep = water.firstDryStep)
        }

        if (clearCandidates.isNotEmpty()) {
            if (hazards.isEmpty() && !startInHazard) return null
            val best = clearCandidates.maxWithOrNull(
                compareBy<Node> { node ->
                    val minHaz = hazards.minOfOrNull { it.distSqr(node.pos) } ?: 36.0
                    minOf(minHaz, 36.0)
                }.thenBy { if (it.dist in 2..6) 1 else 0 }
                    .thenBy { -it.dist }
            )
            if (best != null) return RetreatPlan(best.pos, extinguishInWater = false, immediateStep = best.firstDryStep)
        }

        if (startInHazard && emergencyRim.isNotEmpty()) {
            val rim = emergencyRim.minByOrNull { it.dist }!!
            return RetreatPlan(rim.pos, extinguishInWater = false, immediateStep = rim.firstDryStep ?: rim.pos)
        }

        return null
    }
}
