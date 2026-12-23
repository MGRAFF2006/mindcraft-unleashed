package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.serialization.json.buildJsonObject
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStateData
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.world.BotState
import org.mindcraftce.mindcraftUnleashed.client.world.EntityInfo
import org.mindcraftce.mindcraftUnleashed.client.world.DroppedStack
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import java.util.Locale

class BrainSightAndStorageTest {

    @Test
    fun testBotStateDataRoundTripsBrainSummary() {
        val v5 = BotStateData(
            version = 5,
            name = "Andy",
            memoryBank = buildJsonObject {},
            historySummary = "Task mined stone",
            brainSummary = "Player wants a base by the river",
            lastSaved = "2026-12-06T00:00:00Z"
        )
        val encoded = FileJson.encodeToString(BotStateData.serializer(), v5)
        val decoded = FileJson.decodeFromString(BotStateData.serializer(), encoded)
        assertEquals("Player wants a base by the river", decoded.brainSummary)
        assertEquals("Task mined stone", decoded.historySummary)

        val legacyV4 = """
            {
              "version": 4,
              "name": "Andy",
              "memoryBank": {},
              "historySummary": "Old summary",
              "lastSaved": "2026-12-01T00:00:00Z"
            }
        """.trimIndent()
        val decodedLegacy = FileJson.decodeFromString(BotStateData.serializer(), legacyV4)
        assertNull(decodedLegacy.brainSummary)
        assertEquals("Old summary", decodedLegacy.historySummary)
    }

