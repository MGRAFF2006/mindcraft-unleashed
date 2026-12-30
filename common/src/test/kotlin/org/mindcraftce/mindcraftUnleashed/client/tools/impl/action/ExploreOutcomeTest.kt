package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class ExploreOutcomeTest {
    private fun outcome(result: PathResult, end: Pair<Int, Int>) =
        ExploreTool.outcome("north", "oak_log", result, 0 to -51, end, 0 to -251, 3, 256, "(${end.first}, -60, ${end.second})")

    @Test
    fun airOverheadCannotCountAsAPassageOrAdvanceTheGoal() {
        for (name in listOf("air", "minecraft:air", "cave_air", "minecraft:void_air")) {
            val result = requireNotNull(ExploreTool.airSearch(name, -18))
            assertEquals(ToolStatus.BLOCKED, result.status)
            assertEquals(ToolCodes.NO_PROGRESS, result.code)
            assertTrue("goToYLevel(y=-10)" in result.text)
        }
        assertTrue("without findBlock" in requireNotNull(ExploreTool.airSearch("air", 70)).text)
        assertNull(ExploreTool.airSearch("mymod:air", -18))
        assertNull(ExploreTool.airSearch("minecraft:diamond_ore", -18))
    }

    @Test
    fun livestockListsDoNotStartHorizontalSearchesDeepBelowGround() {
        val names = mapOf("findEntity" to "cow,pig, sheep,minecraft:chicken").listArg("findEntity")!!
        val stop = requireNotNull(HuntEntityTool.undergroundStop(names, -27, 65, null))
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertTrue("goToYLevel" in stop.text)
        assertTrue("pig" in stop.text && "chicken" in stop.text)
        assertNull(HuntEntityTool.undergroundStop(names, 60, 65, null))
        assertNull(HuntEntityTool.undergroundStop(names + "zombie", -27, 65, null))
        assertNull(HuntEntityTool.undergroundStop(emptyList(), -27, 65, null))
    }

    @Test
    fun aMatchLaterInTheListReportsOnlyTheAnimalSeen() {
        val targets = listOf("cow", "pig", "sheep", "chicken")
        assertNull(ExploreTool.entitySighting(targets) { null })
        assertEquals("sheep at (11, 64, -8)", ExploreTool.entitySighting(targets) {
            if (it == "sheep") BlockPos(11, 64, -8) else null
        })
    }

    @Test
    fun sightingDirtAboveDoesNotImplyTravelAwayFromLava() {
        val start = BlockPos(-128, -5, -193)
        val sighting = ExploreTool.sighting("dirt at (-139, 7, -185)", start, start.above())
        assertTrue("You are at (-128, -4, -193)" in sighting)
        assertTrue("displacement: 0 blocks" in sighting)
        assertTrue("displacement: 13 blocks" in ExploreTool.sighting("cow", start, start.offset(5, 1, 12)))
    }

    @Test
    fun legEndingNearStartIsBlockedRegardless() {
        for (r in listOf(PathResult.SUCCESS, PathResult.FAILED, PathResult.TIMEOUT)) {
            val o = outcome(r, 0 to -54)
            assertEquals(ToolStatus.BLOCKED, o.status, r.name)
            assertEquals(ToolCodes.NO_PROGRESS, o.code)
            assertTrue(o.text.startsWith("Could not explore north: no progress"), o.text)
            assertTrue(o.blocker!!.contains("north"), o.blocker)
        }
    }

    @Test
    fun reportsPartialOnTimeoutAfterTravel() {
        val stalled = outcome(PathResult.TIMEOUT, 3 to -120)
        assertEquals(ToolStatus.PARTIAL, stalled.status)
        assertEquals(ToolCodes.NO_PROGRESS, stalled.code)
        assertTrue(stalled.text.contains("but found no oak_log"), stalled.text)
        assertEquals(ToolStatus.OK, outcome(PathResult.SUCCESS, 0 to -250).status)
        assertEquals(ToolCodes.TOO_FAR, outcome(PathResult.TOO_FAR, 0 to -240).code)
    }
}
