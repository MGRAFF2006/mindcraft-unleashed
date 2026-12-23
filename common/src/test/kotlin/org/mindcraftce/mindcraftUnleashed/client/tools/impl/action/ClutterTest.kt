package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.DiscardedPiles
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class ClutterTest {
    private val rock = "cobbled_deepslate"
    private val full = Bag(0, listOf(
        JunkStack(4, "cobblestone", 64),
        JunkStack(5, rock, 64), JunkStack(6, rock, 64), JunkStack(12, rock, 64),
        JunkStack(13, rock, 56), JunkStack(17, rock, 64),
        JunkStack(18, "diamond", 4), JunkStack(24, "cobblestone", 64)
    ))

    @Test
    fun fullHelperGetsAnAlternativeAfterNamedDropRefusal() = runBlocking {
        val refusal = "Error: dropping named items is disabled. Dropping does not place blocks. Keep the table."
        val original = ToolResult.fromText(refusal)
        val result = DropTool.dropResult(refusal) { true }
        assertFalse(result.succeeded)
        assertEquals(original.code, result.code)
        assertTrue(result.text.contains("dropping named items is disabled"))
        assertTrue(result.text.contains("drop(junk=true)"))
        assertFalse(result.text.contains("Keep the table"))
        assertEquals(original, DropTool.dropResult(refusal) { false })
    }

    @Test
    fun cleanupResultsPassThroughWithoutCheckingTheBagAgain() = runBlocking {
        for (text in listOf("Error: no lasting space verified", "Cleared clutter: granite x5")) {
            assertEquals(ToolResult.fromText(text), DropTool.dropResult(text) { error("unexpected inventory read") })
        }
    }

    @Test
    fun neverTossIntoTheOnlyWayOutEvenIfTheLaneIsLongEnough() {
        val feet = BlockPos(195, -14, -555)
        val tunnel = (1..5).map { feet.east(it) }.toSet()
        val cells = tunnel + (0..4).map { feet.west().north(it) }
        fun choose(supported: Set<BlockPos>) = tossDirection(feet, Direction.WEST,
            { it in cells || it.below() in cells }, supported::contains)
        assertEquals(null, choose(tunnel))
        assertEquals(null, choose(tunnel + feet.west()))
        assertEquals(null, choose(tunnel + feet.west() + feet.west().north()))
        assertEquals(Direction.EAST, choose(cells))
    }

    @Test
    fun preferASidePocketOverTheReturnTunnel() {
        val feet = BlockPos.ZERO
        val tunnel = (-5..5).map { feet.east(it) }.toSet()
        val pocket = (1..3).map { feet.north(it) }.toSet()
        fun choose(cells: Set<BlockPos>) = tossDirection(feet, Direction.EAST,
            { it in cells || it.below() in cells }, cells::contains)
        assertEquals(Direction.WEST, choose(tunnel))
        assertEquals(Direction.NORTH, choose(tunnel + pocket))
        assertEquals(Direction.WEST, choose(tunnel + pocket - feet.north(2)))
    }

    @Test
    fun onlySpendEnoughWholeStacksToReachTheRequestedSpace() {
        val sent = full.plan(3)
        assertEquals(listOf(13, 5, 6), sent.map { it.slot })
        assertEquals(184, sent.sumOf { it.count })
        assertEquals(1, full.copy(free = 2).plan(3).size)
        assertTrue(full.copy(free = 3).plan(3).isEmpty())
        val left = full.stacks - full.plan(18).toSet()
        assertEquals(listOf(rock, "diamond"), left.map { it.id })
        assertEquals(64, left.first().count)
    }

    @Test
    fun neverRoundAnAllowanceUpToTheNextStackOrTouchTools() {
        val bag = Bag(0, listOf(JunkStack(1, rock, 48), JunkStack(2, rock, 48),
            JunkStack(3, "diamond_pickaxe", 1), JunkStack(4, "bread", 12), JunkStack(5, "poppy", 1)))
        assertEquals(listOf(5), bag.plan(3).map { it.slot })
    }

    @Test
    fun suggestCraftingTheLastPlainLogIntoAnExistingStackWhenFull() {
        val log = JunkStack(7, "mangrove_log", 1)
        val planks = JunkStack(26, "mangrove_planks", 7)
        val bag = Bag(0, listOf(log, planks))
        val held = mapOf(log.id to 1, planks.id to 7)
        val hint = requireNotNull(bag.plankHint(held))
        assertTrue("""craft(item="mangrove_planks",count=4)""" in hint)
        assertTrue("last mangrove_log" in hint)
        assertEquals(null, bag.copy(free = 1).plankHint(held))
        assertEquals(null, bag.plankHint(held + (log.id to 2))) // another log, possibly named
        assertEquals(null, bag.plankHint(held + ("stripped_mangrove_wood" to 3)))
        assertEquals(null, Bag(0, listOf(planks)).plankHint(held)) // only a named log
        assertEquals(null, Bag(0, listOf(log)).plankHint(held)) // only named planks
    }

    @Test
    fun requireFourSpacesInMatchingVanillaPlanks() {
        fun hint(log: String, planks: String, count: Int): String? =
            Bag(0, listOf(JunkStack(2, log, 1), JunkStack(15, planks, count)))
                .plankHint(mapOf(log to 1, planks to count))
        assertTrue("dark_oak_planks" in requireNotNull(hint("dark_oak_log", "dark_oak_planks", 60)))
        assertEquals(null, hint("oak_log", "oak_planks", 61))
        assertEquals(null, hint("oak_log", "dark_oak_planks", 7))
        assertEquals(null, hint("stripped_oak_log", "stripped_oak_planks", 7))
    }

    @Test
    fun consolidateTheSplitReserveBeforeDroppingOnlyTheSurplus() {
        val hotbar = JunkStack(7, "cobblestone", 53)
        val pack = JunkStack(26, "cobblestone", 41)
        val bag = Bag(0, listOf(hotbar, pack, JunkStack(8, "chicken", 5), JunkStack(25, "obsidian", 3)))
        assertTrue(bag.plan(6).isEmpty())
        val move = requireNotNull(bag.reserveMerge())
        assertEquals(pack, move.source)
        assertEquals(hotbar, move.destination)
        assertEquals(listOf(hotbar.copy(count = 64), pack.copy(count = 30)) + bag.stacks.drop(2), move.expected.stacks)
        val sent = move.expected.plan(1)
        assertEquals(listOf(pack.copy(count = 30)), sent)
        val after = Bag(1, move.expected.stacks - sent.toSet())
        assertTrue("cobblestone x30, 1 slots free" in bag.report(after, sent))
    }

    @Test
    fun requireAnUnambiguousMergeAndKeepTheExistingDropBudget() {
        fun split(id: String, count: Int) = Bag(0, listOf(JunkStack(7, id, count), JunkStack(26, id, count)))
        assertEquals(null, split("diamond", 48).reserveMerge())
        assertEquals(null, split(rock, 39).reserveMerge()) // only 14 surplus blocks
        assertEquals(null, split(rock, 48).copy(free = 1).reserveMerge())
        val bag = split(rock, 48)
        assertEquals(null, bag.copy(stacks = bag.stacks + JunkStack(4, rock, 5)).reserveMerge())
        assertEquals(null, bag.copy(stacks = bag.stacks.map { it.copy(slot = it.slot + 4) }).reserveMerge())
        assertEquals(32, requireNotNull(bag.reserveMerge()).expected.plan(1).single().count)
    }

    @Test
    fun skipUnusablePartialAllowanceAndConsiderOtherRock() {
        val bag = Bag(1, listOf(JunkStack(1, rock, 48), JunkStack(2, rock, 48),
            JunkStack(3, "cobblestone", 64)))
        assertEquals(listOf(3), bag.plan(2).map { it.slot })
    }

    @Test
    fun onlyExplicitMaterialTargetsOverrideTheDiscardFilter() {
        val stone = Identifier.parse(rock)
        assertFalse(DropPickup.wanted(stone, emptySet(), discarded = true))
        assertTrue(DropPickup.wanted(stone, setOf(stone), discarded = true))
        assertFalse(DropPickup.wanted(stone, setOf(Identifier.parse("obsidian")), discarded = false))
        assertTrue(DropPickup.wanted(stone, emptySet(), discarded = false))
    }

    @Test
    fun countOnlyNetLossAfterThePickupDelay() {
        val sent = full.plan(3)
        assertFalse(ToolResult.fromText(full.report(full, sent)).succeeded)
        val after = Bag(2, full.stacks - sent.take(2).toSet())
        val report = full.report(after, sent)
        assertTrue(report.contains("x120, 2 slots free"))
        assertFalse(ToolResult.fromText(full.report(after.copy(free = 0), sent)).succeeded)
    }

    @Test
    fun ignoreOnlyDiscardedMaterialAtTheSameSiteInTheSameWorldTemporarily() {
        val level = Any()
        val piles = DiscardedPiles()
        val point = BlockPos(277, -54, -633)
        piles.remember(level, point, rock, 1000, tick = 100, helper = false)
        assertTrue(piles.near(level, point, null, 1500, tick = 200))
        assertTrue(piles.near(level, point.north(4), rock, 2000, tick = 200))
        assertFalse(piles.near(level, point.north(4), "obsidian", 2000, tick = 200))
        assertFalse(piles.near(level, point.north(7), rock, 2000, tick = 200))
        assertFalse(piles.near(Any(), point, rock, 2000, tick = 200))
        assertFalse(piles.near(level, point, rock, 91000, tick = 200))
        piles.clear()
        assertFalse(piles.near(level, point, rock, 2500, tick = 200))
    }

    @Test
    fun helperStillIgnoresClutterAfterFishingWithoutBlockingAnotherTossOrOtherItems() {
        val level = Any()
        val piles = DiscardedPiles()
        val point = BlockPos(297, 64, -597)
        piles.remember(level, point, rock, 0, tick = 100, helper = true)
        val pile = point.north(3)
        assertFalse(piles.near(level, point, null, 271000, tick = 5520))
        assertFalse(piles.near(level, pile, "cod", 271000, tick = 5520))
        piles.remember(level, point, "dirt", 271000, tick = 5520, helper = true)
        assertTrue(piles.near(level, pile, rock, 271000, tick = 5520))
        // Paused game time does not age dropped items.
        assertTrue(piles.near(level, pile, rock, 500000, tick = 5520))
        assertFalse(piles.near(level, pile, rock, 510000, tick = 6200))
    }
}
