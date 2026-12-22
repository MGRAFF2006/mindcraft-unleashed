package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MealHoldTest {
    @Test fun neverPressForAnUnstartedBiteOrReleaseSomeoneElsesKey() {
        val presses = mutableListOf<Boolean>()
        val hold = MealHold { presses.add(it) }
        hold.start { false }
        hold.tick()
        hold.release()
        assertEquals(emptyList<Boolean>(), presses)
    }

    @Test fun releaseAtTheEndOfEatingBeforeAnotherUseCanOpenTheFurnace() {
        val presses = mutableListOf<Boolean>()
        val hold = MealHold { presses.add(it) }
        var using = true
        hold.start { using }
        repeat(30) { hold.tick() }
        assertEquals(listOf(true), presses)
        using = false
        hold.tick()
        assertEquals(listOf(true, false), presses)
        hold.tick()
        hold.release()
        assertEquals(listOf(true, false), presses)
    }
}
