package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class KnowledgeIndexTest {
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

    private val box = Card(
        "somemod:low_voltage_su",
        "somemod",
        "Battery Box",
        aliases = listOf("Batteriebox", "Boîte à piles"),
        kind = "block",
        facts = mapOf("stores" to "40,000 E"),
        description = listOf("Basic tier energy storage"),
        summary = "Battery Box (somemod:low_voltage_su), a block from somemod. Basic tier energy storage.",
    )
    private val panel = Card(
        "somemod:solar_panel",
        "somemod",
        "Solar Panel",
        kind = "block",
        description = listOf("Generates energy from sunlight"),
        summary = "Solar Panel, a block from somemod. Generates energy from sunlight.",
    )
    private val ingot = Card(
        "somemod:tin_ingot",
        "somemod",
        "Tin Ingot",
        category = "ingots",
        summary = "Tin Ingot, an item from somemod.",
    )
    private val other = Card(
        "othermod:battery",
        "othermod",
        "Battery",
        summary = "Battery, an item from othermod.",
    )

    private fun index() = KnowledgeIndex(
        listOf(box, panel, ingot, other).map(KnowledgeIndex::cardDoc) +
            KnowledgeIndex.topicDocs(
                "somemod",
                "somemod/knowledge.md",
                "# Energy\nCables connect generators to storage and machines.\n# Ores\nTin is found below y 40.",
            ),
    )

    @Test
    fun searchMatchesNamesDescriptionsAliasesAndIds() {
        val idx = index()
        assertEquals("card:somemod:low_voltage_su", idx.search("battery box").first().doc.id)
        assertEquals("card:somemod:low_voltage_su", idx.search("energy storage").first().doc.id)
        assertEquals("card:somemod:low_voltage_su", idx.search("Batteriebox").first().doc.id)
        assertEquals("card:somemod:low_voltage_su", idx.search("what is somemod:low_voltage_su for").first().doc.id)
        assertEquals("card:somemod:tin_ingot", idx.search("tin ingots").first().doc.id)
    }

    @Test
    fun topicsSplitAtHeadingsAndFilterByMod() {
        val idx = index()
        val hit = idx.search("how do cables connect").first().doc
        assertEquals("Energy", hit.title)
        assertTrue(hit.text.startsWith("Cables connect"))
        assertEquals(listOf("card:othermod:battery"), idx.search("battery", mod = "othermod").map { it.doc.id })
        assertTrue(idx.search("nothing like this at all").isEmpty())
    }

    @Test
    fun findMentionsMatchesWholeWordsLongestFirst() {
        val names = Knowledge.nameList(listOf(box, panel, ingot, other))
        assertEquals(
            listOf("somemod:low_voltage_su", "somemod:solar_panel"),
            Knowledge.findMentions(names, "can you put the Battery Box next to the solar panel?").map { it.id },
        )
        assertTrue(Knowledge.findMentions(names, "batteryboxes everywhere").isEmpty())
        val wire = Card("somemod:wire", "somemod", "Wire")
        assertTrue(Knowledge.findMentions(Knowledge.nameList(listOf(wire)), "a wire please").isEmpty())
        assertEquals(listOf("othermod:battery"), Knowledge.findMentions(names, "a battery please").map { it.id })
    }

    @Test
    fun storedCardsKeepObservedFactsAcrossMerge() {
        val observed = box.copy(
            facts = box.facts + ("observed.screen" to "somemod:battery_menu, 2 slots"),
            confidence = "observed",
        )
        SkillStore.save("somemod", "1.0", listOf(observed), "research")
        val merged = SkillStore.merge(
            SkillStore.cards("somemod", "1.0").single(),
            box.copy(facts = mapOf("stack" to "64")),
        )
        assertEquals("somemod:battery_menu, 2 slots", merged.facts["observed.screen"])
        assertEquals("64", merged.facts["stack"])
        assertEquals("observed", merged.confidence)
        SkillStore.upsert("somemod", "1.0", panel, "quick")
        assertEquals(2, SkillStore.bundle("somemod", "1.0")!!.cards)
        assertEquals(1, SkillStore.bundle("somemod", "1.0")!!.researched)
        assertEquals(mapOf("somemod" to listOf("1.0")), SkillStore.stored())
    }
}
