package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

internal object RetreatSteering {
    enum class Cell { OPEN, SUPPORT, BLOCKED }

    private enum class Lane { BLOCKED, SHORT, LOWER, LEVEL }

    private const val REACH = 3.5
    private const val STEP = 0.25
    private val angles = listOf(0, 1, -1, 2, -2, 3, -3, 4, -4).map {
        val angle = Math.toRadians(it * 22.5)
        cos(angle) to sin(angle)
    }

    // Offsets point toward mobs. The desired heading points away from the fuse or group.
    fun choose(
        x: Double, feetY: Int, z: Double, halfWidth: Double,
        away: Pair<Double, Double>, offsets: List<Pair<Double, Double>>,
        cell: (BlockPos) -> Cell,
    ): Pair<Double, Double>? {
        val length = hypot(away.first, away.second)
        if (length < 1e-4) return null
        val columns = mutableMapOf<BlockPos, Int>()
        fun drop(feet: BlockPos): Int = columns.getOrPut(feet) {
            if (cell(feet) != Cell.OPEN || cell(feet.above()) != Cell.OPEN) return@getOrPut -1
            when (cell(feet.below())) {
                Cell.SUPPORT -> 0
                Cell.OPEN -> if (cell(feet.below(2)) == Cell.SUPPORT) 1 else -1
                Cell.BLOCKED -> -1
            }
        }

        fun overlaps(bx: Int, bz: Int, px: Double, pz: Double) =
            bx < px + halfWidth && bx + 1 > px - halfWidth &&
                bz < pz + halfWidth && bz + 1 > pz - halfWidth

        // Sweep the whole player box between samples, including diagonal corners.
        // A short, flat run can get around a bend. Only descend onto a long dry landing.
        fun lane(dx: Double, dz: Double): Lane {
            var lower = false
            var descended = false
            var clear = 0.0
            while (clear < REACH) {
                val next = clear + STEP
                val nx = x + dx * next
                val nz = z + dz * next
                val x0 = floor(minOf(x + dx * clear, nx) - halfWidth).toInt()
                val x1 = floor(maxOf(x + dx * clear, nx) + halfWidth).toInt()
                val z0 = floor(minOf(z + dz * clear, nz) - halfWidth).toInt()
                val z1 = floor(maxOf(z + dz * clear, nz) + halfWidth).toInt()
                var level = false
                for (bx in x0..x1) for (bz in z0..z1) {
                    when (drop(BlockPos(bx, feetY, bz))) {
                        // Only support under the new footprint can keep us out of a trench.
                        0 -> if (overlaps(bx, bz, nx, nz)) level = true
                        1 -> lower = true
                        else -> {
                            // Permit stepping away from an edge already under one shoulder.
                            if (next <= 0.75 && overlaps(bx, bz, x, z)) continue
                            return if (clear >= 1.5 && !lower) Lane.SHORT else Lane.BLOCKED
                        }
                    }
                }
                if (descended && level) return Lane.BLOCKED
                if (lower && !level) descended = true
                clear = next
            }
            return if (lower) Lane.LOWER else Lane.LEVEL
        }

        var best: Pair<Double, Double>? = null
        var bestLane = Lane.BLOCKED
        for ((c, s) in angles) {
            val dx = (away.first * c - away.second * s) / length
            val dz = (away.first * s + away.second * c) / length
            // Check the closest point along the run, not just its end. Never cut
            // inside melee range or close on a mob already within it.
            val safe = offsets.none { (mx, mz) ->
                val along = (mx * dx + mz * dz).coerceIn(0.0, REACH)
                along > 1e-4 && hypot(mx - along * dx, mz - along * dz) < 3.0
            }
            if (!safe) continue
            val quality = lane(dx, dz)
            // Angles are ordered by progress away from the primary danger.
            if (quality == Lane.LEVEL) return dx to dz
            if (quality > bestLane) {
                best = dx to dz
                bestLane = quality
            }
        }
        return best
    }
}
