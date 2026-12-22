package org.mindcraftce.mindcraftUnleashed.client.world

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BlockSearchTest {
    @Test fun unknownNamesCannotTurnIntoAirTargets() {
        fun check(name: String) = invalidBlock(name, entity = { it.path == "sheep" }) { it.toString() in setOf("minecraft:air", "example:book") }
        assertNull(check("air"))
        assertTrue(check("sheep")!!.contains("huntEntity(entityType='sheep', attack=false)"))
        assertTrue(check("minecraft:sheep")!!.contains("attack=false"))
        assertNull(check("example:book"))
        assertTrue(check("village")!!.contains("bell"))
        assertTrue(check("minecraft:book")!!.contains("leather"))
        assertTrue(check("not a block")!!.startsWith("Unknown block"))
    }
}
