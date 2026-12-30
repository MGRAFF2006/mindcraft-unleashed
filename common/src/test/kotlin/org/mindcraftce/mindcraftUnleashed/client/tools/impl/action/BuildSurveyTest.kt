package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class BuildSurveyTest {
    private val corner = BlockPos(-8, 63, 17)
    private val oak = Identifier.parse("oak_planks")
    private val chest = Identifier.parse("chest")
    private val air = Identifier.parse("air")
    private val floor = listOf(corner, corner.east(), corner.south(), corner.east().south())

    @Test
    fun partiallyBuiltFloorUsesOnlyTheRemainingInventoryAndVerifiesAgainAfterPlacement() {
        val placed = mutableSetOf(corner, corner.south())
        fun survey(have: Int) = BuildSurvey(floor, oak, have, { if (it in placed) oak else air }, { false })
        val short = survey(1)
        assertFalse(short.ready)
        assertTrue("count=2" in short.report("floor", corner))
        val before = survey(2)
        assertTrue(before.ready)
        assertEquals(setOf(corner.east(), corner.east().south()), before.missing)

        placed += corner.east()
        val partial = survey(1)
        assertEquals(ToolStatus.BLOCKED, ToolResult.fromText(partial.report("floor", corner)).status)
        assertTrue(partial.ready)
        placed += corner.east().south()
        val done = survey(0)
        assertFalse(done.ready)
        assertEquals(ToolStatus.OK, ToolResult.fromText(done.report("floor", corner)).status)
    }

    @Test
    fun shellWorksAroundExistingBlocksAndChestAccessWithoutClaimingCompletion() {
        val cells = listOf(corner, corner.above(), corner.above(2), corner.east(), corner.east().above())
        val world = mapOf(corner to chest, corner.east() to oak, corner.east().above() to Identifier.parse("stone"))
        fun survey() = BuildSurvey(cells, oak, 1, { world[it] ?: air }, { world[it.below()] == chest })
        val plan = survey()
        assertTrue(plan.ready)
        assertEquals(setOf(corner.above(2)), plan.missing)
        assertEquals(setOf(corner, corner.above(), corner.east().above()), plan.conflicts.keys)
        assertEquals(ToolStatus.BLOCKED, ToolResult.fromText(plan.report("shell", corner)).status)
    }

    @Test
    fun aBuildCannotBeUsedToProbeAnUnseenCell() {
        val hidden = corner.east()
        val plan = BuildSurvey(floor, oak, 4,
            blockAt = { if (it == hidden) error("queried hidden cell") else air },
            blocksAccess = { false },
            visible = { it != hidden })
        assertFalse(plan.ready)
        assertTrue("out of sight" in plan.report("floor", corner))
        assertTrue(hidden !in plan.missing && hidden !in plan.conflicts)
    }

    @Test
    fun unloadedCellsMustNeverCountAsAir() {
        val plan = BuildSurvey(floor, oak, 4, { if (it == corner) null else air }, { false })
        assertFalse(plan.ready)
        assertTrue("load (-8,63,17)" in plan.report("floor", corner))
    }

    @Test
    fun repeatedPlacementSucceedsWithoutClearingAndStorageAlwaysStays() {
        val repeated = requireNotNull(PlaceBlockTool.existingPlacement(corner, oak, oak, false, true, false))
        assertEquals(ToolStatus.OK, repeated.status)
        assertTrue("build" in repeated.text)
        assertFalse(requireNotNull(PlaceBlockTool.existingPlacement(corner, oak, chest, true, true, true)).succeeded)
        val stone = Identifier.parse("stone")
        assertFalse(requireNotNull(PlaceBlockTool.existingPlacement(corner, oak, stone, false, true, false)).succeeded)
        assertNull(PlaceBlockTool.existingPlacement(corner, oak, stone, false, true, true))
    }
}
