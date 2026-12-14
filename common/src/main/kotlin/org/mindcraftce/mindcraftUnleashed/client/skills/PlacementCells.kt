package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

internal object PlacementCells {
    const val REACH = 4.5
    const val RADIUS = 3
    const val MAX_MANHATTAN = 5

    fun overlapsAny(cell: BlockPos, bodies: List<AABB>): Boolean {
        val box = AABB(cell)
        return bodies.any { it.intersects(box) }
    }

    fun candidates(
        feet: BlockPos,
        eye: Vec3,
        bodies: List<AABB>,
        replaceable: (BlockPos) -> Boolean,
        sturdyFloor: (BlockPos) -> Boolean,
        floorVisible: (BlockPos) -> Boolean = { true },
        radius: Int = RADIUS,
        reach: Double = REACH,
    ): List<BlockPos> {
        val out = mutableListOf<BlockPos>()
        for (dx in -radius..radius) {
            for (dy in -1..1) {
                for (dz in -radius..radius) {
                    val cell = feet.offset(dx, dy, dz)
                    if (feet.distManhattan(cell) > MAX_MANHATTAN) continue
                    if (eye.distanceToSqr(Vec3.atCenterOf(cell)) > reach * reach) continue
                    if (overlapsAny(cell, bodies)) continue
                    if (!replaceable(cell) || !sturdyFloor(cell.below()) || !floorVisible(cell)) continue
                    out.add(cell)
                }
            }
        }
        return out.sortedWith(compareBy({ it.distSqr(feet) }, { levelRank(it.y - feet.y) }))
    }

    private fun levelRank(dy: Int) = when (dy) {
        0 -> 0
        1 -> 1
        else -> 2
    }
}
