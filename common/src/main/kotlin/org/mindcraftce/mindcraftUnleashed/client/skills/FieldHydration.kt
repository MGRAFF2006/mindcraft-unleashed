package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos

// vanilla farmland looks for water within +-RANGE in x/z at y or y+1
internal object FieldHydration {
    const val RANGE = 4

    fun reaches(water: BlockPos, cell: BlockPos): Boolean =
        Math.abs(water.x - cell.x) <= RANGE && Math.abs(water.z - cell.z) <= RANGE && water.y - cell.y in 0..1

    fun dryCells(field: Collection<BlockPos>, isWater: (BlockPos) -> Boolean): List<BlockPos> = field.filter { cell ->
        var wet = false
        loop@ for (dy in 0..1) {
            for (dx in -RANGE..RANGE) {
                for (dz in -RANGE..RANGE) {
                    if (isWater(cell.offset(dx, dy, dz))) {
                        wet = true
                        break@loop
                    }
                }
            }
        }
        !wet
    }

    // field cell that waters the most dry cells, ties go to the center
    fun waterCell(field: Collection<BlockPos>, dry: Collection<BlockPos>): BlockPos? {
        if (field.isEmpty() || dry.isEmpty()) return null
        val cx = field.sumOf { it.x }.toDouble() / field.size
        val cz = field.sumOf { it.z }.toDouble() / field.size
        val best = field.maxWithOrNull(compareBy<BlockPos> { w -> dry.count { it != w && reaches(w, it) } }
            .thenByDescending { (it.x - cx) * (it.x - cx) + (it.z - cz) * (it.z - cz) }) ?: return null
        return best.takeIf { w -> dry.any { it != w && reaches(w, it) } }
    }
}
