package org.mindcraftce.mindcraftUnleashed.client.world

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BlockSearchTest {
    @Test fun unknownNamesCannotTurnIntoAirTargets() {
        fun check(name: String) = invalidBlock(name) { it.toString() in setOf("minecraft:air", "example:book") }
        assertNull(check("air"))
        assertNull(check("example:book"))
        assertTrue(check("village")!!.contains("bell"))
        assertTrue(check("minecraft:book")!!.contains("leather"))
        assertTrue(check("not a block")!!.startsWith("Unknown block"))
    }
}
