package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.HotbarRefill.Supply
import org.mindcraftce.mindcraftUnleashed.client.agent.TravelKit.Swap

class HotbarRefillTest {
    private val refill = HotbarRefill()
    private val bag = mutableMapOf<Int, Supply>()
    private fun tick(tick: Int, active: Int? = null, idle: Boolean = active == null) =
        refill.plan(tick, active, idle, { it !in bag }, bag::get)

    @Test fun mealRestoringTheSelectionWaitsForIdleAndRefillsTheOriginalSlotOnce() {
        bag[4] = Supply("bread", nutrition = 5)
        bag[6] = Supply("bread", 4, 5)
        bag[9] = Supply("cooked_beef", 10, 8)
        bag[35] = Supply("bread", 3, 5)
        assertNull(tick(1))
        assertNull(tick(2, active = 4))
        bag.remove(4)
        assertNull(tick(3, active = 0))
        assertNull(tick(4, idle = false))
        assertEquals(Swap(35, 4), tick(5))
        // Even a rejected click must not send another swap on a later tick.
        assertNull(tick(25))
    }

    @Test fun occupiedSlotAndOldObservationsCannotCauseDelayedSwaps() {
        bag[9] = Supply("torch", 32)
        bag[0] = Supply("torch")
        tick(1, active = 0)
        bag.remove(0)
        assertNull(tick(2, idle = false))
        bag[0] = Supply("water_bucket")
        assertNull(tick(3))
        bag.remove(0)
        assertNull(tick(4))

        bag[0] = Supply("torch")
        tick(5, active = 0)
        bag.remove(0)
        assertNull(tick(100))
        bag[0] = Supply("torch")
        tick(101, active = 0)
        bag.remove(0)
        refill.reset()
        assertNull(tick(102))
    }

    @Test fun brokenToolsRequireAnExactUsableBackpackSpare() {
        bag[8] = Supply("iron_pickaxe", uses = 1)
        bag[9] = Supply("diamond_pickaxe", uses = 500)
        bag[10] = Supply("iron_pickaxe", uses = 1)
        bag[40] = Supply("iron_pickaxe", uses = 180)
        tick(1, active = 8)
        bag.remove(8)
        assertNull(tick(2))
        bag[11] = Supply("iron_pickaxe", uses = 160)
        assertNull(tick(3))
        bag[8] = Supply("iron_pickaxe", uses = 2)
        tick(4, active = 8)
        bag.remove(8)
        assertEquals(Swap(11, 8), tick(5))
    }

    @Test fun throttleDelaysASecondDepletionAndRechecksTheSource() {
        bag[2] = Supply("oak_planks")
        bag[9] = Supply("oak_planks", 32)
        tick(1, active = 2)
        bag.remove(2)
        assertEquals(Swap(9, 2), tick(2))
        bag[3] = Supply("torch")
        bag[9] = Supply("torch", 32)
        tick(3, active = 3)
        bag.remove(3)
        assertNull(tick(4))
        bag[9] = Supply("sand")
        bag[10] = Supply("torch", 5)
        assertEquals(Swap(10, 3), tick(13))
    }

    @Test fun onlyOrdinaryLastUsesQualify() {
        assertTrue(Supply("cobblestone").lastUse())
        assertFalse(Supply("cobblestone", 2).lastUse())
        assertFalse(Supply("iron_axe", uses = 100).lastUse())
        assertFalse(Supply("shield", uses = 1).lastUse())
        assertFalse(Supply("sand").lastUse())
        for (food in listOf("rotten_flesh", "pufferfish", "golden_apple"))
            assertFalse(Supply(food, nutrition = 4).lastUse())
    }
}
