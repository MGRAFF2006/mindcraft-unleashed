package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class EatToolTest {
    @Test
    fun noFoodDoesNotLookLikeProgressOrSuggestCookingAbsentMeat() {
        val empty = EatTool.noFood(10, false)
        assertEquals(ToolStatus.FAILED, empty.status)
        assertEquals(ToolCodes.MISSING_ITEM, empty.code)
        assertFalse(empty.text.contains("Smelt"))
        assertTrue(EatTool.noFood(10, true).text.contains("Smelt"))
        assertEquals(ToolCodes.NO_PROGRESS, EatTool.noFood(20, false).code)
    }

    @Test
    fun interruptedOrUnconfirmedBitesDoNotCount() {
        assertEquals(ToolCodes.NO_PROGRESS, EatTool.outcome("mutton", 10, 10, false, false).code)
        assertEquals(ToolCodes.NO_PROGRESS, EatTool.outcome("mutton", 10, 10, true, false).code)
        assertEquals(ToolStatus.OK, EatTool.outcome("mutton", 10, 12, true, false).status)
        assertEquals(ToolStatus.OK, EatTool.outcome("golden_apple", 20, 20, true, true).status)
    }
}
