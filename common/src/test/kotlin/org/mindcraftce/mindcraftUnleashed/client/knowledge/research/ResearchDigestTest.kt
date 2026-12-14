package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.MachineSlotCheck
import java.nio.file.Files
import java.nio.file.Path

class ResearchDigestTest {
    @TempDir
    lateinit var dir: Path

    @BeforeEach
    fun setUp() {
        Library.overrideRoot = dir
    }

    @AfterEach
    fun tearDown() {
        Library.overrideRoot = null
    }

    @Test
    fun testDescribeMenuSortsSlots() {
        assertEquals("Menu m:press \"Press\", 3 slots: 0 InputSlot, 1 InputSlot, 2 OutputSlot",
            ResearchDigest.describeMenu("m:press", "Press", listOf(2 to "OutputSlot", 0 to "InputSlot", 1 to "InputSlot")))
        assertEquals("Menu m:box, 0 slots", ResearchDigest.describeMenu("m:box", null, emptyList()))
        val bench = ResearchDigest.describeMenu("m:bench", null, (0..5).map { it to (if (it == 0) "CellSlot" else "Slot (accepts nothing)") })
        assertEquals("Menu m:bench, 6 slots: 0 CellSlot, 1-5 Slot (accepts nothing)", bench)
        assertEquals((1..5).associateWith { "Slot" } + (0 to "CellSlot"), MachineSlotCheck.slots(bench))
    }

    @Test
    fun testDigestSummarizesMenusBlockEntities() {
        val skills = dir.resolve("skills/m/1.0").also { Files.createDirectories(it) }
        Files.writeString(skills.resolve("cards.jsonl"), listOf(
            """{"id":"m:press","mod":"m","name":"Press","kind":"block","facts":{"observed.placed":"yes","observed.blockEntity":"m:press","observed.screen":"Menu m:press \"Press\", 2 slots: 0 InputSlot, 1 OutputSlot","madeBy":"crafting (4x iron)"}}""",
            """{"id":"m:cable","mod":"m","name":"Cable","kind":"block","facts":{"observed.placed":"no (the world shows minecraft:air)"}}""",
            """{"id":"m:tank","mod":"m","name":"Tank","kind":"block","facts":{"observed.placed":"yes","observed.blockEntity":"m:tank","observed.screen":"none (right-click opens no menu)","madeBy":"crafting (glass)"}}""",
            """{"id":"m:plate","mod":"m","name":"Plate","kind":"item","facts":{"madeBy":"m:press (1x ingot)"}}""",
        ).joinToString("\n") + "\n")
        val d = ResearchDigest.of("m", "1.0")
        assertTrue(d.contains("4 cards, 3 blocks (3 tried in the research world), 1 items"), d)
        assertTrue(d.contains("- m:press (Press): Menu m:press \"Press\", 2 slots: 0 InputSlot, 1 OutputSlot"), d)
        assertTrue(d.contains("block entity but no menu (1): tank"), d)
        assertTrue(d.contains("cannot stand alone (setblock left nothing): cable"), d)
        assertTrue(d.contains("- crafting: 2 (press, tank)"), d)
        assertTrue(d.contains("- m:press: 1 (plate)"), d)
        assertEquals(d, ResearchDigest.of("m", "1.0"))
    }
}
