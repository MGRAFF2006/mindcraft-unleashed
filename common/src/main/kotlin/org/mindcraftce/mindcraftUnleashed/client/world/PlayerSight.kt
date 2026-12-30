package org.mindcraftce.mindcraftUnleashed.client.world

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** A look around from the player's eyes. Only a ray's first hit is a discovery. */
internal object PlayerSight {
    const val RANGE = 32
    private const val GRID = 6

    // A fixed number of rays even when a tool requests a 128-block search.
    // Nearby faces get dense coverage. At a distance a small target can be missed.
    private val offsets = buildList {
        for (x in -GRID..GRID) for (y in -GRID..GRID) for (z in -GRID..GRID) {
            if (maxOf(abs(x), abs(y), abs(z)) == GRID)
                add(Vec3(x.toDouble(), y.toDouble(), z.toDouble()).normalize().scale(RANGE.toDouble()))
        }
    }

    fun inRange(eye: Vec3, pos: BlockPos): Boolean =
        eye.distanceToSqr(Vec3.atCenterOf(pos)) <= RANGE * RANGE

    fun canSee(eye: Vec3, pos: BlockPos, firstHit: (Vec3) -> BlockPos?): Boolean {
        if (!inRange(eye, pos)) return false
        // A miss is a clear line to the cell, including air at a proposed placement.
        val hit = firstHit(Vec3.atCenterOf(pos))
        return hit == null || hit == pos
    }

    fun survey(eye: Vec3, firstHit: (Vec3) -> BlockPos?): Set<BlockPos> = buildSet {
        for (offset in offsets) {
            val hit = firstHit(eye.add(offset)) ?: continue
            if (inRange(eye, hit)) add(hit.immutable())
        }
    }
}
