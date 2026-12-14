package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.scripting.LayerChange
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class DeepLayoutTest {
    private fun Path.put(rel: String, text: String): Path {
        val path = resolve(rel)
        path.parent.createDirectories()
        path.writeText(text)
        return path
    }

    private val log = listOf(
        LayerChange(1, 1, "promote", listOf("knowledge/overview.md", "machines/press.json", "pack.json"), "design", by = "packdev"),
        LayerChange(2, 2, "promote", listOf("tools/grid.js", "knowledge/overview.md", "knowledge/system-Grid.md"), "round 1", by = "deep"),
        LayerChange(3, 3, "rollback", listOf("tools/grid.js"), "failing", by = "health"),
    )

    @Test
    fun protectedFilesExcludeDeepAndManifest() {
        assertEquals(setOf("knowledge/overview.md", "machines/press.json"), DeepLayout.protectedFiles(log))
        assertEquals("knowledge/system-IGridHost.md", DeepLayout.systemPage("m.api.IGridHost"))
        assertEquals("knowledge/system-Inner.md", DeepLayout.systemPage("m.api.Outer\$Inner"))
    }

    @Test
    fun protectedFileAllowsAdditionsOnly(@TempDir dir: Path) {
        val live = dir.resolve("live")
        val stage = dir.resolve("stage")
        live.put("knowledge/overview.md", "# Mod\nThe press makes plates.\n")
        live.put("machines/press.json", "{ \"blocks\": [\"m:press\"] }\n")
        live.put("tools/grid.js", "old")
        stage.put("knowledge/overview.md", "# Mod\n\nThe press makes plates.\nThe grid needs a controller.\n")
        stage.put("machines/press.json", "{ \"blocks\": [\"m:press\"] }\n")
        stage.put("tools/grid.js", "new")
        val protected = DeepLayout.protectedFiles(log)
        assertEquals(emptyList<String>(), DeepLayout.problems(live, stage, protected))

        stage.put("knowledge/overview.md", "# Mod\nThe press makes gears.\n")
        Files.delete(stage.resolve("machines/press.json"))
        val p = DeepLayout.problems(live, stage, protected)
        assertEquals(2, p.size, p.toString())
        assertTrue(p[0].startsWith("knowledge/overview.md was not written by deep research: it may only gain lines, and 1 of its lines"), p[0])
        assertTrue(p[0].contains("The press makes plates."), p[0])
        assertTrue(p[1].startsWith("machines/press.json was not written by deep research and may not be deleted"), p[1])
        assertTrue(DeepLayout.brief(protected).contains("knowledge/overview.md, machines/press.json"))
    }
}
