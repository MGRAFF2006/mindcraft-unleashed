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

    /** A quick shelter needs a real face to place its roof against. Limit the
     * emergency dig to two soft blocks, leaving only one step before it can be sealed. */
    fun quick(
        feet: BlockPos, cell: (BlockPos) -> Cell, stock: Int, freeSlots: Int, minY: Int, dig: Boolean,
    ): Plan? {
        fun cap(at: BlockPos, available: Int, placed: List<BlockPos> = emptyList()): List<BlockPos>? {
            if (cell(at) != Cell.AIR || available < 1) return null
            val sides = SIDES.map { at.relative(it) }
            if (sides.any { wall(cell(it)) } || roof(cell(at.above()))) return listOf(at)
            if (available < 2) return null
            val support = sides.firstOrNull { cell(it) == Cell.AIR && (it.below() in placed || wall(cell(it.below()))) } ?: return null
            return listOf(support, at)
        }
        // Each soil drop might be a different item. Reserve one free slot per needed drop.
        val budget = stock + freeSlots.coerceIn(0, 2)
        val plan = plan(feet, cell, if (dig) budget else stock, minY = minY, allowDig = dig)
        if (plan == Plan.Enclosed) return null
        if (plan is Plan.Pocket && plan.kind == "hillside" &&
            cell(feet) == Cell.AIR && cell(feet.above()) == Cell.AIR) return plan
        val stand = feet.below(2)
        val soil = listOf(feet.below(), stand)
        if (dig && stand.y > minY && wall(cell(stand.below())) &&
            soil.all { pos -> cell(pos) == Cell.SOLID && SIDES.all { wall(cell(pos.relative(it))) } }) {
            val seal = cap(feet, budget)
            if (seal != null) return Plan.Pocket("shallow", soil, stand, seal)
        }
        val walls = wallCells(feet, cell) ?: return null
        if (walls.isEmpty()) return null
        val top = feet.above(2)
        if (top !in walls) return walls.takeIf { it.size <= stock }?.let { Plan.Walls(it) }
        val sides = walls - top
        val cap = cap(top, stock - sides.size, sides) ?: return null
        return Plan.Walls(sides + cap)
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
