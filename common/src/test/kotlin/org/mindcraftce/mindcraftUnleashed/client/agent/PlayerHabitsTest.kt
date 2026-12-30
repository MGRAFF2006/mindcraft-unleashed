package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class PlayerHabitsTest {
    private val feet = BlockPos(10, -45, 50)

    @Test
    fun aNewPlayerDoesNotInheritThePreviousDimensionsCooldownOrCoordinates() {
        val habits = PlayerHabits()
        val overworld = Any()
        habits.bindTrail(overworld)
        habits.attempted(feet, 72000, 6000)
        habits.bindTrail(overworld)
        assertFalse(habits.needsLight("mine", 0, feet.east(8), 72001))
        habits.bindTrail(Any())
        assertTrue(habits.needsLight("mine", 0, feet, 1))
    }

    @Test
    fun torchSuppliesStayAvailableForGoalVerification() {
        val habits = PlayerHabits()
        assertTrue(habits.reservesTorches(Goal(description = "Obtain 4 torch")))
        val target = Goal(description = "Pack Torches for camp")
        val trip = Goal(description = "Reach the valley", subGoals = mutableListOf(target))
        assertTrue(habits.reservesTorches(trip))
        target.status = GoalStatus.COMPLETED
        assertFalse(habits.reservesTorches(trip))
    }

    @Test
    fun switchingHabitsBackOnRespectsIndividualOptOuts() {
        val habits = PlayerHabits()
        val behavior = BehaviorConfig(torchPlace = true)
        assertTrue(habits.lightingEnabled(behavior))
        habits.enabled = false
        assertFalse(habits.lightingEnabled(behavior))
        habits.enabled = true
        assertFalse(habits.lightingEnabled(behavior.copy(torchPlace = false)))
        assertFalse(habits.lightingEnabled(behavior.copy(baritoneAllowPlace = false)))
        assertFalse(habits.lightingEnabled(behavior.copy(fastMacros = false)))
        assertFalse(habits.lightingEnabled(behavior.copy(brainEnabled = false)))
    }

    @Test
    fun onlyLightsDarkTravelOrIdleGaps() {
        val habits = PlayerHabits()
        assertTrue(habits.needsLight("mine", 6, feet, 100))
        assertTrue(habits.needsLight("goToYLevel", 2, feet, 100))
        assertTrue(habits.needsLight(null, 0, feet, 100))
        assertFalse(habits.needsLight("mine", 7, feet, 100))
        for (task in listOf("craft", "smelt", "build", "drop", "obtain", "attack", "unknown"))
            assertFalse(habits.needsLight(task, 0, feet, 100))
        habits.enabled = false
        assertFalse(habits.needsLight("mine", 0, feet, 100))
        assertFalse(habits.needsLight(null, 0, feet, 100))
    }

    @Test
    fun failedPlacementDoesNotSpamTheSameSpotOrNearbySteps() {
        val habits = PlayerHabits()
        habits.attempted(feet, 100, 6000)
        assertFalse(habits.needsLight("mine", 0, feet.east(8), 219))
        assertFalse(habits.needsLight("mine", 0, feet, 500))
        assertFalse(habits.needsLight("mine", 0, feet.above(5), 500))
        assertTrue(habits.needsLight("mine", 0, feet.north(6), 500))
    }
}
