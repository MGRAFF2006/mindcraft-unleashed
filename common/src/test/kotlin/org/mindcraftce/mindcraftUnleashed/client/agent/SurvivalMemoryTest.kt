package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStateData
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStorage
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import java.nio.file.Files
import java.nio.file.Path

class SurvivalMemoryTest {
    private val here = WorldPos(10, 64, -12)
    private val start = SurvivalMemory.Sample("first", 10, here, mapOf("diamond" to 3))

    @Test
    fun aFreshWorkerRecoversWorldEvidenceWithoutTheOldGoalOrInventoryBaseline(@TempDir dir: Path) {
        val bank = MemoryBank()
        bank.survival.observe(start, mapOf("furnace" to here)) { _, _ -> false }
        bank.survival.observe(start.copy(tick = 30, inventory = mapOf("diamond" to 5)), emptyMap()) { _, _ -> false }
        val state = BotStateData(7, "Andy", bank.toJson(), lastSaved = "2026-12-22T13:00:00Z")
        fun path(world: String) = BotStorage.statePath(dir, BotStorage.worldDirectory(world, null), true)!!
        val saved = path("camp")
        Files.createDirectories(saved.parent)
        Files.writeString(saved, FileJson.encodeToString(BotStateData.serializer(), state))
        assertFalse(Files.exists(path("mine")))

        val restored = MemoryBank()
        val decoded = FileJson.decodeFromString(BotStateData.serializer(), Files.readString(saved))
        restored.loadFromJson(decoded.memoryBank)
        assertEquals("", restored.survival.recall("first", here, "diamond"))
        val next = start.copy(goalId = "second", inventory = null)
        restored.survival.observe(next, emptyMap()) { _, _ -> false }
        val text = restored.survival.recall("second", here, "smelt iron")
        assertTrue("furnace (10, 64, -12)" in text && "+2 diamond" in text, text)
        restored.survival.observe(next.copy(tick = 30, inventory = mapOf("diamond" to 20)), emptyMap()) { _, _ -> false }
        assertFalse("+20 diamond" in restored.survival.recall("second", here, "diamond"))
        assertFalse("first" in saved.toFile().readText())
        restored.clear()
        restored.survival.observe(next, emptyMap()) { _, _ -> false }
        assertTrue(restored.survival.recall("second", here, "smelt iron").isEmpty())
    }

    @Test
    fun removedBlocksDisappearButUnloadedSitesAndOtherDimensionsSurvive() {
        val memory = SurvivalMemory()
        memory.observe(start, mapOf("diamond_ore" to here, "chest" to here.copy(x = 80))) { _, _ -> false }
        val nether = start.copy(tick = 15, pos = here.copy(dimension = WorldPos.THE_NETHER), inventory = mapOf("gold" to 2))
        assertTrue(memory.due("first", 15, nether.pos, sampling = true))
        memory.observe(nether, mapOf("lava" to nether.pos)) { _, _ -> true }
        assertEquals("", memory.recall("first", here, "diamond"))
        val away = memory.recall("first", nether.pos, "diamond")
        assertTrue("lava" in away && "diamond" !in away && "chest" !in away && "gold" !in away, away)
        memory.observe(start.copy(tick = 35), emptyMap()) { site, _ -> site == here }
        val back = memory.recall("first", here, "diamond")
        assertTrue("chest" in back && "diamond" !in back && "lava" !in back, back)
    }

    @Test
    fun compactRecallSelectsTheGoalAndNearbyHazardsOverUnrelatedSites() {
        val memory = SurvivalMemory()
        val sites = listOf("chest", "furnace", "barrel", "wheat", "obsidian", "carrots", "lava", "deepslate_diamond_ore")
            .mapIndexed { index, id -> id to here.copy(x = here.x + index) }.toMap()
        memory.observe(start, sites) { _, _ -> false }
        val text = memory.recall("first", here, "mine diamonds")
        assertTrue("deepslate_diamond_ore" in text && "lava" in text && "carrots" !in text, text)
        assertTrue("carrots" in memory.recall("first", here, "find food"))
        memory.suspendSampling()
        assertTrue(memory.recall("first", here, "mine diamonds").isEmpty())
        assertTrue(memory.due("first", 12, here, sampling = true))
    }

    @Test
    fun repeatedSightingsDoNotCrowdOutNotesAndOnlyTransientEvidenceExpires() {
        val bank = MemoryBank()
        bank.remember("entrance", "east side")
        repeat(150) { i ->
            val blocks = mapOf("oak_log" to here.copy(x = i * 32))
            bank.survival.observe(start.copy(tick = i * 20), blocks, nowMs = 1000L) { _, _ -> false }
        }
        val count = bank.survival.toJson().size
        assertTrue(count in 1 until 150)
        bank.survival.observe(start, mapOf("oak_log" to here.copy(x = 149 * 32 + 1)), 2000L) { _, _ -> false }
        assertEquals(count, bank.survival.toJson().size)
        bank.survival.observe(start, mapOf("lava" to here), 3000L) { _, _ -> false }
        assertTrue("lava" in bank.survival.recall("first", here, "wood"))
        bank.survival.observe(start, emptyMap(), nowMs = 8 * 86_400_000L) { _, _ -> false }
        val text = bank.survival.recall("first", here, "wood")
        assertTrue("lava" !in text && "oak_log" in text, text)
        assertEquals("east side", bank.recallNote("entrance"))
    }
}
