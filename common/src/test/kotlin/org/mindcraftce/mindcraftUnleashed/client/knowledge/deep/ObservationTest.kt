package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ObservationTest {
    private val before = Observation(mapOf("2,0,0" to "m:press[lit=false] +be"), emptyMap(), mapOf("m:ore" to 4), null)

    @Test
    fun diffFormatsChangesInFixedOrder() {
        assertEquals("nothing changed", Observation.diff(before, before))
        val after = Observation(
            mapOf("2,0,0" to "m:press[lit=true] +be", "2,1,0" to "m:steam"),
            mapOf("item m:plate" to 1),
            mapOf("m:ore" to 3, "m:plate" to 1),
            "menu m:press (m.PressMenu), slots 0=m:ore x1",
        )
        assertEquals(
            "blocks (offset from the area): 2,0,0: m:press[lit=false] +be -> m:press[lit=true] +be; 2,1,0: air -> m:steam\n" +
                "entities: item m:plate +1\n" +
                "inventory: m:ore -1, m:plate +1\n" +
                "open now: menu m:press (m.PressMenu), slots 0=m:ore x1",
            Observation.diff(before, after),
        )
    }

    open class Base {
        private val energy = 120
        @JvmField
        val name = "press"
    }

    class Tank {
        val amount = 7
    }

    class Press : Base() {
        val progress = 0.5
        val tank = Tank()
        val items = listOf("a", "b")
        val other = StringBuilder("x")
    }

    @Test
    fun fieldsReadsModClassPropertiesOneLevelDeep() {
        val own = { n: String -> n.startsWith(ObservationTest::class.java.name) }
        val text = Observation.fields(Press(), own)
        assertTrue(text.contains("  progress: 0.5"), text)
        assertTrue(text.contains("  tank: Tank{amount=7}"), text)
        assertTrue(text.contains("  energy: 120") && text.contains("  name: \"press\""), text)
        assertTrue(text.contains("{\"a\", \"b\"}"), text)
        assertTrue(text.contains("  other: \"x\""), text)
        assertTrue(!Observation.fields(Press(), { false }).contains("progress"))
    }

    @Test
    fun ownPrefixesExcludesSharedAndEmpty(@TempDir dir: Path) {
        val own = dir.resolve("ae2")
        val other = dir.resolve("addon")
        own.resolve("appeng/menu").createDirectories()
        own.resolve("appeng/menu/A.class").writeText("x")
        own.resolve("shared/api").createDirectories()
        own.resolve("shared/api/B.class").writeText("x")
        own.resolve("empty/pkg").createDirectories()
        other.resolve("shared/api").createDirectories()
        assertEquals(
            listOf("appeng.", "appeng.menu."),
            PackTrust.ownPrefixes(
                listOf("appeng.", "appeng.menu.", "shared.api.", "empty.pkg.", "net.minecraft.", "nothere."),
                listOf(own),
                listOf(other),
            ),
        )
    }
}
