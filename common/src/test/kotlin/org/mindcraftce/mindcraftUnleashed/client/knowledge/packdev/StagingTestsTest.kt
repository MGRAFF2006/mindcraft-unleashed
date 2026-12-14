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
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchState
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchStatus
import org.mindcraftce.mindcraftUnleashed.client.scripting.GraalPacks
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackScriptResult
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTestSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

class StagingTestsTest {
    @TempDir
    lateinit var dir: Path

    @BeforeEach
    fun setUp() {
        Library.overrideRoot = dir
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

    private fun draft(): Path = PackLayers.stage("somemod").also { s ->
        s.put("tools/meter.js", """pack.registerTool({ name: "meterRead", action: false }, (a) => "reading at " + a.x);""")
        s.put("tests/meterRead.js", """
            pack.registerTest({ name: "meterRead", setup: ["setblock ~2 ~ ~ somemod:meter"] }, (area) => tools ? "x=" + area.x : false);
            pack.registerTest({ name: "meterBroken" }, (area) => ({ status: "failed", text: "no reading" }));
        """.trimIndent())
    }

    private fun inWorld(): suspend (ModPack, Map<String, String>) -> Pair<PackScriptResult, List<Pair<PackTestSpec, ToolResult>>> =
        { pack, sources ->
            val r = GraalPacks.load({ error("no agent") }, pack, sources)
            try {
                r to r.tests.mapIndexed { i, t ->
                    t to GraalPacks.callTest({ error("no agent") }, pack.owner, t, mapOf("x" to 4000 + i * 32, "y" to -60, "z" to 4000))
                }
            } finally {
                GraalPacks.unload(pack.owner)
            }
        }

    @Test
    fun stagingPackLoadsTests() {
        val d = draft()
        assertEquals(listOf("tests/meterRead.js", "tools/meter.js"), ModPack("somemod", d, auto = true, staging = true).let { p -> p.scripts().map(p::scriptName).sorted() })
        assertEquals(listOf("tools/meter.js"), ModPack("somemod", d, auto = true).let { p -> p.scripts().map(p::scriptName) })
    }

    @Test
    fun testTestsRegisterWithSourceFile() = runBlocking {
        val pack = ModPack("somemod", draft(), auto = true, staging = true)
        val r = GraalPacks.load({ error("no agent") }, pack, pack.scripts().associate { pack.scriptName(it) to it.readText() })
        assertEquals(listOf("meterRead" to "tests/meterRead.js", "meterBroken" to "tests/meterRead.js"), r.tests.map { it.name to it.file })
        assertEquals(listOf("setblock ~2 ~ ~ somemod:meter"), r.tests[0].setup)
        val ok = GraalPacks.callTest({ error("no agent") }, pack.owner, r.tests[0], mapOf("x" to 7, "y" to 0, "z" to 0))
        assertEquals(ToolStatus.OK, ok.status, ok.text)
        assertEquals("x=7", ok.text)
    }

    @Test
    fun testCanCallDraftToolDirectly() = runBlocking {
        val d = draft()
        d.put("tests/own.js", """
            pack.registerTest({ name: "ownTool" }, (area) => {
              const a = tools.meterRead({ x: area.x }), b = tools.run("meterRead", { x: 1 });
              return a.ok && b.ok && tools.nope === undefined ? a.text + " / " + b.text : false;
            });
        """.trimIndent())
        val pack = ModPack("somemod", d, auto = true, staging = true)
        val r = GraalPacks.load({ error("no agent") }, pack, pack.scripts().associate { pack.scriptName(it) to it.readText() })
        val res = GraalPacks.callTest({ error("no agent") }, pack.owner, r.tests.first { it.name == "ownTool" }, mapOf("x" to 7, "y" to 0, "z" to 0))
        assertEquals("reading at 7 / reading at 1", res.text)
    }

    @Test
    fun failingTestBlocksPromotionInResearchWorld() = runBlocking {
        val report = StagingCheck("somemod", draft(), load = { _, _ -> error("not used when tests run") }, toolTaken = { false }, index = { null },
            runTests = inWorld()).run()
        assertFalse(report.ok)
        assertTrue(report.errors.any { it.startsWith("test meterBroken (tests/meterRead.js) failed in the research world: no reading") }, report.text())
        assertTrue(report.summary.any { it == "Test meterRead passed: x=4000" }, report.text())
    }

    @Test
    fun reportsUnrunTestsAsWarning() = runBlocking {
        val report = StagingCheck("somemod", draft(), load = { pack, sources -> GraalPacks.load({ error("no agent") }, pack, sources).also { GraalPacks.unload(pack.owner) } },
            toolTaken = { false }, index = { null }).run()
        assertTrue(report.ok, report.text())
        assertTrue(report.warnings.any { it.startsWith("2 test(s) not run") }, report.text())
    }

    @Test
    fun testResearchBotStatusExpiresWhenStale() {
        val now = 10_000_000L
        ResearchStatus.write(ResearchState("research", now - 60_000, inWorld = true))
        assertEquals("research", ResearchStatus.active(now)?.bot)
        assertNull(ResearchStatus.active(now + ResearchStatus.FRESH_MS))
        ResearchStatus.write(ResearchState("research", now, inWorld = false))
        assertNull(ResearchStatus.active(now))
    }
}
