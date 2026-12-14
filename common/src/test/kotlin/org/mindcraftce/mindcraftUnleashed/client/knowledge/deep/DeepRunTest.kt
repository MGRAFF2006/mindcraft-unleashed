package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class DeepRunTest {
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

    private fun e(id: String, systems: List<String> = emptyList(), state: String = CoverageEntry.PENDING) =
        CoverageEntry(id, id.substringBefore(':'), "x", systems, state, by = if (state == CoverageEntry.PENDING) null else "f")

    private val list = CoverageList("m", "1.0", listOf(
        e("system:m.Base"),
        e("system:m.Menu"),
        e("item:m:a", listOf("m.Menu", "m.Base")),
        e("item:m:b", listOf("m.Menu", "m.Base")),
        e("item:m:c", listOf("m.Base")),
        e("block:m:d", listOf("m.Base")),
        e("block:m:e", listOf("m.Base")),
        e("block:m:loose"),
        e("recipeType:m:press"),
    ))

    @Test
    fun nextGroupOrdersSpecificToBroadThenLoose() {
        val first = DeepRun.nextGroup(list)!!
        assertEquals("system Menu (m.Menu)", first.label)
        assertEquals(listOf("system:m.Menu", "item:m:a", "item:m:b"), first.entries.map { it.id })

        val menuDone = list.copy(
            entries = list.entries.map {
                if (it.id in setOf("system:m.Menu", "item:m:a", "item:m:b")) {
                    it.copy(state = CoverageEntry.COVERED, by = "f")
                } else {
                    it
                }
            },
        )
        assertEquals(listOf("system:m.Base", "item:m:c", "block:m:d", "block:m:e"), DeepRun.nextGroup(menuDone)!!.entries.map { it.id })

        val systemsDone = menuDone.copy(
            entries = menuDone.entries.map {
                if (it.systems.isNotEmpty() || it.kind == "system") {
                    it.copy(state = CoverageEntry.NOT_NEEDED, by = "f")
                } else {
                    it
                }
            },
        )
        assertEquals("blocks of no system", DeepRun.nextGroup(systemsDone)!!.label)
        assertEquals(2, DeepRun.nextGroup(list, max = 2)!!.entries.size)
        val allDone = list.copy(entries = list.entries.map { it.copy(state = CoverageEntry.NOT_NEEDED, by = "f") })
        assertNull(DeepRun.nextGroup(allDone))
    }

    @Test
    fun groupMarkPreservesEntryDecisions() {
        Coverage.update("m", "1.0", list.entries)
        Coverage.mark("m", "1.0", "item:m:a", CoverageEntry.NOT_NEEDED, "decoration")
        val ids = Coverage.mark("m", "1.0", "system:m.Menu", CoverageEntry.COVERED, "tools/menu.js")
        assertEquals(setOf("system:m.Menu", "item:m:b"), ids)
        val after = Coverage.read("m", "1.0").entries.associateBy { it.id }
        assertEquals(CoverageEntry.NOT_NEEDED, after.getValue("item:m:a").state)
        assertEquals(setOf("item:m:a"), Coverage.mark("m", "1.0", "item:m:a", CoverageEntry.COVERED, "tools/menu.js"))
    }

    @Test
    fun requestsQueueAndStopActiveRun() {
        dir.resolve("deep-requests.json").writeText("""{"requests":[{"mod":"m","at":5},{"mod":"gone","at":6}]}""")
        val queued = DeepRun.pickUp({ if (it == "m") "1.0" else null }, budgetUsd = 1.0, now = 9)
        assertEquals(listOf("m"), queued)
        val st = DeepRun.read("m", "1.0")
        assertEquals(DeepState.QUEUED, st.phase)
        assertEquals(5, st.requestedAt)
        assertEquals(1.0, st.budgetUsd)
        assertTrue(dir.resolve("deep-requests.json").readText().contains("gone"))
        assertTrue(!dir.resolve("deep-requests.json").readText().contains("\"m\""))

        dir.resolve("deep-requests.json").writeText("""{"requests":[{"mod":"m","at":7}]}""")
        assertEquals(emptyList<String>(), DeepRun.pickUp({ "1.0" }, 1.0))
        dir.resolve("deep-requests.json").writeText("""{"requests":[{"mod":"m","stop":true}]}""")
        DeepRun.pickUp({ "1.0" }, 1.0)
        assertTrue(DeepRun.read("m", "1.0").stop)

        DeepRun.log("m", "1.0", "round 1: system Menu", now = 11)
        assertEquals("round 1: system Menu", DeepRun.read("m", "1.0").log.single().text)
    }
}
