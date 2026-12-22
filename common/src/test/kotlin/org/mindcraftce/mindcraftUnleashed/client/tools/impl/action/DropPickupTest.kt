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
    fun emptyRadiusAndFailedWalkCountAsFailures() {
        val empty = DropPickup.noDrops(1)
        assertFalse(empty.succeeded)
        assertEquals(ToolCodes.NOT_FOUND, empty.code)
        assertTrue(empty.text.contains("collect()"))

        val walked = DropPickup.outcome(emptyMap(), setOf(log), pile, 1, false)
        assertEquals(ToolStatus.BLOCKED, walked.status)
        assertEquals(ToolCodes.NO_PROGRESS, walked.code)
        assertTrue(walked.blocker!!.contains("(4, 65, 6)"))
    }

    @Test
    fun onlyObservedDropsWithPositiveInventoryChangeAreReported() {
        val collateral = DropPickup.outcome(mapOf(dirt to 1, log to -1), setOf(log), pile, 1, false)
        assertFalse(collateral.succeeded)
        val acquired = DropPickup.outcome(mapOf(dirt to 1, log to 3), setOf(log), pile, 1, false)
        assertEquals(ToolStatus.OK, acquired.status)
        assertTrue(acquired.text.contains("3 mangrove_log"))
        assertFalse(acquired.text.contains("dirt"))
    }

    @Test
    fun blockedDropsAndFullInventorySuggestDifferentRecovery() {
        val blocked = DropPickup.outcome(emptyMap(), setOf(log), pile, 0, false)
        val full = DropPickup.outcome(emptyMap(), setOf(log), pile, 0, true)
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertTrue(blocked.text.contains("inside a block"))
        assertEquals(ToolStatus.BLOCKED, full.status)
        assertTrue(full.text.contains("inventory space"))
    }

    @Test
    fun safetyAbortPreservesVerifiedPartialGains() {
        val blocked = DropPickup.outcome(emptyMap(), setOf(log), pile, 1, false, "lava")
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals("lava", blocked.blocker)
        val partial = DropPickup.outcome(mapOf(log to 1), setOf(log), pile, 2, false, "lava")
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
