package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackScriptResult
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTestSpec
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText

class AfterUpdateTest {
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

    private fun Path.put(rel: String, text: String): Path {
        val path = resolve(rel)
        path.parent.createDirectories()
        path.writeText(text)
        return path
    }

    private fun seedLayer() {
        val stage = PackLayers.stage("m")
        stage.put("tools/grid.js", "grid")
        stage.put("tests/grid.js", "gridTest")
        stage.put("tools/press.js", "press")
        stage.put("tests/press.js", "pressTest")
        stage.put("knowledge/system-Grid.md", "# Grid")
        PackLayers.promote("m", stage, "round 1", by = DeepLayout.BY, modVersion = "1.0")
        Coverage.update("m", "1.0", listOf(
            CoverageEntry("system:m.Grid", "system", "x", state = CoverageEntry.COVERED, by = "knowledge/system-Grid.md"),
            CoverageEntry("block:m:cable", "block", "y", listOf("m.Grid"), CoverageEntry.COVERED, by = "tools/grid.js"),
            CoverageEntry("block:m:press", "block", "z", state = CoverageEntry.COVERED, by = "tools/press.js"),
        ))
    }

    private fun tool(name: String, file: String) = PackToolSpec(name, "", emptyList(), file = file)

    @Test
    fun failingTestDisablesToolAndReopensCoverage() = runBlocking {
        seedLayer()
        assertNull(AfterUpdate.due("m", "1.0"))
        assertEquals("1.0", AfterUpdate.due("m", "2.0"))
        val r = AfterUpdate.run("m", "2.0") { _, sources ->
            assertEquals(setOf("tests/grid.js", "tests/press.js", "tools/grid.js", "tools/press.js"), sources.keys)
            PackScriptResult(tools = listOf(tool("gridRead", "tools/grid.js"), tool("pressRun", "tools/press.js"))) to listOf(
                PackTestSpec("gridRead", file = "tests/grid.js") to ToolResult.failed("no method getGridNode", "ERROR"),
                PackTestSpec("pressRun", file = "tests/press.js") to ToolResult.ok("pressed"),
            )
        }!!
        assertEquals(listOf("tests/grid.js", "tools/grid.js"), r.off)
        assertEquals(2, r.tests)
        assertEquals(1, r.passed)
        assertTrue(r.failures.single().startsWith("gridRead: no method getGridNode"))

        val live = PackLayers.live("m")
        assertFalse(live.resolve("tools/grid.js").exists())
        assertTrue(live.resolve("tools/press.js").exists())
        assertEquals("remove", PackLayers.changelog("m").last().kind)

        Coverage.update("m", "2.0", emptyList())
        val fresh = listOf(
            CoverageEntry("system:m.Grid", "system", "x"),
            CoverageEntry("block:m:cable", "block", "y", listOf("m.Grid")),
            CoverageEntry("block:m:press", "block", "z"),
        )
        val list = Coverage.update("m", "2.0", Coverage.merge(Coverage.read("m", "1.0").entries, fresh))
        assertEquals(3, list.count(CoverageEntry.COVERED))
        assertEquals(1, AfterUpdate.reopen("m", "2.0", r))
        val after = Coverage.read("m", "2.0").entries.associateBy { it.id }
        assertEquals(CoverageEntry.PENDING, after.getValue("block:m:cable").state)
        assertEquals(CoverageEntry.COVERED, after.getValue("block:m:press").state)
        assertEquals(1, AfterUpdate.read("m", "2.0")!!.reopened)
        assertNull(AfterUpdate.due("m", "2.0"))
    }

    @Test
    fun unloadableFileIsDisabled() {
        val loaded = PackScriptResult(errors = listOf("tools/old.js: TypeError: host.call is not a function"))
        assertEquals(listOf("tools/old.js"), AfterUpdate.offFiles(loaded, emptyList(), setOf("tools/old.js", "tools/new.js")))
    }
}
