package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TravelLeashTest {
    private val origin = BlockPos(100, 64, -50)

    @Test
    fun insideLeash() {
        assertFalse(Navigation.beyondLeash(origin, origin.offset(200, -60, 100), 256))
        assertFalse(Navigation.beyondLeash(origin, origin.offset(256, 0, 0), 256))
    }

    @Test
    fun pastLeashInAnyHorizontalDirection() {
        assertTrue(Navigation.beyondLeash(origin, origin.offset(257, 0, 0), 256))
        assertTrue(Navigation.beyondLeash(origin, origin.offset(-200, 0, -200), 256))
    }

    @Test
    fun zeroLimitDisablesIt() {
        assertFalse(Navigation.beyondLeash(origin, origin.offset(100_000, 0, 0), 0))
    }
}
