package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MineQuantityTest {
    @Test
    fun addsRequestedCountToDropsAlreadyHeld() {
        assertEquals(3, Navigation.mineQuantity(held = 0, more = 3))
        assertEquals(8, Navigation.mineQuantity(held = 6, more = 2))
        assertEquals(9, Navigation.mineQuantity(held = 8, more = 1))
    }

    @Test
    fun testClampsInsteadOfOverflowing() {
        assertEquals(Int.MAX_VALUE, Navigation.mineQuantity(held = 64, more = Int.MAX_VALUE))
    }
}
