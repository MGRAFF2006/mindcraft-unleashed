package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Card
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap

class CoverageTest {
    private val cards = listOf(
        Card(
            "m:press",
            "m",
            "Press",
            kind = "block",
            facts = mapOf(
                "observed.screen" to "Menu m:press \"Press\", 2 slots: 0 Slot, 1 OutputSlot",
                "observed.blockEntity" to "m:press",
            ),
        ),
        Card(
            "m:cable",
            "m",
            "Cable",
            kind = "block",
            facts = mapOf("observed.blockEntity" to "m:cable", "blockActions" to "right-click"),
        ),
        Card("m:stone_bricks", "m", "Stone bricks", kind = "block", facts = mapOf("observed.placed" to "yes")),
        Card(
            "m:wand",
            "m",
            "Wand",
            facts = mapOf("observed.use" to "opens menu m:wand", "observed.useOn" to "on stone: nothing visible happens"),
        ),
        Card(
            "m:cell",
            "m",
            "Cell",
            facts = mapOf(
                "observed.use" to "nothing visible happens",
                "observed.useOn" to "on stone: nothing visible happens",
                "actions" to "right-click in the air",
            ),
        ),
        Card(
            "m:dust",
            "m",
            "Dust",
            facts = mapOf("observed.use" to "nothing visible happens", "observed.useOn" to "on stone: nothing visible happens"),
        ),
    )
    private val map = ModMap(
        "m",
        "1.0",
        10,
        blocks = listOf(
            ModMap.Thing("m:press", "m.PressBlock", "m:press", "m.PressBE"),
            ModMap.Thing("m:cable", "m.CableBlock", "m:cable", "m.CableBE"),
        ),
        systems = listOf(
            ModMap.SystemGroup("m.api.GridHost", "interface", listOf("be:m:cable", "be:m:press", "m:wand")),
            ModMap.SystemGroup("m.api.AnItem", "abstract class", listOf("m:wand", "m:cell", "m:dust", "m:x", "m:y")),
        ),
    )

    private val entries = Coverage.entries(cards, map, mapOf("m:pressing" to 12))

    @Test
    fun entriesOrderedBySystemAndKind() {
        assertEquals(
            listOf("system:m.api.GridHost", "system:m.api.AnItem", "block:m:cable", "item:m:cell", "block:m:press", "item:m:wand", "recipeType:m:pressing"),
            entries.map { it.id },
        )
        assertEquals(listOf("m.api.GridHost", "m.api.AnItem"), entries.first { it.id == "item:m:wand" }.systems)
        val byId = entries.associateBy { it.id }
        assertEquals("opens menu m:press; block entity m:press", byId.getValue("block:m:press").why)
        assertEquals(listOf("m.api.GridHost"), byId.getValue("block:m:press").systems)
        assertEquals("code: right-click in the air (showed nothing alone)", byId.getValue("item:m:cell").why)
        assertEquals("use: opens menu m:wand", byId.getValue("item:m:wand").why)
        assertTrue(entries.all { it.state == CoverageEntry.PENDING })
    }

    @Test
    fun selectBySystemAndPreserveStateAcrossMerge() {
        assertEquals(
            setOf("system:m.api.GridHost", "block:m:cable", "block:m:press", "item:m:wand"),
            Coverage.select(entries, "system:m.api.GridHost"),
        )
        assertEquals(
            setOf("system:m.api.AnItem", "item:m:wand", "item:m:cell"),
            Coverage.select(entries, "system:m.api.AnItem"),
        )
        assertEquals(setOf("item:m:cell"), Coverage.select(entries, "item:m:c*"))

        val marked = entries.map {
            if (it.id == "block:m:press") it.copy(state = CoverageEntry.COVERED, by = "tools/press.js") else it
        }
        val again = Coverage.merge(marked, Coverage.entries(cards, map, mapOf("m:pressing" to 12)))
        assertEquals("tools/press.js", again.first { it.id == "block:m:press" }.by)

        val changed = cards.map {
            if (it.id == "m:press") it.copy(facts = it.facts + ("observed.screen" to "none (right-click opens no menu)")) else it
        }
        val reopened = Coverage.merge(marked, Coverage.entries(changed, map, emptyMap())).first { it.id == "block:m:press" }
        assertEquals(CoverageEntry.PENDING, reopened.state)
        assertTrue(reopened.evidence.single().startsWith("changed: "), reopened.evidence.toString())
    }

    @Test
    fun crossEntriesForSharedApisAndRecipeRefs() {
        val power = Coverage.Other(
            "power",
            setOf("energy (NeoForge)", "capability registration (NeoForge)"),
            listOf("""{"result":{"id":"power:cell"},"ingredients":["m:plate","#m:gears"]}"""),
        )
        val deco = Coverage.Other("deco", emptySet(), listOf("""{"result":{"id":"deco:lamp"}}"""))
        val cross = Coverage.crossEntries(
            "m",
            setOf("energy (NeoForge)", "item handler (NeoForge)"),
            listOf("""{"type":"m:pressing","ingredient":"power:coil","result":{"id":"m:motor"}}"""),
            listOf(power, deco),
        )
        assertEquals(listOf("cross:power:energy", "cross:power:recipes"), cross.map { it.id })
        assertEquals("m and power both use energy (NeoForge): energy can pass between their blocks", cross[0].why)
        assertEquals("m's recipes use power's power:coil; power's recipes use m's m:gears, m:plate", cross[1].why)
        assertEquals(listOf("m:gears", "m:plate"), Coverage.refs(power.recipes, "m"))
        assertEquals("knowledge/cross-power.md", DeepLayout.crossPage("power"))

        val list = CoverageList("m", "1.0", entries.map { it.copy(state = CoverageEntry.NOT_NEEDED, by = "x") } + cross)
        assertEquals("working with other mods", DeepRun.nextGroup(list)!!.label)
    }

    @Test
    fun markFromPacksAndSummarizePending() {
        val list = Coverage.markFromPacks(
            entries,
            listOf(Triple("machines/press.json", listOf("m:press"), listOf("m:pressing"))),
            emptySet(),
        )
        assertEquals("machines/press.json", list.first { it.id == "block:m:press" }.by)
        assertEquals(CoverageEntry.COVERED, list.first { it.id == "recipeType:m:pressing" }.state)
        val s = CoverageList("m", "1.0", list).summary()
        assertTrue(s.startsWith("Coverage of m 1.0: 7 entries: 5 pending, 2 covered, 0 not needed, 0 parked"), s)
        assertTrue(s.contains("Pending blocks (1): GridHost: m:cable"), s)
        assertTrue(s.contains("Pending items (2): AnItem: m:cell; GridHost: m:wand"), s)
    }
}
