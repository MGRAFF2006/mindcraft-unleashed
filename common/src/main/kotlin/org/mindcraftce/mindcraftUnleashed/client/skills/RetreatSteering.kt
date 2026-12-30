package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

internal object RetreatSteering {
    enum class Cell(val height: Double = 0.0) {
        OPEN, SUPPORT(1.0), PATH(15.0 / 16), BOTTOM_SLAB(0.5), HAZARDOUS_SUPPORT(1.0), BLOCKED
    }

    data class Threat(val dx: Double, val dz: Double, val fusing: Boolean = false)
    data class Course(val direction: Pair<Double, Double>, val jump: Boolean)

    fun threat(dx: Double, dz: Double, seen: Threats.Seen, tinySlime: Boolean = false): Threat? {
        if (!Threats.threatens(seen) || (seen.type == "spider" && !seen.aggressive)) return null
        if (seen.type == "slime" && tinySlime) return null
        return Threat(dx, dz, seen.fusing)
    }

    private data class Column(val top: Double, val ceiling: Double)
    private enum class Lane(val priority: Int, val jump: Boolean = false) {
        BLOCKED(0), STAIRS(1), JUMP_STAIRS(1, true), SHORT(2), LOWER(3), JUMP(4, true), LEVEL(4)
    }

    private const val REACH = 3.5
    private const val STEP = 0.25
    private const val WALK_UP = 0.6
    private const val PLAYER_HEIGHT = 1.8
    private const val JUMP_HEIGHT = 1.25
    private val angles = listOf(0, 1, -1, 2, -2, 3, -3, 4, -4).map {
        val angle = Math.toRadians(it * 22.5)
        cos(angle) to sin(angle)
    }
    private val axes = listOf(1.0 to 0.0, -1.0 to 0.0, 0.0 to 1.0, 0.0 to -1.0)

    private fun headings(away: Pair<Double, Double>) = sequence {
        val (x, z) = away
        for ((c, s) in angles) yield((x * c - z * s) to (x * s + z * c))
        // An off-centre threat can point every rotated heading into a corridor wall.
        // Include exact grid directions in the same forward half-plane.
        for (axis in axes) if (axis.first * x + axis.second * z >= 0.0) yield(axis)
    }