    @Test
    fun worldPulseFormatsStats() {
        val savedLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("de-DE"))
            val nearby = BotState.formatCompactNearby(listOf(
                EntityInfo("Steve", "player", Vec3(10.0, 64.0, -5.0), 20f, 4.25, hostile = false),
                EntityInfo("Zombie", "zombie", Vec3(14.0, 64.0, -5.0), 20f, 7.2, hostile = true),
                EntityInfo("Zombie", "zombie", Vec3(18.0, 64.0, -5.0), 20f, 11.8, hostile = true),
                EntityInfo("Cow", "cow", Vec3(20.0, 64.0, 0.0), 10f, 13.4, hostile = false)
            ))
            val memory = MemoryBank().apply {
                remember("home", BlockPos(0, 64, 0))
                remember("plan", "build near river")
            }
            val pulse = BrainPrompter.formatWorldPulse(
                stats = "HP 18/20 | Food 16/20 | Pos (12, 64, -8) overworld/plains | Time night (15000) | rain | survival",
                equipment = "Head: iron_helmet\nMainhand: iron_pickaxe",
                inventory = """iron_pickaxe (240/250), sample_mod:su "Energy Storage" x1, bread x8""",
                nearby = nearby,
                memory = memory.toCompactText()
            )
            assertTrue(pulse.startsWith("=== WORLD PULSE ==="), pulse)
            assertTrue("Equipment: Head: iron_helmet, Mainhand: iron_pickaxe" in pulse, pulse)
            assertTrue("""Inventory: iron_pickaxe (240/250), sample_mod:su "Energy Storage" x1, bread x8""" in pulse, pulse)
            assertTrue("Players: Steve (10, 64, -5, 4.3m)" in pulse, pulse)
            assertTrue("Hostiles: zombie x2 (7m)" in pulse, pulse)
            assertTrue("Other nearby: cow (13m)" in pulse, pulse)
            assertTrue("Waypoints: home (0, 64, 0)" in pulse, pulse)
            assertTrue("Notes: plan=build near river" in pulse, pulse)
        } finally {
            Locale.setDefault(savedLocale)
        }
    }

    @Test
    fun emptyPickupHintTracksTheCurrentScanWithoutHidingOtherEntities() {
        val fish = EntityInfo("Fish", "tropical_fish", Vec3(5.0, 62.0, 0.0), 3f, 5.0)
        val stack = EntityInfo("Fish", "item", Vec3(4.0, 62.0, 0.0), null, 4.0,
            drop = DroppedStack("tropical_fish", 1))
        val current = TaskDirective("Gather food")
        fun worker(scan: BotState.NearbyScan) =
            Agent.WorldPulseSnapshot("", "", "", scan.text, emptyPickupRadius = scan.emptyPickupRadius)
                .workerNearby(current, null)
        val empty = worker(BotState.nearbyScan(emptyList(), 12))
        assertTrue("No pickup candidates within 12 blocks" in empty && "Skip collect" in empty)
        val nearby = worker(BotState.nearbyScan(listOf(fish), 32))
        assertTrue("Other nearby: tropical_fish" in nearby && "Skip collect" in nearby)
        val spawned = worker(BotState.nearbyScan(listOf(fish, stack), 32))
        assertTrue("collect radius >= 4" in spawned && "Skip collect" !in spawned)
        val blocked = worker(BotState.nearbyScan(listOf(stack), 32) { false })
        assertTrue("blocked" in blocked && "No pickup candidates" !in blocked)
    }

    @Test
    fun aCachedEmptyScanCannotDiscourageTheAssignedRecovery() {
        val pulse = Agent.WorldPulseSnapshot("", "", "", "Nearby: none", emptyPickupRadius = 32)
        val recovery = TaskDirective("Recover lost gear")
        assertTrue("Skip collect" in pulse.workerNearby(recovery.copy(), recovery))
        assertEquals(pulse.nearby, pulse.workerNearby(recovery, recovery))
        assertEquals(pulse.nearby, pulse.workerNearby(null, recovery))
        assertEquals(pulse.nearby, pulse.copy(emptyPickupRadius = null).workerNearby(recovery, null))
    }

    @Test
    fun pickupHintsUseOpenCellsActualIdsAndEnoughRadius() {
        val drops = listOf(
            EntityInfo("Misleading name", "item", Vec3(-0.2, 65.0, 0.0), null, 1.3, drop = DroppedStack("mud", 2)),
            EntityInfo("Renamed", "item", Vec3(1.6, 64.0, 0.0), null, 1.6, drop = DroppedStack("oak_log", 3)),
            EntityInfo("Another", "item", Vec3(4.0, 64.0, 0.0), null, 4.0, drop = DroppedStack("oak_log", 4))
        )
        val text = BotState.formatCompactNearby(drops) { it.x >= 0 }
        assertTrue("oak_log x3 at y=64 (collect radius >= 2)" in text, text)
        assertFalse("mud" in text || "item x" in text || "Renamed" in text || "x4" in text, text)
        val blocked = BotState.formatCompactNearby(drops) { false }
        assertTrue("Skip collect" in blocked, blocked)
        assertFalse("radius" in blocked, blocked)
        val full = BotState.formatCompactNearby(listOf(drops.first().copy(drop = DroppedStack("mud", 2, hasRoom = false))))
        assertTrue("Free space" in full && "radius" !in full, full)
    }

    @Test
    fun scarceLogsAreVisibleAmongMoreCommonTerrain() {
        val terrain = (1..12).associate { "stone_$it" to 40 } + mapOf("mangrove_log" to 3, "oak_log" to 1)
        val text = BotState.formatCompactNearbyBlocks(terrain)
        assertTrue("oak_log x1" in text && "mangrove_log x3" in text, text)
        assertTrue("(+4 more)" in text, text)
    }

    @Test
    fun worldPulseOmitsEmptyEquipment() {
        val pulse = BrainPrompter.formatWorldPulse(
            stats = "HP 20/20 | Food 20/20 | Pos (0, 64, 0) overworld/plains | Time day (6000) | clear | survival",
            equipment = "No equipment",
            inventory = "Empty inventory",
            nearby = BotState.formatCompactNearby(emptyList()),
            memory = MemoryBank().toCompactText()
        )
        assertFalse("Equipment:" in pulse, pulse)
        assertFalse("Waypoints:" in pulse, pulse)
        assertFalse("Notes:" in pulse, pulse)
        assertTrue("Nearby: none" in pulse, pulse)
    }

    @Test
    fun memoryBankToCompactTextCapsWaypoints() {
        val bank = MemoryBank()
        assertEquals("", bank.toCompactText())
        repeat(10) { i -> bank.remember("wp$i", BlockPos(i, 64, i)) }
        repeat(9) { i -> bank.remember("note$i", "line1\nline2 " + "a".repeat(80) + " $i") }
        val compact = bank.toCompactText()
        val lines = compact.lines()
        assertTrue(lines[0].startsWith("Waypoints:") && "(+2 more; use recall())" in lines[0], compact)
        assertTrue(lines[1].startsWith("Notes:") && "(+3 more; use recall())" in lines[1], compact)
        assertFalse("\nline2" in lines[1], compact)
        assertEquals(9, bank.allNotes().size)
    }

    @Test
    fun botStateFormatCompactNearbyCapsOtherEntityTypes() {
        val entities = (1..7).map { i ->
            EntityInfo("Mob$i", "mob_$i", Vec3(i.toDouble(), 64.0, 0.0), 10f, i.toDouble(), hostile = false)
        }
        val text = BotState.formatCompactNearby(entities)
        assertTrue("Other nearby:" in text && "(+2 more)" in text, text)
    }

    @Test
    fun brainToolRegistryExposesRecipe() {
        val recipe = BrainToolRegistry.get("recipe")
        val recall = BrainToolRegistry.get("recall")
        val planObtain = BrainToolRegistry.get("planObtain")
        assertNotNull(recipe)
        assertNotNull(recall)
        assertNotNull(planObtain)
        assertFalse(recipe!!.isAction)
        assertFalse(recall!!.isAction)
        assertFalse(planObtain!!.isAction)

        assertNull(BrainToolRegistry.get("captureView", includeCaptureView = false))
        assertFalse(BrainToolRegistry.schemas(includeCaptureView = false).any { it.function.name == "captureView" })
        assertFalse("captureView" in BrainToolRegistry.signatureLines(includeCaptureView = false))

        val capture = BrainToolRegistry.get("captureView", includeCaptureView = true)
        assertNotNull(capture)
        assertFalse(capture!!.isAction)
        assertTrue(BrainToolRegistry.schemas(includeCaptureView = true).any { it.function.name == "captureView" })
        assertTrue("captureView" in BrainToolRegistry.signatureLines(includeCaptureView = true))

        ToolRegistry.registerDefaults()
        assertNull(ToolRegistry.get("planObtain"))
        assertNotNull(ToolRegistry.get("obtain"))
    }
}
