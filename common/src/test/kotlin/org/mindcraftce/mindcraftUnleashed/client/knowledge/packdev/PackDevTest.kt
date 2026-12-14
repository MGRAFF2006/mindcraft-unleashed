package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.scripting.GraalPacks
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import sun.misc.Unsafe
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PackDevTest {
    @TempDir
    lateinit var dir: Path

    @BeforeEach
    fun setUp() {
        Library.overrideRoot = dir.resolve("library")
    }

    @AfterEach
    fun tearDown() {
        Library.overrideRoot = null
        GraalPacks.unloadAll()
    }

    private fun Path.put(rel: String, text: String): Path {
        val target = resolve(rel)
        target.parent.createDirectories()
        target.writeText(text)
        return target
    }

    private fun check(stage: Path, taken: Set<String> = emptySet()) = StagingCheck(
        "somemod",
        stage,
        load = { pack, sources ->
            GraalPacks.load({ error("no agent") }, pack, sources).also { GraalPacks.unload(pack.owner) }
        },
        toolTaken = { it in taken },
        index = { null },
    ).let { runBlocking { it.run() } }

    @Test
    fun cleanDraftPasses() {
        val stage = PackLayers.stage("somemod")
        stage.put("tools/meter.js", """pack.registerTool({ name: "meterRead", action: false }, () => "42 FE");""")
        stage.put("knowledge/overview.md", "# somemod")
        stage.put("machines/press.json", """{ "blocks": ["somemod:press"], "inputSlots": [0], "outputSlots": [1], "recipeTypes": ["somemod:pressing"] }""")
        val r = check(stage)
        assertTrue(r.ok, r.text())
        assertTrue(r.summary.any { it == "Registers: tool meterRead" }, r.text())
        assertTrue(r.summary.any { it.startsWith("Changes: added knowledge/overview.md") }, r.text())
    }

    @Test
    fun invalidLayoutSyntaxClashes() {
        val stage = PackLayers.stage("somemod")
        stage.put("loose.js", "")
        stage.put("tools/deep/x.js", "")
        stage.put("tools/two.js", """pack.registerTool({ name: "a" }, () => 1); pack.registerTool({ name: "b" }, () => 2);""")
        stage.put("tools/clash.js", """pack.registerTool({ name: "mine" }, () => 1);""")
        stage.put("tools/broken.js", "pack.registerTool({ name: ")
        stage.put("pack.json", """{ "javaAccess": ["net.minecraft."] }""")
        val r = check(stage, taken = setOf("mine"))
        assertFalse(r.ok)
        val text = r.text()
        listOf(
            "loose.js: put files in",
            "tools/deep/x.js: no nested folders",
            "tools/two.js registers tool a, tool b",
            "tool mine already exists",
            "tools/broken.js",
            "would reach the game",
        ).forEach { assertTrue(it in text, "missing '$it' in:\n$text") }
    }

    @Test
    fun devSessionRestrictsPathsToDraft() = runBlocking {
        val stage = PackLayers.stage("somemod")
        val gap = Gaps.record("somemod", "toolFailed", "x", "Andy", "")
        var report = StagingCheck.Report(false, listOf("broken"), emptyList(), emptyList())
        val s = DevSession("somemod", gap, stage) { report }
        val files = s.tools.first { it.name == "packFiles" }
        val finish = s.tools.first { it.name == "finish" }
        assertEquals("'../escape.js' is outside the draft", files.execute(dummy(), mapOf("action" to "write", "path" to "../escape.js", "content" to "x")))
        assertEquals("'/etc/x' is outside the draft", files.execute(dummy(), mapOf("action" to "read", "path" to "/etc/x")))
        files.execute(dummy(), mapOf("action" to "write", "path" to "tools/a.js", "content" to "// a"))
        assertEquals("// a", stage.resolve("tools/a.js").readText())
        assertTrue(finish.execute(dummy(), mapOf("result" to "promote", "summary" to "s")).startsWith("packTest does not pass"))
        assertNull(s.outcome)
        report = StagingCheck.Report(true, emptyList(), emptyList(), listOf("Changes: added tools/a.js"))
        assertEquals("finished: promote", finish.execute(dummy(), mapOf("result" to "promote", "summary" to "s")))
        assertEquals(DevSession.Outcome.PROMOTE, s.outcome)
    }

    @Test
    fun repeatedlyFailingFileRolls() {
        val v1 = PackLayers.stage("somemod")
        v1.put("tools/meter.js", "// v1")
        PackLayers.promote("somemod", v1, "v1")
        val v2 = PackLayers.stage("somemod")
        v2.put("tools/meter.js", "// v2")
        PackLayers.promote("somemod", v2, "v2")
        repeat(4) { assertNull(PackHealth.record("somemod", "tools/meter.js", null, "Andy")) }
        assertNull(PackHealth.record("somemod", "tools/meter.js", "TypeError 1", "Andy"))
        assertNull(PackHealth.record("somemod", "tools/meter.js", "TypeError 2", "Andy"))
        val rb = PackHealth.record("somemod", "tools/meter.js", "TypeError 3", "Andy")
        assertEquals(3, rb?.version)
        assertEquals("// v1", PackLayers.live("somemod").resolve("tools/meter.js").readText())
        val gap = Gaps.all().single { it.kind == "regression" }
        assertEquals("file tools/meter.js", gap.subject)
        assertTrue(Inbox.open().any { it.kind == "rollback" && it.version == 3 })
    }

    @Test
    fun testSkipsRollbackWhenPreviousVersionHadComparable() {
        val bad = FileHealth(calls = 10, errors = 4, recent = List(10) { it < 4 })
        assertFalse(PackHealth.shouldRollBack(bad, previous = FileHealth(recent = List(10) { it < 5 })))
        assertTrue(PackHealth.shouldRollBack(bad, previous = null))
        assertFalse(PackHealth.shouldRollBack(FileHealth(recent = listOf(true, true)), previous = null))
    }

    @Test
    fun repeatedlyFailingNewFileIsRemoved() {
        val v1 = PackLayers.stage("somemod")
        v1.put("tools/fresh.js", "// new")
        PackLayers.promote("somemod", v1, "v1")
        repeat(3) { PackHealth.record("somemod", "tools/fresh.js", "boom", "Andy") }
        assertFalse(PackLayers.live("somemod").resolve("tools/fresh.js").exists())
        assertEquals("remove", PackLayers.changelog("somemod").last().kind)
    }

    @Test
    fun testGapClaimSucceedsForOnlyOneBot() {
        val g = Gaps.record("somemod", "toolFailed", "y", "Andy", "")
        val now = 123L
        val a = Gaps.update(g.id) { if (it.status == Gap.OPEN) it.copy(status = Gap.WORKING, claimedBy = "A", claimedAt = now) else it }
        val b = Gaps.update(g.id) { if (it.status == Gap.OPEN) it.copy(status = Gap.WORKING, claimedBy = "B", claimedAt = now) else it }
        assertEquals("A", a?.claimedBy)
        assertEquals("A", b?.claimedBy)
    }

    // uninitialized stub, draft tools shouldn't touch Agent
    private fun dummy(): Agent {
        val f = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        return (f.get(null) as Unsafe).allocateInstance(Agent::class.java) as Agent
    }
}