    fun choose(
        x: Double, y: Double, z: Double, halfWidth: Double,
        active: List<Threat>, nearby: List<Threat> = emptyList(),
        onGround: Boolean = true,
        cell: (BlockPos) -> Cell,
    ): Course? {
        val threats = active + nearby
        val fuse = threats.filter { it.fusing }.minByOrNull { hypot(it.dx, it.dz) }
        val primary = if (fuse == null) active else listOf(fuse)
        if (primary.isEmpty()) return null
        val away = Threats.fleeVector(primary.map { it.dx to it.dz }) ?: (1.0 to 0.0)

        // Keep steering through a jump. Measuring drops from the airborne feet
        // would turn the takeoff block into a trench halfway through the arc.
        val feetY = if (onGround) y else {
            val feet = BlockPos.containing(x, y, z)
            (0..2).firstNotNullOfOrNull { depth ->
                val pos = feet.below(depth)
                val height = cell(pos).height
                (pos.y + height).takeIf { height > 0 && it <= y && y - it <= JUMP_HEIGHT }
            } ?: y
        }

        // A path or slab can share the feet block or form the next step up.
        val baseY = floor(feetY).toInt()
        val jumpHead = feetY + JUMP_HEIGHT + PLAYER_HEIGHT
        val columns = mutableMapOf<BlockPos, Column>()
        val blocked = Column(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY)
        // Include headroom for a second jump from a higher landing.
        fun ceilingAbove(pos: BlockPos): Double {
            for (above in 1..(floor(jumpHead + 1.0).toInt() - pos.y)) {
                if (cell(pos.above(above)) != Cell.OPEN) return pos.y + above.toDouble()
            }
            return Double.POSITIVE_INFINITY
        }

        fun column(feet: BlockPos): Column = columns.getOrPut(feet) {
            for (offset in 1 downTo -3) {
                val pos = feet.above(offset)
                val surface = cell(pos)
                if (surface == Cell.OPEN) continue
                if (surface == Cell.BLOCKED || surface == Cell.HAZARDOUS_SUPPORT) return@getOrPut blocked
                val top = pos.y + surface.height
                if (abs(top - feetY) > 2.0) return@getOrPut blocked
                return@getOrPut Column(top, ceilingAbove(pos))
            }
            blocked
        }

        fun overlaps(bx: Int, bz: Int, px: Double, pz: Double) =
            bx < px + halfWidth && bx + 1 > px - halfWidth &&
                bz < pz + halfWidth && bz + 1 > pz - halfWidth

        // A fire can obscure a solid floor. Magma itself supports the player.
        // Neither a liquid nor missing terrain counts as footing.
        fun supportsStart(feet: BlockPos): Boolean {
            val floor = if (feetY == baseY.toDouble()) feet.below() else feet
            val height = cell(floor).height
            return height > 0.0 && floor.y + height == feetY
        }

        // At a cliff the centre can already be over air. Never increase the
        // unsupported part of the footprint, even before the last toe slips off.
        fun leaving(bx: Int, bz: Int, dx: Double, dz: Double, supported: Boolean): Boolean {
            val margin = if (supported) 0.0 else halfWidth
            if ((x - margin < bx && dx > 0) || (x + margin >= bx + 1 && dx < 0)) return false
            if ((z - margin < bz && dz > 0) || (z + margin >= bz + 1 && dz < 0)) return false
            return true
        }

        // Sweep the whole player box between samples, including diagonal corners.
        // Require a long dry landing for a jump or descent, even when boxed in.
        fun lane(dx: Double, dz: Double): Lane {
            var lower = false
            var descended = false
            var landing = feetY
            var stairs = false
            var highest = feetY
            var ceiling = Double.POSITIVE_INFINITY
            var jump = false
            var clear = 0.0
            while (clear < REACH) {
                val next = clear + STEP
                val nx = x + dx * next
                val nz = z + dz * next
                // Touching a wall is not an overlap. The upper faces are exclusive.
                val x0 = floor(minOf(x + dx * clear, nx) - halfWidth).toInt()
                val x1 = ceil(maxOf(x + dx * clear, nx) + halfWidth).toInt() - 1
                val z0 = floor(minOf(z + dz * clear, nz) - halfWidth).toInt()
                val z1 = ceil(maxOf(z + dz * clear, nz) + halfWidth).toInt() - 1
                var support = Double.NEGATIVE_INFINITY
                var lowest = Double.POSITIVE_INFINITY
                var partial = false
                for (bx in x0..x1) for (bz in z0..z1) {
                    val feet = BlockPos(bx, baseY, bz)
                    val ground = column(feet)
                    if (ground === blocked || abs(ground.top - landing) > 1.0) {
                        // Allow the whole footprint to clear its starting hazard, including diagonally.
                        val occupied = overlaps(bx, bz, x, z)
                        val supported = occupied && supportsStart(feet)
                        if (occupied && leaving(bx, bz, dx, dz, supported)) {
                            // Blocked columns have no cached ceiling. Keep the takeoff headroom check.
                            if (clear == 0.0) ceiling = minOf(ceiling, ceilingAbove(feet.above()))
                            if (overlaps(bx, bz, nx, nz)) {
                                partial = true
                                if (supported) support = maxOf(support, feetY)
                            }
                            continue
                        }
                        return if (clear >= 1.5 && !lower && highest <= feetY + WALK_UP) Lane.SHORT else Lane.BLOCKED
                    }
                    if (abs(ground.top - feetY) > 1.0) stairs = true
                    ceiling = minOf(ceiling, ground.ceiling)
                    highest = maxOf(highest, ground.top)
                    if (ground.top < feetY - 0.5) lower = true
                    // Only support under the new footprint keeps us out of a trench.
                    if (overlaps(bx, bz, nx, nz)) {
                        support = maxOf(support, ground.top)
                        lowest = minOf(lowest, ground.top)
                    }
                }
                if (!support.isFinite() || highest + PLAYER_HEIGHT > ceiling) return Lane.BLOCKED
                // Only a dry landing under the entire footprint can authorize another step.
                // Keep rejecting a dip that immediately climbs back out on the far side.
                if (descended && (support >= feetY - 0.5 || support > landing + 0.5)) return Lane.BLOCKED
                if (!partial && lowest == support) landing = support
                if (lower && support < feetY - 0.5) descended = true
                if (highest > feetY + WALK_UP) {
                    val requiredHeadroom = if (stairs) jumpHead + 1.0 else jumpHead
                    if (requiredHeadroom > ceiling || lower || support < highest - 0.5) return Lane.BLOCKED
                    // Re-evaluate each tick. Don't launch at a distant ledge.
                    if (onGround && next <= 1.0) jump = true
                }
                clear = next
            }
            return when {
                stairs -> if (jump) Lane.JUMP_STAIRS else Lane.STAIRS
                lower -> Lane.LOWER
                jump -> Lane.JUMP
                else -> Lane.LEVEL
            }
        }

        var best: Course? = null
        var bestLane = Lane.BLOCKED
        var bestClearance = -1.0
        heading@ for ((dx, dz) in headings(away)) {
            // Maximize the closest pass if every course enters melee range.
            // Even then, never close on a live fuse.
            var clearance = 3.0
            for ((mx, mz, fusing) in threats) {
                val along = (mx * dx + mz * dz).coerceAtMost(REACH)
                if (along <= 1e-4) continue
                if (fusing) continue@heading
                clearance = minOf(clearance, hypot(mx - along * dx, mz - along * dz))
            }
            if (clearance < bestClearance) continue
            val quality = lane(dx, dz)
            if (quality == Lane.BLOCKED) continue
            if (clearance > bestClearance || quality.priority > bestLane.priority) {
                best = Course(dx to dz, quality.jump)
                bestLane = quality
                bestClearance = clearance
                if (quality.priority == Lane.LEVEL.priority && clearance == 3.0) break
            }
        }
        return best
    }
}
