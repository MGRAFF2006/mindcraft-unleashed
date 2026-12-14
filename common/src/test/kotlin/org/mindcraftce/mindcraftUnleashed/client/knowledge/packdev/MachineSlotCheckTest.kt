package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef

class MachineSlotCheckTest {
    private val inscriber = mapOf(
        "ae2:inscriber" to "Menu ae2:inscriber, 8 slots: 0 RestrictedInputSlot, 1 RestrictedInputSlot, " +
            "2 RestrictedInputSlot, 3 RestrictedInputSlot, 40 AppEngSlot, 41 AppEngSlot, 42 AppEngSlot, 43 OutputSlot",
    )

    @Test
    fun rejectsBlockEntityOrderAndAcceptsMenuSlots() {
        val wrong = MachineDef(blocks = listOf("ae2:inscriber"), inputSlots = listOf(0, 1, 2), outputSlots = listOf(3))
        val p = MachineSlotCheck.problems("machines/inscriber.json", wrong, inscriber)
        assertEquals(1, p.size, p.toString())
        assertTrue(p.single().contains("outputSlots 3 is a RestrictedInputSlot; ae2:inscriber's output slot is 43"), p.single())

        val right = MachineDef(blocks = listOf("ae2:inscriber"), inputSlots = listOf(40, 41, 42), outputSlots = listOf(43))
        assertTrue(MachineSlotCheck.problems("machines/inscriber.json", right, inscriber).isEmpty())
    }

    @Test
    fun rejectsUnknownAndOutputAsInputSlots() {
        val def = MachineDef(blocks = listOf("ae2:inscriber"), inputSlots = listOf(43, 7), outputSlots = listOf(43))
        val p = MachineSlotCheck.problems("m.json", def, inscriber)
        assertTrue(p.any { it.contains("inputSlots 7 is not a slot of ae2:inscriber's menu") }, p.toString())
        assertTrue(p.any { it.contains("input slot 43 is ae2:inscriber's output slot") }, p.toString())
    }

    @Test
    fun rejectsUpgradeGroupAndNonAcceptingSlots() {
        val upgrades = MachineDef(blocks = listOf("ae2:inscriber"), inputSlots = listOf(0, 1, 2), outputSlots = listOf(43))
        val p = MachineSlotCheck.problems("machines/inscriber.json", upgrades, inscriber)
        assertEquals(3, p.size, p.toString())
        assertTrue(p.all { it.contains("outside the group of ae2:inscriber's output slot (40, 41, 42, 43)") }, p.toString())

        val furnace = mapOf(
            "m:oven" to "Menu m:oven, 3 slots: 0 Slot (accepts any item), 1 FuelSlot (accepts 2: m:coal, m:wood), 2 ResultSlot (accepts nothing)",
        )
        val ovenDef = MachineDef(blocks = listOf("m:oven"), inputSlots = listOf(0), outputSlots = listOf(2), fuelSlot = 1)
        assertTrue(MachineSlotCheck.problems("m.json", ovenDef, furnace).isEmpty())

        val display = mapOf(
            "m:press" to "Menu m:press, 3 slots: 0 Slot (accepts nothing), 1 Slot (accepts any item), 2 OutputSlot (accepts nothing)",
        )
        val pressDef = MachineDef(blocks = listOf("m:press"), inputSlots = listOf(0, 1), outputSlots = listOf(2))
        val p2 = MachineSlotCheck.problems("m.json", pressDef, display)
        assertEquals(
            listOf("m.json: slot 0 of m:press takes no item (research: Slot, accepts nothing); it cannot be an input"),
            p2,
        )
        assertEquals("FuelSlot" to "accepts 2: m:coal, m:wood", MachineSlotCheck.parse(furnace.values.single())[1])
    }

    @Test
    fun skipsBlocksWithoutOpenedMenu() {
        val def = MachineDef(blocks = listOf("m:unknown"), inputSlots = listOf(99))
        assertTrue(MachineSlotCheck.problems("m.json", def, inscriber + ("m:other" to "none (right-click opens no menu)")).isEmpty())
        assertEquals(
            mapOf(0 to "InputSlot", 2 to "OutputSlot"),
            MachineSlotCheck.slots("Menu x \"A: b\", 2 slots: 0 InputSlot, 2 OutputSlot"),
        )
    }
}
