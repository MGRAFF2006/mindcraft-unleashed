package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ItemNamesTest {
    private val ids = listOf("minecraft:stone", "somemod:controller", "somemod:cable", "othermod:cable").map(Identifier::parse)

    @Test
    fun testPickResolvesUniqueBarePath() {
        assertEquals(Identifier.parse("somemod:controller"), ItemNames.pick("controller", ids))
        assertNull(ItemNames.pick("cable", ids))
        assertNull(ItemNames.pick("drive", ids))
    }

    @Test
    fun matchNormalizesDisplayNames() {
        val byKey = mapOf(
            "battery box" to listOf(Identifier.parse("techreborn:low_voltage_su")),
            "oak planks" to listOf(Identifier.parse("minecraft:oak_planks"), Identifier.parse("othermod:oak_planks")),
            "crate" to listOf(Identifier.parse("moda:crate"), Identifier.parse("modb:crate")),
        )
        val box = Identifier.parse("techreborn:low_voltage_su")
        for (name in listOf("Battery Box", "battery box", "battery_box", "techreborn:battery_box", "Battery-Box!")) {
            assertEquals(box, ItemNames.match(name, byKey), name)
        }
        assertNull(ItemNames.match("othermod:battery_box", byKey))
        assertEquals(Identifier.parse("minecraft:oak_planks"), ItemNames.match("Oak Planks", byKey))
        assertNull(ItemNames.match("crate", byKey))
        assertEquals(Identifier.parse("modb:crate"), ItemNames.match("modb:crate", byKey))
        assertEquals("battery box", ItemNames.key("  Battery__Box "))
    }
}
