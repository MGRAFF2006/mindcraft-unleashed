package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction

internal object ShelterPlanner {
    enum class Cell {
        AIR,
        SOLID,
        HARD,
        FALLING,
        FLUID,
        OTHER,
    }

    sealed interface Plan {
        data object Enclosed : Plan
        data class Pocket(val kind: String, val dig: List<BlockPos>, val stand: BlockPos, val seal: List<BlockPos>) : Plan
        data class Walls(val place: List<BlockPos>) : Plan
    }

    private val SIDES = Direction.Plane.HORIZONTAL.toList()

    private fun wall(c: Cell) = c == Cell.SOLID || c == Cell.HARD || c == Cell.FALLING
    private fun roof(c: Cell) = c == Cell.SOLID || c == Cell.HARD

    fun enclosed(feet: BlockPos, cell: (BlockPos) -> Cell): Boolean {
        val head = feet.above()
        return cell(feet) == Cell.AIR && cell(head) == Cell.AIR && wall(cell(feet.below())) && roof(cell(head.above())) &&
            SIDES.all { wall(cell(feet.relative(it))) && wall(cell(head.relative(it))) }
    }

    // in order: already closed in -> hillside pocket -> 3 deep pit -> surface walls
    fun plan(
        feet: BlockPos,
        cell: (BlockPos) -> Cell,
        blocks: Int,
        drops: (BlockPos) -> Boolean = { false },
        minY: Int = Int.MIN_VALUE,
        allowDig: Boolean = true,
    ): Plan? {
        if (enclosed(feet, cell)) return Plan.Enclosed
        if (!allowDig) return wallCells(feet, cell)?.takeIf { it.size <= blocks }?.let { Plan.Walls(it) }
        fun dry(p: BlockPos) = Direction.entries.none { cell(p.relative(it)) == Cell.FLUID }
        fun affordable(dig: List<BlockPos>, seal: List<BlockPos>) = blocks + dig.count(drops) >= seal.size

        for (dir in SIDES) {
            val p = feet.relative(dir)
            val q = p.above()
            if (cell(p) != Cell.SOLID || cell(q) != Cell.SOLID || !dry(p) || !dry(q)) continue
            if (!wall(cell(p.below())) || !roof(cell(q.above()))) continue
            if (SIDES.filter { it != dir.opposite }.any { !wall(cell(p.relative(it))) || !wall(cell(q.relative(it))) }) continue
            if (!wall(cell(feet.below()))) continue
            val seal = listOf(feet, feet.above())
            if (affordable(listOf(q, p), seal)) return Plan.Pocket("hillside", listOf(q, p), p, seal)
        }

        val dig = listOf(feet.below(), feet.below(2), feet.below(3))
        val stand = feet.below(3)
        val roofCell = feet.below()
        val canDigDown = dig.all { it.y > minY && cell(it) == Cell.SOLID && dry(it) } &&
            stand.below().y >= minY && wall(cell(stand.below())) &&
            listOf(stand, stand.above()).all { level -> SIDES.all { wall(cell(level.relative(it))) } } &&
            SIDES.any { wall(cell(roofCell.relative(it))) }
        if (canDigDown && affordable(dig, listOf(roofCell))) return Plan.Pocket("dug-down", dig, stand, listOf(roofCell))

        return wallCells(feet, cell)?.takeIf { it.size <= blocks }?.let { Plan.Walls(it) }
    }

    fun wallsNeeded(feet: BlockPos, cell: (BlockPos) -> Cell): Int? = wallCells(feet, cell)?.size

    private fun wallCells(feet: BlockPos, cell: (BlockPos) -> Cell): List<BlockPos>? {
        if (cell(feet) != Cell.AIR || !wall(cell(feet.below())) || cell(feet.above()) != Cell.AIR) return null
        val head = feet.above()
        val place = mutableListOf<BlockPos>()
        for (dir in SIDES) {
            val side = feet.relative(dir)
            when (cell(side)) {
                Cell.SOLID, Cell.HARD, Cell.FALLING -> {}
                Cell.AIR -> if (wall(cell(side.below()))) place += side else return null
                else -> return null
            }
        }
        for (dir in SIDES) {
            val side = head.relative(dir)
            when (cell(side)) {
                Cell.SOLID, Cell.HARD, Cell.FALLING -> {}
                Cell.AIR -> place += side
                else -> return null
            }
        }
        when (cell(head.above())) {
            Cell.SOLID, Cell.HARD -> {}
            Cell.AIR -> place += head.above()
            else -> return null
        }
        return place
    }
}
