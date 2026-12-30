package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayerHabitsTest {
    private val feet = BlockPos(10, -45, 50)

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
