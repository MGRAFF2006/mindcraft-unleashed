package org.mindcraftce.mindcraftUnleashed.client.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.MiningOutcome
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class ToolResultTest {
    @Test
    fun textAdapterKeepsOldContracts() {
        assertEquals(ToolResult(ToolStatus.OK, "Crafted 4 stick"), ToolResult.fromText("Crafted 4 stick"))
        assertEquals(ToolResult(ToolStatus.FAILED, "Error executing 'x': boom", ToolCodes.ERROR), ToolResult.fromText("Error executing 'x': boom"))
        val blocked = ToolResult.fromText("Build stalled.\n  Blocker: out of planks")
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals("out of planks", blocked.blocker)
        assertEquals("Build stalled.\n  Blocker: out of planks", blocked.text)
        assertFalse(blocked.succeeded)
    }

    @Test
    fun pathOutcomesMapToStatuses() {
        assertEquals(ToolStatus.OK, ToolResult.ofPath(PathResult.SUCCESS, "a").status)
        assertEquals(ToolStatus.CANCELLED, ToolResult.ofPath(PathResult.CANCELLED, "a").status)
        assertEquals(ToolCodes.TIMEOUT, ToolResult.ofPath(PathResult.TIMEOUT, "a").code)
        assertEquals(ToolCodes.TOO_FAR, ToolResult.ofPath(PathResult.TOO_FAR, "a").code)
        assertEquals(ToolCodes.NO_BARITONE, ToolResult.ofPath(PathResult.NO_BARITONE, "a").code)
        assertEquals(ToolCodes.UNREACHABLE, ToolResult.ofPath(PathResult.FAILED, "a").code)
        assertEquals(ToolCodes.NOT_FOUND, ToolResult.ofPath(PathResult.FAILED, "a", ToolCodes.NOT_FOUND).code)
    }

    @Test
    fun hazardIsARouteBlockerButStopsAndReplacementRemainCancellations() {
        val cause = StopCause(StopKind.HAZARD, "No new ground. Try a nearby foothold.")
        val blocked = ToolResult.ofPath(PathResult.CANCELLED, "Route blocked", cause = cause)
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals(cause.detail, blocked.blocker)
        for (kind in listOf(StopKind.STOPPED, StopKind.DISCONNECT, StopKind.REPLACED)) {
            val result = ToolResult.ofPath(PathResult.CANCELLED, "Interrupted", cause = StopCause(kind, "stop"))
            assertEquals(ToolStatus.CANCELLED, result.status)
        }
    }

    @Test
    fun mapTextKeepsOutcome() {
        val r = ToolResult.partial("Mining timed out", ToolCodes.TIMEOUT).mapText { "note\n$it" }
        assertEquals(ToolResult(ToolStatus.PARTIAL, "note\nMining timed out", ToolCodes.TIMEOUT), r)
        assertTrue(r.succeeded)
        assertEquals("note", r.firstLine())
    }

    private fun mined(result: PathResult, got: Int, known: Boolean = true, gains: String = "3 cobblestone") =
        MiningOutcome.describe("stone", result, got, known, gains) { ToolResult.failed("No reachable stone nearby", ToolCodes.NOT_FOUND) }

    @Test
    fun stalledMineReportsWhatWasActuallyCollectedAndKeepsTheRecoveryHint() {
        val hint = "No new ground. Try a nearby foothold."
        fun stalled(got: Int, gains: String) = MiningOutcome.describe(
            "mangrove_log", PathResult.CANCELLED, got, knowsDrops = true, gains = gains, hazard = hint
        ) { error("unexpected generic failure") }

        val blocked = stalled(0, "2 dirt")
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals(hint, blocked.blocker)
        assertTrue(blocked.text.contains("2 dirt"))
        val partial = stalled(1, "1 mangrove_log")
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertTrue(partial.text.contains("1 mangrove_log"))
        assertTrue(partial.text.contains(hint))
    }

    @Test
    fun pickupStopsOverrideFailedMiningRoutesAndRetainVerifiedGains() {
        val hazard = ToolResult.blocked("Stopped", "lava", ToolCodes.BLOCKED)
        val stop = MiningOutcome.pickupStop("stone", 0, "nothing", hazard)!!
        assertEquals(ToolStatus.BLOCKED, stop.status)
        assertEquals("lava", stop.blocker)
        assertEquals(ToolStatus.PARTIAL, MiningOutcome.pickupStop("stone", 1, "1 cobblestone", hazard)!!.status)
        val cancelled = ToolResult.cancelled("manual")
        assertEquals(ToolStatus.CANCELLED, MiningOutcome.pickupStop("stone", 1, "1 cobblestone", cancelled)!!.status)
        assertEquals(ToolStatus.PARTIAL, mined(PathResult.FAILED, got = 3).status)
    }

    @Test
    fun miningOutcomesAreTyped() {
        assertEquals(ToolResult.ok("Mined from stone: 3 cobblestone"), mined(PathResult.SUCCESS, got = 3))
        assertEquals(ToolCodes.NO_TARGET_DROPS, mined(PathResult.SUCCESS, got = 0).code)
        assertEquals(ToolStatus.OK, mined(PathResult.SUCCESS, got = 0, known = false).status)
        assertEquals(ToolCodes.NOT_FOUND, mined(PathResult.SUCCESS, got = 0, gains = "nothing").code)
        assertEquals(ToolResult.partial("Mining timed out (3 cobblestone so far)", ToolCodes.TIMEOUT), mined(PathResult.TIMEOUT, got = 3))
        assertEquals(ToolStatus.CANCELLED, mined(PathResult.CANCELLED, got = 1).status)
        val leash = mined(PathResult.TOO_FAR, got = 2)
        assertEquals(ToolStatus.PARTIAL, leash.status)
        assertEquals("Mined 3 cobblestone, then no reachable stone nearby", leash.text)
        assertEquals(ToolCodes.NO_BARITONE, mined(PathResult.NO_BARITONE, got = 0).code)
        val hazardCancel = MiningOutcome.describe("diamond_ore", PathResult.CANCELLED, got = 0, knowsDrops = true,
            gains = "nothing", hazard = "hazard: lava near (1, 2, 3)") { ToolResult.failed("err", ToolCodes.NOT_FOUND) }
        assertEquals(ToolStatus.BLOCKED, hazardCancel.status)
        assertTrue(hazardCancel.text.contains("hazard: lava"), hazardCancel.text)
        assertTrue(MiningOutcome.zeroTargetMessage("obsidian", "3 deepslate", false).contains("obtain(item=\"obsidian\""))
    }
}
