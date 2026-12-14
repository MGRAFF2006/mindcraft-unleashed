package org.mindcraftce.bench

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PackFilesTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun scenarioPacksStayInsideModsDir() {
        val s = Scenarios.parse("""
            success: [{ event: death }]
            packs:
              minecraft/machines/smoker.json: |
                {"blocks": ["minecraft:smoker"]}
        """.trimIndent())
        assertEquals(setOf("minecraft/machines/smoker.json"), s.packs.keys)
        assertTrue(s.packs.values.single().contains("minecraft:smoker"))
        assertThrows<ScenarioException> { Scenarios.parse("success: [{ event: death }]\npacks: { \"../x.js\": \"1\" }") }
        assertThrows<ScenarioException> { Scenarios.parse("success: [{ event: death }]\npacks: { \"/abs.js\": \"1\" }") }
    }

    @Test
    fun installAndRestorePackFiles() {
        val root = tmp.resolve("mods")
        root.resolve("_global").createDirectories()
        root.resolve("_global/mine.js").writeText("user")
        val packs = PackFiles(root)
        packs.install(mapOf("_global/mine.js" to "bench", "minecraft/machines/smoker.json" to "{}"))
        assertEquals("bench", root.resolve("_global/mine.js").readText())
        assertTrue(root.resolve("minecraft/machines/smoker.json").exists())
        packs.restore()
        assertEquals("user", root.resolve("_global/mine.js").readText())
        assertFalse(root.resolve("minecraft").exists())
        assertTrue(packs.isEmpty)
    }
}
