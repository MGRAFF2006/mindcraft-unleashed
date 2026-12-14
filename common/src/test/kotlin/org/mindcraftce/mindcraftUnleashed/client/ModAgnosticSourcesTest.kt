package org.mindcraftce.mindcraftUnleashed.client

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ModAgnosticSourcesTest {
    private val roots = listOf("src/main", "../core/src/main", "../fabric/src/main", "../neoforge/src/main").map(::File)

    private val allowedNamespaces = setOf(
        "minecraft", "c", "neoforge", "fabric", "forge", "mindcraft_unleashed", "mindcraft-unleashed", "mindcraftunleashed",
        "baritone", "kotlinforforge", "java", "kotlin",
    )
    private val allowedPackageRoots = listOf(
        "java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "net.minecraft.", "com.mojang.", "net.neoforged.",
        "net.fabricmc.", "org.mindcraftce.", "baritone.", "org.graalvm.", "org.slf4j.", "org.lwjgl.", "com.google.",
        "io.netty.", "it.unimi.", "org.apache.", "thedarkcolour.", "com.sun.", "org.objectweb.", "org.jetbrains.", "org.junit.",
    )
    private val knownMods = listOf(
        "ae2", "appeng", "appliedenergistics2", "computercraft", "dan200", "cc_tweaked", "guideme",
        "mekanism", "farmersdelight", "refinedstorage", "botania", "immersiveengineering", "thermal", "jei", "emi", "jade",
    )

    private val knownNamespaces = knownMods + "create"
    private val quotedNamespace = Regex("""["']([a-z][a-z0-9_]*):?["']""")
    private val namespacedId = Regex("""(?<![\w.$/:-])([a-z][a-z0-9_.-]*):([a-z][a-z0-9_/.-]*)""")
    private val qualifiedName = Regex("""(?<![\w.])([a-z][a-z0-9_]*\.)+[a-zA-Z_][\w$]*""")
    private val knownModWord = Regex("""(?<![\w.-])(${knownMods.joinToString("|")})(?![\w-])""")
    private val stringLiteral = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"")

    private fun withoutComments(text: String): List<String> {
        val noBlocks = Regex("""/\*[\s\S]*?\*/""").replace(text) { m ->
            "\n".repeat(m.value.count { it == '\n' })
        }
        return noBlocks.lines().map { line ->
            var inString = false
            var i = 0
            var cut = line.length
            while (i < line.length - 1) {
                val c = line[i]
                if (c == '\\' && inString) {
                    i += 2
                    continue
                }
                if (c == '"') inString = !inString
                if (!inString && c == '/' && line[i + 1] == '/') {
                    cut = i
                    break
                }
                i++
            }
            line.substring(0, cut)
        }
    }

    private val wholeId = Regex("\"([a-z][a-z0-9_.-]*):[a-z][a-z0-9_/.-]*\"")

    private fun offenders(text: String): List<String> {
        val found = mutableListOf<String>()
        wholeId.matchEntire(text)?.let {
            if (it.groupValues[1] !in allowedNamespaces) {
                found += text.trim('"')
            }
        }
        for (m in namespacedId.findAll(text)) {
            if (m.groupValues[1] in knownNamespaces && m.value != text.trim('"')) {
                found += m.value
            }
        }
        for (m in qualifiedName.findAll(text)) {
            val v = m.value
            val isAllowed = allowedPackageRoots.any { v.startsWith(it) }
            val matchesMod = knownMods.any { v.startsWith("$it.") || v.contains(".$it.") }
            if (v.count { it == '.' } >= 2 && !isAllowed && matchesMod) {
                found += v
            }
        }
        for (m in knownModWord.findAll(text)) {
            found += m.value
        }
        for (m in quotedNamespace.findAll(text)) {
            if (m.groupValues[1] in knownNamespaces) {
                found += m.value
            }
        }
        return found
    }

    private fun scan(): List<String> = roots.filter { it.isDirectory }.flatMap { root ->
        root.walkTopDown().filter { it.isFile }.flatMap { f ->
            when (f.extension) {
                "kt", "java" -> withoutComments(f.readText()).flatMapIndexed { i, line ->
                    stringLiteral.findAll(line)
                        .flatMap { offenders(it.value) }
                        .map { "${f.path}:${i + 1}: $it" }
                        .toList()
                }
                "txt", "json", "toml", "md", "html", "js", "mcmeta", "properties", "cfg" ->
                    f.readLines().flatMapIndexed { i, line ->
                        offenders(line).map { "${f.path}:${i + 1}: $it" }
                    }
                else -> emptyList()
            }
        }.toList()
    }

    @Test
    fun coreHasNoThirdPartyModRefs() {
        assertTrue(File("src/main").isDirectory, "run from the common project dir")
        val found = scan()
        assertTrue(found.isEmpty(), "mod-specific ids or packages in the core (move them into a pack):\n" + found.joinToString("\n"))
    }

    @Test
    fun scanCatchesCodeRefsNotComments() {
        val code = """
            // a comment naming ae2:controller and dan200.computercraft.Foo is fine
            /* so is computercraft:turtle_normal */
            val a = "minecraft:stone"
            val b = "ae2:controller"
            val c = Class.forName("dan200.computercraft.client.gui.ComputerScreen")
            val d = isModLoaded("computercraft")
            val e = "https://example.com/x"
        """.trimIndent()
        val hits = withoutComments(code).flatMap { line ->
            stringLiteral.findAll(line).flatMap { offenders(it.value) }.toList()
        }
        assertEquals(
            listOf("ae2:controller", "ae2", "dan200.computercraft.client.gui.ComputerScreen", "dan200", "computercraft", "\"computercraft\""),
            hits,
        )
        assertEquals(
            listOf("\"create:\"", "\"create\""),
            listOf("""mods.findItems("create:")""", """isLoaded("create")""").flatMap(::offenders),
        )
    }
}
