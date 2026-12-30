package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Cell
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class NightCoverTest {
    private val exposed = NightContext(false, false, timeOfDay = 15_000, busy = true)
    private val feet = BlockPos(-92, 67, 10)

    @Test fun aGapBetweenActionsIsNotAnIdlePlanningWait() {
        assertFalse(NightCover.idleGap(3000, null, 0))
        assertFalse(NightCover.idleGap(3000, 2500, 0))
        assertTrue(NightCover.idleGap(3000, 1000, 0))
    }

    @Test fun aWorkerActionDuringTheDuskCooldownRestartsTheIdleWindow() {
        val atDusk = 10_000L
        val nextPoll = atDusk + 5_000
        val finished = nextPoll - 25
        assertFalse(NightCover.idleGap(nextPoll, atDusk, finished))
        assertFalse(NightCover.idleGap(finished + 1_999, atDusk, finished))
        assertTrue(NightCover.idleGap(finished + 2_000, atDusk, finished))
    }

    @Test fun anOutstandingModelReplyDoesNotPreventCover() {
        assertTrue(NightCover.vulnerable(exposed, idle = true))
        assertTrue(NightCover.vulnerable(exposed.copy(openSky = false, skyLight = 13), idle = true))
        assertFalse(NightCover.vulnerable(exposed.copy(openSky = false), idle = true))
        assertFalse(NightCover.vulnerable(exposed, idle = false))
        for (safe in listOf(exposed.copy(timeOfDay = 5_000), exposed.copy(isPeaceful = true),
            exposed.copy(safeOrHandling = true), exposed.copy(blockLight = 9),
            exposed.copy(health = 20f, weaponScore = 305, armor = 18),
            exposed.copy(hostileNear = true), exposed.copy(isOverworld = false)))
            assertFalse(NightCover.vulnerable(safe, idle = true))
    }

    @Test fun twoPlanksCanSealAPocketButCannotBuildOpenGroundWalls() {
        val surface = { p: BlockPos -> if (p.y < feet.y) Cell.SOLID else Cell.AIR }
        val pocket = ShelterPlanner.quick(feet, surface, 2, -64, true) as ShelterPlanner.Plan.Pocket
        assertEquals(feet.below(2), pocket.stand)
        assertEquals(2, pocket.seal.size)
        assertEquals(feet, pocket.seal.last())
        assertNull(ShelterPlanner.quick(feet, surface, 1, -64, true))
        assertNull(ShelterPlanner.plan(feet, surface, 2, allowDig = false))
        assertNull(ShelterPlanner.plan(feet, { if (it == feet.below(3)) Cell.FLUID else surface(it) }, 2))
        assertTrue(ShelterPlanner.plan(feet, surface, 0, drops = { true }) is ShelterPlanner.Plan.Pocket)
        assertTrue(ShelterTool.expendable("oak_planks"))
        assertTrue(ShelterTool.expendable("dirt"))
        for (rare in listOf("diamond_block", "obsidian", "crafting_table", "bookshelf", "sand"))
            assertFalse(ShelterTool.expendable(rare))
    }

    @Test fun emptySlotsAndPartialOffhandStackCannotFundADig() {
        val dirt = net.minecraft.resources.Identifier.parse("minecraft:dirt")
        // Empty hand and one other empty slot. Future drops can merge into the offhand.
        val slots = mapOf(0 to 0, 35 to 0, 40 to 30)
        fun stock(bag: Map<Int, Int>) =
            bag.entries.sumOf { (slot, count) -> if (ShelterTool.selectable(slot, dirt)) count else 0 }
        val soil = { p: BlockPos -> if (p.y < feet.y) Cell.SOLID else Cell.AIR }
        assertEquals(0, stock(slots))
        assertNull(ShelterPlanner.quick(feet, soil, stock(slots), -64, true))
        assertNull(ShelterPlanner.quick(feet, soil, stock(slots + (35 to 1)), -64, true))
        assertTrue(ShelterPlanner.quick(feet, soil, stock(slots + (35 to 2)), -64, true) is ShelterPlanner.Plan.Pocket)
    }

    @Test fun enoughPlanksDoNotPermitSealingTheOnlyExit() {
        val surface = { p: BlockPos -> if (p.y < feet.y) Cell.HARD else Cell.AIR }
        assertTrue(ShelterPlanner.quick(feet, surface, 10, -64, false) is ShelterPlanner.Plan.Walls)
        assertFalse(NightCover.canEnclose(allowPlace = true, allowBreak = false, canBreakOut = true))
        assertFalse(NightCover.canEnclose(allowPlace = true, allowBreak = true, canBreakOut = false))
        assertFalse(NightCover.canEnclose(allowPlace = false, allowBreak = true, canBreakOut = true))
        assertTrue(NightCover.canEnclose(allowPlace = true, allowBreak = true, canBreakOut = true))
    }

    @Test fun noDuskOptionLeavesTheWorkerAndItsPendingDecisionAlone() {
        val noExit = NightCover.canEnclose(allowPlace = true, allowBreak = false, canBreakOut = true)
        val options = NightCover.Options(bed = false, knownShelter = false, canBuild = noExit)
        assertFalse(options.available)
        val fallback = NightCover.Fallback().apply { arm() }
        val started = fallback.start(options, canAct = true) {
            error("Must not invalidate the decision or stop the worker")
        }
        assertFalse(started)
        assertTrue(fallback.pending)
    }

    @Test fun knownBedRemainsPendingUntilMovementKeyIsReleased() {
        val bed = NightCover.Options(bed = true, knownShelter = false, canBuild = false)
        val fallback = NightCover.Fallback().apply { arm() }
        var interruptions = 0
        fun attempt(keyDown: Boolean) = fallback.start(bed, canAct = !keyDown) { interruptions++ }
        assertFalse(attempt(keyDown = true))
        assertTrue(fallback.pending)
        assertEquals(0, interruptions)
        assertTrue(attempt(keyDown = false))
        assertFalse(fallback.pending)
        assertFalse(attempt(keyDown = false))
        assertEquals(1, interruptions)
        fallback.arm()
        fallback.clear()
        assertFalse(attempt(keyDown = false))
    }

    @Test fun interruptedTripNoLongerBlocksLocalCoverAfterCombat() = runBlocking {
        val fallback = NightCover.Fallback().apply { arm() }
        val home = NightCover.Options(bed = false, knownShelter = true, canBuild = false)
        val owner = NightCover.Owner(playerId = 7, goalId = "gear", generation = 3, day = 12)
        assertTrue(fallback.deferLocalCover(owner))
        val trip = launch(start = CoroutineStart.UNDISPATCHED) {
            check(fallback.start(home, canAct = true, owner = owner) {})
            awaitCancellation() // interrupted before navigation returns a failure
        }
        trip.cancelAndJoin()
        assertFalse(fallback.pending)
        assertFalse(NightCover.vulnerable(exposed.copy(hostileNear = true), idle = true))
        assertTrue(NightCover.idleGap(3_000, 1_000, 0))
        assertTrue(NightCover.vulnerable(exposed, idle = true))
        assertFalse(fallback.deferLocalCover(owner))

        // Operator Stop and replacing a goal both advance the Brain generation.
        assertTrue(fallback.deferLocalCover(owner.copy(generation = 4)))
        assertTrue(fallback.deferLocalCover(owner.copy(goalId = "other")))
        assertTrue(fallback.deferLocalCover(owner.copy(playerId = 8)))
        assertTrue(fallback.deferLocalCover(owner.copy(day = 13)))
        fallback.clear()
        assertTrue(fallback.deferLocalCover(owner))
    }

    @Test fun deferringTravelForInputDoesNotGiveUpTheBed() {
        val fallback = NightCover.Fallback().apply { arm() }
        val bed = NightCover.Options(bed = true, knownShelter = false, canBuild = false)
        val owner = NightCover.Owner(7, "gear", 3, 12)
        assertFalse(fallback.start(bed, canAct = false, owner = owner) { error("operator has control") })
        assertTrue(fallback.deferLocalCover(owner))
        assertTrue(fallback.pending)
    }

    @Test fun aKnownShelterCanTakeOverFromQuickCoverUnderLeaves() {
        val leaves = exposed.copy(openSky = false, skyLight = 12)
        assertTrue(NightCover.vulnerable(leaves, idle = true))
        assertTrue(NightSchedule.needsNightSafety(leaves))
        assertTrue(NightSchedule.exposedFallbackDue(NightSchedule.EXPOSED_FALLBACK_MS, 0, leaves))
        assertFalse(NightSchedule.needsNightSafety(leaves.copy(skyLight = 11)))
        assertFalse(NightSchedule.needsNightSafety(leaves.copy(blockLight = 7)))
    }

    @Test fun lostBedOrUnreachableShelterAfterInterruptionRequiresAPlannerWake() {
        for (bed in listOf(true, false)) {
            val events = mutableListOf<String>()
            val fallback = NightCover.Fallback().apply { arm() }
            val options = NightCover.Options(bed, knownShelter = !bed, canBuild = false)
            val started = fallback.start(options, canAct = true) {
                events += "interrupt"
            }
            assertTrue(started)
            // Navigation or sleep failed. There is still no safe way to build.
            if (NightCover.fallbackFailure(null) != null) events += "wake"
            assertEquals(listOf("interrupt", "wake"), events)
        }
    }

    @Test fun changedSiteAlertsThePlannerButAStopOrSuccessfulShelterDoesNot() {
        val fallback = NightCover.Fallback().apply { arm() }
        val options = NightCover.Options(bed = false, knownShelter = false, canBuild = true)
        assertTrue(fallback.start(options, canAct = true) {})
        for (reason in listOf("Shelter failed: site changed.", "Shelter not started: hostile nearby",
                "No shelter possible here: wet ground")) {
            assertEquals(reason, NightCover.fallbackFailure(ToolResult.fromText(reason)))
        }
        assertNull(NightCover.fallbackFailure(ToolResult.cancelled("Action was interrupted")))
        assertNull(NightCover.fallbackFailure(ToolResult.ok("Stayed in the shelter until morning.")))
    }

    @Test fun roofNeedsAnAnchorAndEveryStepHasSupport() {
        val surface = { p: BlockPos -> if (p.y < feet.y) Cell.HARD else Cell.AIR }
        fun plan(n: Int) = ShelterPlanner.quick(feet, surface, n, -64, false)
        assertNull(plan(9))
        val walls = plan(10) as ShelterPlanner.Plan.Walls
        val placed = mutableSetOf<BlockPos>()
        for (next in walls.place) {
            assertTrue(net.minecraft.core.Direction.entries.any { dir ->
                val adjacent = next.relative(dir)
                adjacent in placed || surface(adjacent) == Cell.HARD
            })
            placed.add(next)
        }
        assertEquals(feet.above(2), walls.place.last())
        assertTrue(ShelterPlanner.enclosed(feet) { if (it in placed) Cell.SOLID else surface(it) })
    }

    @Test fun aFailedAttemptNeedsANewSiteOrNewMaterials() {
        assertTrue(NightCover.canRetry(null, feet, 0, 0))
        assertFalse(NightCover.canRetry(feet, feet.east(), 2, 2))
        assertTrue(NightCover.canRetry(feet, feet.east(4), 2, 2))
        assertTrue(NightCover.canRetry(feet, feet, 2, 9))
    }
}
