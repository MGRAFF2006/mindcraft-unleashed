package org.mindcraftce.mindcraftUnleashed.core.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ListArgTest {
    @Test
    fun commaSeparatedText() {
        assertEquals(listOf("iron_ore", "deepslate_iron_ore"), mapOf("block" to " iron_ore, deepslate_iron_ore ,iron_ore").listArg("block"))
    }

    @Test
    fun testSingleValueIsOneElementList() {
        assertEquals(listOf("furnace"), mapOf("block" to "furnace").listArg("block"))
    }

    @Test
    fun jsonArrays() {
        assertEquals(listOf("coal_ore", "iron_ore"), mapOf("block" to "[\"coal_ore\", \"iron_ore\"]").listArg("block"))
        assertEquals(listOf("coal_ore", "iron_ore"), mapOf("block" to listOf("coal_ore", "iron_ore")).listArg("block"))
        assertEquals(listOf("coal_ore", "iron_ore"), parseToolArgs("""{"block":["coal_ore","iron_ore"]}""").listArg("block"))
    }

    @Test
    fun absent() {
        assertNull(emptyMap<String, Any?>().listArg("block"))
        assertNull(mapOf("block" to "  ").listArg("block"))
        assertNull(mapOf("block" to " , ,").listArg("block"))
        assertNull(mapOf("block" to "[]").listArg("block"))
    }
}
