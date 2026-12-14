package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.packs.PackCapability
import java.io.File

class PackGlobalsTest {
    @Test
    fun everyPackGlobalMapsToCapability() {
        val src = File("src/main/kotlin/org/mindcraftce/mindcraftUnleashed/client/scripting/ScriptApi.kt").readText()
        val bind = src.substring(src.indexOf("fun bind(context: Context"), src.indexOf("class BotBinding"))
        val globals = Regex("""(?:put|putMember)\("(\w+)"""").findAll(bind).map { it.groupValues[1] }.toSet() - setOf("log", "console")
        assertTrue(globals.size >= 14, "found $globals")
        val uncovered = globals.filter { PackCapability.requiredFor(it) == null }
        assertTrue(uncovered.isEmpty(), "globals without a capability: $uncovered")
    }
}
