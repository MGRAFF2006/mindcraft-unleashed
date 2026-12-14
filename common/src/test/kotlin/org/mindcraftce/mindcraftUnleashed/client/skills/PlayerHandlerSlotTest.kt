package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayerHandlerSlotTest {
    @Test
    fun mapsInventoryIndices() {
        assertEquals(36, playerHandlerSlot(0))
        assertEquals(44, playerHandlerSlot(8))
        assertEquals(9, playerHandlerSlot(9))
        assertEquals(35, playerHandlerSlot(35))
        assertEquals(8, playerHandlerSlot(36))
        assertEquals(5, playerHandlerSlot(39))
        assertEquals(45, playerHandlerSlot(40))
    }
}
