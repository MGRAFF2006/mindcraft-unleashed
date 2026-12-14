package org.mindcraftce.mindcraftUnleashed.client.scripting

import kotlinx.serialization.json.JsonPrimitive
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class ModPacksTest {
    @TempDir lateinit var root: Path

    private fun write(rel: String, text: String = "") {
        val f = root.resolve(rel)
        f.parent.createDirectories()
        f.writeText(text)
    }

    @Test
    fun discoversPacksForLoadedModsWithGlobal() {
        write("create/machines/press.json", "{}")
        write("farmersdelight/knowledge.md", "# FD")
        write("_global/tools.js", "")
        write("Bad Name/x.js", "")
        write("absent/x.js", "")
        val found = PackDiscovery.discover(root) { it in setOf("create", "farmersdelight") }
        assertEquals(listOf("_global", "create", "farmersdelight"), found.enabled.map { it.id })
        assertEquals(listOf("absent"), found.disabled)
        assertEquals(null, found.enabled.first().namespace)
        assertEquals("create", found.enabled[1].namespace)
        assertEquals(1, found.enabled[1].machineFiles().size)
        assertEquals(1, found.enabled[2].knowledgeFiles().size)
        assertEquals(1, found.enabled[0].scripts().size)
    }

    @Test
    fun missingModsDirectoryYieldsEmptyDiscovery() {
        val found = PackDiscovery.discover(root.resolve("nope")) { true }
        assertTrue(found.enabled.isEmpty() && found.disabled.isEmpty())
    }

    @Test
    fun fingerprintTracksScriptEdits() {
        write("_global/a.js", "1")
        val before = PackDiscovery.fingerprint(root)
        PackStore(root.resolve("_global/store.json")).set("k", JsonPrimitive(1))
        assertEquals(before, PackDiscovery.fingerprint(root))
        write("_global/a.js", "12")
        assertFalse(before == PackDiscovery.fingerprint(root))
    }

    @Test
    fun packStorePersistsValues() {
        val file = root.resolve("p/store.json")
        val store = PackStore(file)
        assertTrue(store.set("count", JsonPrimitive(3)))
        assertEquals(JsonPrimitive(3), PackStore(file).get("count"))
        assertFalse(store.set("big", JsonPrimitive("x".repeat(PackStore.MAX_BYTES))))
        assertEquals(listOf("count"), PackStore(file).keys())
        assertTrue(store.remove("count"))
        assertTrue(PackStore(file).keys().isEmpty())
    }

    @Test
    fun testParsesScriptRecipeJSONIntoMachineRecipes() {
        val tags = { t: String -> if (t == "c:plates/iron") listOf("create:iron_sheet") else emptyList() }
        val r = PackRecipes.fromScriptJson("""[{"output":"create:iron_sheet","count":1,"machine":"create:press",
            "inputs":[{"item":"minecraft:iron_ingot"}]}, {"output":"x:y","inputs":[{"tag":"#c:plates/iron","count":2}]}, {"inputs":[]}]""",
            null, "script", tags)
        assertEquals(1, r.size, "entries without a machine (and no default) or output are dropped")
        assertEquals("create:press", r[0].machine)
        assertEquals(setOf(Identifier.parse("minecraft:iron_ingot")), r[0].inputs.single().accepted)
        val withDefault = PackRecipes.fromScriptJson("""{"output":"x:y","inputs":[{"tag":"#c:plates/iron","count":2}]}""", "x:m", "s", tags)
        assertEquals(2, withDefault.single().inputs.single().count)
    }

    @Test
    fun scansProviderKeysFromSourceWithoutEvaluation() {
        val src = """
            pack.registerProvider({ item: "create:brass_ingot", description: "mix" }, (id, n) => true);
            pack.registerProvider({tag:'c:ingots/zinc'}, f);
        """
        assertEquals(listOf("create:brass_ingot", "c:ingots/zinc"), PackSourceScan.providerKeys(src))
    }
}
