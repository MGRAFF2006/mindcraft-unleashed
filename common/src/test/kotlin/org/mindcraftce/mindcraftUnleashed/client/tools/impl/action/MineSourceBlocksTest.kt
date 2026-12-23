package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class MineSourceBlocksTest {
    private val blocks = setOf("stone", "cobblestone", "iron_ore", "deepslate_iron_ore", "gravel", "oak_log", "glowstone")
    private fun resolve(vararg names: String) = MineTool.sourceBlocks(names.toList()) { it in blocks }

    @Test
    fun fullPackStopsLogTripsAndPointsToDroppedLogs() {
        val oak = MineTool.logTargets(resolve("oak_log"))
        val hint = requireNotNull(MineTool.logAdvice(oak, { false }) { true })
        assertTrue("drop(junk=true)" in hint && "collect(radius=8)" in hint)
        assertTrue("collect(" !in requireNotNull(MineTool.logAdvice(oak, { false }) { false }))
        val choices = MineTool.logTargets(listOf("minecraft:oak_log", "birch_log"))
        assertNull(MineTool.logAdvice(choices, { it.path == "birch_log" }) { error("room for birch") })
        assertTrue(MineTool.logTargets(listOf("mod:oak_log")).isEmpty())
        assertTrue(MineTool.logTargets(listOf("oak_log", "iron_ore")).isEmpty())
    }

    @Test
    fun diamondTripsCheckRoomForGemsAndSilkTouchOre() {
        assertTrue(MineTool.diamondTargets(listOf("diamond_ore")))
        assertTrue(MineTool.diamondTargets(listOf("minecraft:deepslate_diamond_ore", "diamond_ore")))
        assertTrue(!MineTool.diamondTargets(listOf("other:diamond_ore")))
        assertTrue(!MineTool.diamondTargets(listOf("diamond_ore", "coal_ore")))
        assertNull(MineTool.diamondAdvice(loose = false, roomForOre = true, singleTable = false))
        val full = requireNotNull(MineTool.diamondAdvice(loose = false, roomForOre = false, singleTable = false))
        assertTrue("Free a slot" in full && "collect(" !in full && "placeBlock" !in full)
        val loose = requireNotNull(MineTool.diamondAdvice(loose = true, roomForOre = true, singleTable = true))
        assertTrue("collect(radius=8)" in loose && "placeBlock(block=crafting_table)" in loose)
    }

    @Test
    fun rejectFluidsBeforeSendingMiningTargetsToBaritone() {
        assertEquals("lava", MineTool.fluidTarget(resolve("lava")))
        assertEquals(":lava", MineTool.fluidTarget(resolve(":lava")))
        assertEquals("minecraft:water", MineTool.fluidTarget(resolve("stone", "minecraft:water")))
        assertEquals(null, MineTool.fluidTarget(resolve("obsidian", "mod:lava", "magma_block")))
    }

    @Test
    fun directMiningRespectsTheObsidianTripRefusal() = runBlocking {
        for (target in listOf("obsidian", "minecraft:obsidian", ":obsidian")) {
            val result = MineTool.obsidianBlocker(resolve("stone", target)) { id ->
                assertEquals("minecraft:obsidian", id.toString())
                ObtainTool.lavaTripBlocker(16, 13.95f, -5, canEat = false, full = false)
            }
            assertEquals(ToolStatus.BLOCKED, result?.status)
            assertTrue("goToYLevel" in requireNotNull(result?.blocker))
        }
        assertNull(MineTool.obsidianBlocker(resolve("obsidian")) {
            ObtainTool.lavaTripBlocker(8, 14f, -5, canEat = false, full = false)
        })
        assertNull(MineTool.obsidianBlocker(resolve("mod:obsidian", "crying_obsidian", "stone")) {
            error("Unrelated blocks must not start a lava trip check")
        })
    }

    @Test
    fun cobblestoneMinesStoneAsWell() {
        assertEquals(listOf("stone", "cobblestone"), resolve("cobblestone"))
        assertEquals(listOf("stone", "cobblestone"), resolve("minecraft:cobblestone"))
    }

    @Test
    fun dropThatIsNotBlockBecomes() {
        assertEquals(listOf("iron_ore", "deepslate_iron_ore"), resolve("raw_iron"))
        assertEquals(listOf("gravel"), resolve("flint"))
        assertEquals(listOf("glowstone"), resolve("glowstone_dust"))
    }

    @Test
    fun testRealBlocksAreLeftAlone() {
        assertEquals(listOf("stone"), resolve("stone"))
        assertEquals(listOf("oak_log"), resolve("oak_log"))
        assertEquals(listOf("iron_ore", "deepslate_iron_ore"), resolve("iron_ore", "deepslate_iron_ore"))
    }

    @Test
    fun testMixedListIsFlattenedWithoutDuplicates() {
        assertEquals(listOf("iron_ore", "deepslate_iron_ore", "stone", "cobblestone"), resolve("raw_iron", "iron_ore", "cobblestone"))
    }
}
