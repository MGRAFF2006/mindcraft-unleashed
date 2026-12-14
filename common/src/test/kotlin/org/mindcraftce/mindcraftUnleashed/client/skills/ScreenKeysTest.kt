package org.mindcraftce.mindcraftUnleashed.client.skills

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScreenKeysTest {
    @Test
    fun keyNames() {
        assertEquals(257 to 0, ScreenKeys.parse("Enter"))
        assertEquals(84 to ScreenKeys.MOD_CONTROL, ScreenKeys.parse("ctrl+t"))
        assertEquals(258 to ScreenKeys.MOD_SHIFT, ScreenKeys.parse("shift + tab"))
        assertEquals(290 to 0, ScreenKeys.parse("f1"))
        assertEquals(55 to 0, ScreenKeys.parse("7"))
        assertNull(ScreenKeys.parse("hyper"))
        assertNull(ScreenKeys.parse("meta+a"))
        assertEquals(listOf(341, 340), ScreenKeys.modifierKeys(ScreenKeys.MOD_CONTROL or ScreenKeys.MOD_SHIFT))
    }
}
