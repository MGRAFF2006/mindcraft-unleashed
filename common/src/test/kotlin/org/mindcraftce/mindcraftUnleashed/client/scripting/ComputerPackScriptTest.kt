package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.graalvm.polyglot.Context
import org.graalvm.polyglot.proxy.ProxyArray
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.File

class ComputerPackScriptTest {
    private val ctx: Context = ScriptSandbox.createContext().also {
        it.eval("js", File("../examples/packs/computercraft/computer.js").readText())
    }

    @AfterEach
    fun close() = ctx.close()

    private fun call(fn: String, vararg args: Any?) = ctx.getBindings("js").getMember(fn).execute(*args)

    private fun unLua(lit: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 1
        while (i < lit.length - 1) {
            val c = lit[i]
            if (c != '\\') {
                out.write(c.code)
                i++
                continue
            }
            val n = lit[i + 1]
            if (n.isDigit()) {
                out.write(lit.substring(i + 1, i + 4).toInt())
                i += 4
            } else {
                val byte = when (n) {
                    'n' -> 10
                    'r' -> 13
                    't' -> 9
                    else -> n.code
                }
                out.write(byte)
                i += 2
            }
        }
        return out.toByteArray()
    }

    @Test
    fun luaStringEncodesPrintableASCII() {
        val src = "print(\"a\\\\b\")\n\tx = 'é' -- ✓ 😀\r\u0001"
        val lit = call("luaString", src).asString()
        assertTrue(lit.all { it.code in 32..126 }, lit)
        assertEquals(src, String(unLua(lit), Charsets.UTF_8))
    }

    @Test
    fun writeFileLinesChunksReassembleOriginalFile() {
        val code = (1..60).joinToString("\n") { "local v$it = \"line $it with \\\"quotes\\\" and ü\" -- $it" } + "\n"
        val lines = call("writeFileLines", "farm.lua", code, 120)
        val n = lines.arraySize.toInt()
        assertTrue(lines.getArrayElement(0).asString().startsWith("__mcf=fs.open(\"farm.lua\",\"w\")"))
        assertTrue(lines.getArrayElement((n - 1).toLong()).asString().contains("#mcw"))
        val bytes = ByteArrayOutputStream()
        for (i in 1 until n - 1) {
            val w = lines.getArrayElement(i.toLong()).asString()
            assertTrue(w.startsWith("__mcf.write(") && w.endsWith(")") && w.all { it.code in 32..126 }, w)
            val lit = w.removePrefix("__mcf.write(").removeSuffix(")")
            assertTrue(lit.length <= 120)
            bytes.write(unLua(lit))
        }
        assertEquals(code, String(bytes.toByteArray(), Charsets.UTF_8))
        assertEquals(code.toByteArray(Charsets.UTF_8).size, call("byteSize", code).asInt())
        assertEquals(1234, call("wroteSize", "x\n#mcw 1234\nlua>").asInt())
    }

    private fun out(before: List<String>, cy: Int, after: List<String>): List<String> {
        val toJs = ctx.eval("js", "(a) => Array.from(a)")
        val r = call("newOutput", toJs.execute(ProxyArray.fromList(before)), cy, toJs.execute(ProxyArray.fromList(after)))
        return (0 until r.arraySize).map { r.getArrayElement(it).asString() }
    }

    @Test
    fun newOutputHandlesScrollingEdits() {
        assertEquals(listOf("rom  startup.lua", ">"), out(listOf("CraftOS 1.9", "> ls", "", ""), 1, listOf("CraftOS 1.9", "> ls", "rom  startup.lua", ">")))
        assertEquals(listOf("1", "2"), out(listOf("a", "b", "c", "d", "e", "> count"), 5, listOf("c", "d", "e", "> count", "1", "2")))
        assertEquals(listOf("Usage: edit <path>", ">"), out(listOf("CraftOS 1.9", "> edit", "", ""), 1, listOf("CraftOS 1.9", "> ed", "Usage: edit <path>", ">")))
        assertEquals(listOf("Farming", "harvested 4"), out(listOf("x", "> farm", ""), 1, listOf("Farming", "harvested 4", "")))
        assertEquals(listOf(">"), out(listOf("CraftOS 1.9", "", "", "> clear"), 3, listOf(">", "", "", "")))
        assertEquals("shell", call("promptOf", "> ").asString())
        assertEquals("lua", call("promptOf", "lua> ").asString())
        assertTrue(call("promptOf", "> ls").isNull)
    }

    @Test
    fun testTemplateCodeProducesPrintableASCIIWithoutIndentation() {
        for (name in listOf("farm", "farmstatus")) {
            val code = call("templateCode", name).asString()
            assertTrue(code.all { it == '\n' || it.code in 32..126 }, name)
            val lines = code.trimEnd().lines()
            assertTrue(lines.first().startsWith("-- $name"), lines.first())
            assertTrue(lines.none { it.startsWith(" ") }, name)
            assertTrue(lines.dropWhile { it.startsWith("--") }.none { it.trimStart().startsWith("--") }, name)
        }
        val farm = call("templateCode", "farm").asString()
        listOf("turtle.inspectDown()", "turtle.digDown()", "turtle.placeDown()", "turtle.refuel()", "turtle.equipLeft()", "farm.state")
            .forEach { assertTrue(farm.contains(it), it) }
        assertTrue(call("templateCode", "nope").isNull)
    }
}
