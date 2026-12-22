package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MiningHotbarTest {
    @Test
    fun offhandIronCannotQualifyAStoneHotbarForDiamondMining() {
        val inventory = listOf(IndexedValue(0, "stone"), IndexedValue(40, "iron"))
        assertEquals(listOf("stone"), MiningRequirements.selectable(inventory))
        assertEquals(listOf("stone", "iron"), MiningRequirements.selectable(inventory + IndexedValue(35, "iron")))
    }

    @Test
    fun preparesFastestSuitableBackpackToolWithoutTouchingEquipment() {
        assertEquals(34, MiningRequirements.backpackTool(mapOf(34 to 8f, 35 to 6f, 40 to 9f)))
        assertNull(MiningRequirements.backpackTool(mapOf(36 to 9f, 40 to 8f)))
    }

    @Test
    fun leavesAnAlreadyUsableHotbarAlone() {
        assertNull(MiningRequirements.backpackTool(mapOf(8 to 4f, 9 to 8f)))
        assertNull(MiningRequirements.backpackTool(emptyMap()))
    }
}
