package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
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
    fun recognizeTheSheetFromItsEdgeAndFromAbove() {
        val feet = BlockPos(0, -55, 0)
        val sheet = setOf(feet.north(), feet.north().west())
        assertTrue(MineTool.besideObsidianFloor(feet, sheet::contains))
        assertTrue(MineTool.besideObsidianFloor(feet.above(), sheet::contains))
        assertTrue(!MineTool.besideObsidianFloor(feet.above(2), sheet::contains))
        val column = setOf(feet.north(), feet.north().below())
        assertTrue(!MineTool.besideObsidianFloor(feet, column::contains))
    }

    @Test
    fun obsidianPrefersASelectableHarvestToolOverAFasterUnsuitablePick() {
        val speeds = mapOf("gold" to 12f, "diamond" to 8f, "netherite" to 9f)
        fun select(vararg slots: IndexedValue<String>) =
            ObsidianCasting.harvestSlot(slots.toList(), { it != "gold" }, speeds::getValue)
        val gold = IndexedValue(1, "gold")
        val diamond = IndexedValue(32, "diamond")
        val offhand = IndexedValue(40, "netherite")
        assertNull(select(gold, offhand))
        assertEquals(32, select(gold, diamond, offhand))
        assertEquals(2, select(gold, diamond, IndexedValue(2, "netherite")))
    }

    @Test
    fun floorMiningCountsPickupsAndKeepsTripBlockers() {
        val missed = MineTool.obsidianFloorResult(3, 3, 1, null)
        assertEquals(ToolStatus.BLOCKED, missed.status)
        assertTrue("obtain(item=obsidian,count=4)" in missed.text)
        assertEquals(ToolStatus.OK, MineTool.obsidianFloorResult(3, 4, 1, null).status)
        val partial = MineTool.obsidianFloorResult(1, 2, 3, null)
        assertEquals(ToolStatus.PARTIAL, partial.status)
        assertTrue("count=4" in partial.text)
        val hazard = MineTool.obsidianFloorResult(3, 3, 1, "Unsafe lava trip")
        assertEquals("Unsafe lava trip", hazard.blocker)
        assertTrue("obtain(" !in hazard.text)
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
