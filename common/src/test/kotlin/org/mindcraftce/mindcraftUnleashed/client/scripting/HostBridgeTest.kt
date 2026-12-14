package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.graalvm.polyglot.Context
import org.graalvm.polyglot.PolyglotException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.scripting.hostfixture.Counter
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackManifest
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust

class HostBridgeTest {
    private val prefix = Counter::class.java.packageName + "."
    private val ctx: Context = ScriptSandbox.createContext().also {
        it.getBindings("js").putMember("host", HostBinding(listOf(prefix), "test"))
    }

    @AfterEach
    fun close() = ctx.close()

    private fun js(code: String) = ctx.eval("js", code)

    @Test
    fun constructsReads() {
        assertEquals(7, js("""var c = host.construct("${prefix}Counter", 5); c.call("add", 2); c.get("value")""").asInt())
        assertEquals("hidden", js("""c.get("secret")""").asString())
        assertEquals(12, js("""c.call("sum", 1, 2, 9)""").asInt())
        assertEquals("a,b", js("""c.call("names").items().join(",")""").asString())
        assertEquals("Counter(7)", js("""c.str()""").asString())
        assertEquals("SECONDS", js("""c.call("unit", "seconds")""").asString())
        assertEquals("none", js("""c.call("unit", null)""").asString())
        assertTrue(js("""c.call("child").call("add", 1); c.call("child").get("value") === 1""").asBoolean())
    }

    @Test
    fun testRejectsMembersOutsideApprovedPrefixes() {
        js("""var c = host.construct("${prefix}Counter", 1)""")
        for (code in listOf(
            """host.construct("java.io.File", "/tmp")""",
            """c.call("getClass")""",
            """c.call("hashCode")""",
            """c.call("file").call("delete")""",
            """c.call("file").get("path")""",
        )) {
            val e = assertThrows<PolyglotException>(code) { js(code) }
            assertTrue(e.message!!.contains("may not use"), "$code: ${e.message}")
        }
        assertTrue(js("""c.call("file").type() === "java.io.File"""").asBoolean())
    }

    @Test
    fun noReflectionObjectReachesScript() {
        js("""var c = host.construct("${prefix}Counter", 1)""")
        assertEquals("undefined", js("""typeof c.target""").asString())
        assertThrows<PolyglotException> { js("""c.call("getClass").call("getName")""") }
    }

    @Test
    fun screenAndMenuAreNullWithoutGame() {
        assertTrue(js("host.screen()").isNull)
        assertTrue(js("host.menu()").isNull)
    }
}

class PackTrustTest {
    @TempDir lateinit var dir: Path

    @Test
    fun testRejectsGameJVM() {
        assertNull(PackTrust.invalidReason("com.example.mod."))
        for (p in listOf("java.", "net.minecraft.", "net.", "org.mindcraftce.mindcraftUnleashed.", "com.example", "Com.Example.")) {
            assertNotNull(PackTrust.invalidReason(p), p)
        }
    }

    @Test
    fun testJavaAccessRequiresMatchingContentHashApproval() {
        val js = dir.resolve("main.js").also { it.writeText("pack.registerTool({name:'t'}, () => 1)") }
        val manifest = dir.resolve("pack.json").also { it.writeText("""{"javaAccess":["com.example.mod."]}""") }
        val hash = PackTrust.hash(manifest, listOf(js))
        val req = listOf("com.example.mod.")
        assertEquals(emptyList<String>(), PackTrust.decide(req, null, hash).granted)
        assertEquals(req, PackTrust.decide(req, PackApproval(hash, req), hash).granted)
        js.writeText("pack.registerTool({name:'t'}, () => 2)")
        val changed = PackTrust.hash(manifest, listOf(js))
        val d = PackTrust.decide(req, PackApproval(hash, req), changed)
        assertEquals(emptyList<String>(), d.granted)
        assertTrue(d.note!!.contains("changed"))
        assertEquals(emptyList<String>(), PackTrust.decide(listOf("java.lang."), PackApproval(hash, listOf("java.lang.")), hash).granted)
    }

    @Test
    fun testPersistsApprovals() {
        PackTrust.write(dir, mapOf("mod" to PackApproval("abc", listOf("com.example."))))
        assertEquals(listOf("com.example."), PackTrust.read(dir)["mod"]!!.javaAccess)
        val p = dir.resolve("p").also { it.createDirectories() }
        p.resolve("pack.json").writeText("""{"javaAccess":["com.example."],"defaultTools":true,"other":1}""")
        val m = PackManifest.read(p).getOrThrow()
        assertTrue(m.defaultTools)
        assertEquals(PackManifest(), PackManifest.read(dir.resolve("none")).getOrThrow())
    }
}
