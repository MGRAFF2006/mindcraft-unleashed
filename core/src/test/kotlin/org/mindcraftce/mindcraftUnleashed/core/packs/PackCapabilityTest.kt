package org.mindcraftce.mindcraftUnleashed.core.packs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes

class PackCapabilityTest {
    @Test
    fun memberOverridesRequireSpecificCapability() {
        assertEquals(PackCapability.STATE, PackCapability.requiredFor("bot", "getHealth"))
        assertEquals(PackCapability.CHAT, PackCapability.requiredFor("bot", "chat"))
        assertEquals(PackCapability.TOOLS, PackCapability.requiredFor("bot", "execTool"))
        assertEquals(PackCapability.WORLD, PackCapability.requiredFor("world"))
        assertNull(PackCapability.requiredFor("java"))
    }

    @Test
    fun testClientGrantsStandardGlobalsExceptHost() {
        val client = PackGrants.CLIENT
        listOf("bot", "world", "skills", "tools", "menu", "screen", "brain", "events", "store", "pack").forEach {
            assertTrue(client.allows("anypack", it), it)
        }
        assertTrue(client.allows("anypack", "bot", "chat"))
        assertFalse(client.allows("anypack", "host"))
        assertFalse(client.allows("anypack", "voice"))
        assertFalse(client.allows("anypack", "unknownGlobal"))
    }

    @Test
    fun testServerEnforcesPerPackGrants() {
        val server = PackGrants.SERVER_DEFAULT.copy(perPack = mapOf("farming" to setOf(PackCapability.STATE, PackCapability.WORLD)))
        assertTrue(server.allows("other", "pack"))
        assertFalse(server.allows("other", "bot"))
        assertTrue(server.allows("farming", "bot", "getInventory"))
        assertFalse(server.allows("farming", "bot", "chat"))
        assertNull(server.check("farming", "world"))
        val refused = server.check("farming", "skills")!!
        assertEquals(ToolCodes.NOT_GRANTED, refused.code)
        assertTrue("'act' capability" in refused.text, refused.text)
    }

    @Test
    fun decideFiltersRequestedCapabilities() {
        val server = PackGrants(setOf(PackCapability.STATE))
        val d = server.decide("p", listOf("state", "world", "teleport", "state"))
        assertEquals(listOf("state"), d.granted)
        assertEquals("capabilities granted: [state]; not granted: [world]; unknown: [teleport]", d.note)
        assertEquals(PackTrust.Decision(emptyList(), null), server.decide("p", emptyList()))
    }
}
