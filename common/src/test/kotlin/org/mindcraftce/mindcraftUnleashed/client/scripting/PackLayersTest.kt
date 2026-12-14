package org.mindcraftce.mindcraftUnleashed.client.scripting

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
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust

class PackLayersTest {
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

    @Test
    fun promoteTracksVersionsHistoryDiff() {
        val draft = PackLayers.stage("somemod")
        draft.put("tools/meter.js", "line 1\nline 2\n")
        draft.put("pack.json", """{"javaAccess":["com.example.somemod."]}""")
        assertEquals(1, PackLayers.promote("somemod", draft, "first tool", gap = "g1"))
        PackLayers.live("somemod").put(ModPack.STORE_FILE, """{"k":1}""")

        val second = PackLayers.stage("somemod")
        assertTrue(second.resolve("tools/meter.js").exists())
        assertFalse(second.resolve(ModPack.STORE_FILE).exists())
        second.put("tools/meter.js", "line 1\nline two\n")
        assertEquals(2, PackLayers.promote("somemod", second, "fix"))

        val live = PackLayers.live("somemod")
        assertEquals("line 1\nline two\n", live.resolve("tools/meter.js").readText())
        assertEquals("""{"k":1}""", live.resolve(ModPack.STORE_FILE).readText())
        assertEquals(listOf(1, 2), PackLayers.changelog("somemod").map { it.version })
        assertEquals("g1", PackLayers.changelog("somemod")[0].gap)
        assertEquals(listOf(1), PackLayers.historyVersions("somemod"))
        val diff = PackLayers.historyDiff("somemod", 1)!!
        assertTrue(diff.contains("-line 2") && diff.contains("+line two"), diff)
        assertNull(PackLayers.promote("somemod", PackLayers.stage("somemod"), "nothing"))
    }

    @Test
    fun rollbackRestoresPreviousFile() {
        val v1 = PackLayers.stage("somemod")
        v1.put("tools/a.js", "a1")
        PackLayers.promote("somemod", v1, "a")
        val v2 = PackLayers.stage("somemod")
        v2.put("tools/a.js", "a2")
        v2.put("tools/b.js", "b1")
        PackLayers.promote("somemod", v2, "a2 and b")

        assertEquals(3, PackLayers.rollbackFile("somemod", "tools/a.js", "errors"))
        assertEquals("a1", PackLayers.live("somemod").resolve("tools/a.js").readText())
        assertEquals("b1", PackLayers.live("somemod").resolve("tools/b.js").readText())
        assertEquals(4, PackLayers.rollbackFile("somemod", "tools/b.js", "errors"))
        assertFalse(PackLayers.live("somemod").resolve("tools/b.js").exists())
        assertEquals(listOf("promote", "promote", "rollback", "remove"), PackLayers.changelog("somemod").map { it.kind })
    }

    @Test
    fun historyRetainsOnlyMostRecentVersions() {
        repeat(PackLayers.KEEP + 3) { n ->
            val d = PackLayers.stage("somemod")
            d.put("knowledge/overview.md", "v$n")
            PackLayers.promote("somemod", d, "v$n")
        }
        assertEquals(PackLayers.KEEP, PackLayers.historyVersions("somemod").size)
        assertEquals(PackLayers.KEEP + 3, PackLayers.version("somemod"))
    }

    @Test
    fun autoPackLayerLoadsSeparately() = runBlocking {
        val layer = PackLayers.live("somemod")
        layer.put("tools/greet.js", """pack.registerTool({ name: "autoGreet" }, () => "hi from " + pack.getId());""")
        layer.put("knowledge/overview.md", "# Overview")
        layer.put("tests/greet.js", "// staging only")
        val pack = PackDiscovery.discover(PackLayers.root(), auto = true) { it == "somemod" }.enabled.single()
        assertTrue(pack.auto)
        assertEquals("somemod+auto", pack.owner)
        assertEquals(listOf("tools/greet.js"), pack.scripts().map(pack::scriptName))
        assertEquals(1, pack.knowledgeFiles().size)

        val noAgent: () -> Agent = { error("no agent") }
        val human = ModPack("somemod", dir.resolve("mods/somemod").also { it.createDirectories() })
        GraalPacks.load(noAgent, human, mapOf("main.js" to """pack.registerTool({ name: "humanGreet" }, () => "human");"""))
        val r = GraalPacks.load(noAgent, pack, pack.scripts().associate { pack.scriptName(it) to it.readText() })
        assertEquals(emptyList<String>(), r.errors)
        assertEquals("hi from somemod", GraalPacks.callTool(noAgent, pack.owner, r.tools.single(), emptyMap()).text)
        assertEquals("human", GraalPacks.callTool(noAgent, "somemod", PackToolSpec("humanGreet", "", emptyList()), emptyMap()).text)
    }

    @Test
    fun autoLayerTrustMatchesByPackagePrefix() {
        val approval = PackApproval("", listOf("com.example.somemod."))
        val d = PackTrust.decideByPrefix(listOf("com.example.somemod.", "com.example.other.", "net.minecraft."), approval)
        assertEquals(listOf("com.example.somemod."), d.granted)
        assertTrue(d.note!!.contains("[com.example.other.] requested, waiting for approval"), d.note)
        assertTrue(d.note.contains("net.minecraft."), d.note)
        assertEquals(emptyList<String>(), PackTrust.decideByPrefix(listOf("com.example.somemod."), null).granted)
        PackTrust.writeAuto(mapOf("somemod" to approval))
        assertEquals(approval, PackTrust.readAuto()["somemod"])
    }

    @Test
    fun lineDiffIncludesSurroundingContextLines() {
        val d = PackLayers.lineDiff("f.js", listOf("a", "b", "c", "d", "e", "f", "g"), listOf("a", "b", "c", "X", "e", "f", "g"))
        assertEquals("--- a/f.js\n+++ b/f.js\n@@\n b\n c\n-d\n+X\n e\n f", d)
    }
}
