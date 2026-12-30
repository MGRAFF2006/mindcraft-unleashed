package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupMisses
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class DropPickupTest {
    private val log = Identifier.parse("mangrove_log")
    private val dirt = Identifier.parse("dirt")
    private val pile = BlockPos(4, 65, 6)

    @Test
    fun lostSightSuggestsMovingInsteadOfClaimingTheEntireAreaIsEmpty() {
        val result = DropPickup.noDrops(64, sightOnly = true)
        assertEquals(ToolCodes.NOT_FOUND, result.code)
        assertTrue("in sight" in result.text && "64" !in result.text)
    }

    @Test
    fun emptyRadiusAndFailedWalkCountAsFailures() {
        val empty = DropPickup.noDrops(1)
        assertFalse(empty.succeeded)
        assertEquals(ToolCodes.NOT_FOUND, empty.code)
        assertTrue(empty.text.contains("collect()"))

        val walked = DropPickup.outcome(emptyMap(), setOf(log), pile, 1, emptySet())
        assertEquals(ToolStatus.BLOCKED, walked.status)
        assertEquals(ToolCodes.NO_PROGRESS, walked.code)
        assertTrue(walked.blocker!!.contains("(4, 65, 6)"))
    }

    @Test
    fun onlyObservedDropsWithPositiveInventoryChangeAreReported() {
        val collateral = DropPickup.outcome(mapOf(dirt to 1, log to -1), setOf(log), pile, 1, emptySet())
        assertFalse(collateral.succeeded)
        val acquired = DropPickup.outcome(mapOf(dirt to 1, log to 3), setOf(log), pile, 1, emptySet())
        assertEquals(ToolStatus.OK, acquired.status)
        assertTrue(acquired.text.contains("3 mangrove_log"))
        assertFalse(acquired.text.contains("dirt"))
    }

    @Test
    fun cookingAdviceOnlySeesVerifiedGainsAndDoesNotMaskHazards() {
        val fish = Identifier.parse("tropical_fish")
        val diff = mapOf(fish to 1, dirt to 3)
        val success = DropPickup.outcome(diff, setOf(fish), pile, 1, emptySet()) { gains ->
            assertEquals(mapOf(fish to 1), gains)
            SmeltTool.mealAdvice(gains, fish, { true }) { SmeltTool.inputFailure(it, false, false, false) }
        }
        assertEquals(ToolStatus.OK, success.status)
        assertTrue("1 tropical_fish" in success.firstLine() && "Skip the furnace" in success.firstLine())
        val partial = DropPickup.outcome(diff, setOf(fish), pile, 1, emptySet(), "lava") {
            error("do not distract from safety advice")
        }
        assertEquals(ToolCodes.BLOCKED, partial.code)
        assertTrue("lava" in partial.text)
    }

    @Test
    fun blockedDropsAndFullInventorySuggestDifferentRecovery() {
        val blocked = DropPickup.outcome(emptyMap(), setOf(log), pile, 0, emptySet())
        val full = DropPickup.outcome(emptyMap(), setOf(log), pile, 0, setOf(log))
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertTrue(blocked.text.contains("inside a block"))
        assertEquals(ToolStatus.BLOCKED, full.status)
        assertTrue(full.text.contains("inventory space"))
        assertFalse(full.text.contains("offhand"))
        val missed = DropPickup.outcome(emptyMap(), setOf(log), pile, 1, setOf(log))
        assertTrue(missed.text.contains("mangrove_log"))
        assertFalse(missed.text.contains("Move to new ground"))
    }

    @Test
    fun fullBagAfterArrivingAtAPileIsNotCompleteRecovery() {
        val leggings = Identifier.parse("diamond_leggings")
        val result = DropPickup.outcome(
            mapOf(dirt to 3), setOf(dirt, leggings), pile, 1, setOf(leggings), spare = Identifier.parse("stick")
        )
        assertEquals(ToolStatus.PARTIAL, result.status)
        assertTrue(result.text.contains("3 dirt"))
        assertTrue(result.text.contains("inventory space"))
        assertTrue(result.text.contains("diamond_leggings"))
        assertTrue(result.text.contains("offhand"))
        assertFalse(result.text.contains("3 diamond_leggings"))
    }

    @Test
    fun safetyAbortPreservesVerifiedPartialGains() {
        val blocked = DropPickup.outcome(emptyMap(), setOf(log), pile, 1, emptySet(), "lava")
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals("lava", blocked.blocker)
        val partial = DropPickup.outcome(mapOf(log to 1), setOf(log), pile, 2, setOf(dirt), "lava")
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertTrue(partial.text.contains("1 mangrove_log"))
        assertTrue(partial.text.contains("lava"))
    }

    @Test
    fun aDropInsideRootsDoesNotAuthorizeDiggingIntoTheBlock() {
        assertFalse(PickupRoutes.fits(1.0, supported = true, clearAbove = true, clearHigher = true))
        assertFalse(PickupRoutes.fits(0.0, supported = false, clearAbove = true, clearHigher = true))
        assertTrue(PickupRoutes.fits(0.0, supported = true, clearAbove = true, clearHigher = false))
        assertTrue(PickupRoutes.fits(0.5, supported = false, clearAbove = true, clearHigher = true))
        assertFalse(PickupRoutes.fits(0.5, supported = true, clearAbove = true, clearHigher = false))
    }

    @Test
    fun bobbingOrChoosingAnotherStackInTheSameCellDoesNotRestartAStalledTrip() {
        val misses = PickupMisses()
        val world = Any()
        val here = pile.west()
        misses.remember(world, pile, here, 10L)
        assertTrue(misses.avoid(world, BlockPos(4, 65, 6), here.above(), 1000L))
        assertFalse(misses.avoid(world, pile.north(), here, 1000L))
        assertFalse(misses.avoid(world, pile, here.south(5), 1000L))
        assertFalse(misses.avoid(Any(), pile, here, 1000L))
        assertFalse(misses.avoid(world, pile, here, 60_010L))
        misses.remember(world, pile, here, 65_000L)
        misses.clear()
        assertFalse(misses.avoid(world, pile, here, 65_001L))
    }
}
