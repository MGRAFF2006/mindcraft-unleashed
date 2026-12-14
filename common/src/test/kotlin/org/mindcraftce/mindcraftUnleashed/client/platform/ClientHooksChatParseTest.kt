package org.mindcraftce.mindcraftUnleashed.client.platform

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ClientHooksChatParseTest {

    private val players = listOf("MrElmida", "Alice", "ElmidaPlume")

    @Test
    fun parsesVanillaPluginAndCustomMceChatFormats() {
        assertEquals(
            ClientHooks.ParsedChat("MrElmida", "hello", false),
            ClientHooks.parseChatLine("<MrElmida> hello", emptyList()),
        )
        assertEquals(
            ClientHooks.ParsedChat("MrElmida", "hi", false),
            ClientHooks.parseChatLine("★ MrElmida §8»§r hi", players),
        )
        assertEquals(
            ClientHooks.ParsedChat("MrElmida", "hi there", false),
            ClientHooks.parseChatLine("[World] ★ MrElmida » hi there", players),
        )
        assertEquals(
            ClientHooks.ParsedChat("Alice", "yo", false),
            ClientHooks.parseChatLine("[Friends] $$ Alice » yo", players),
        )
        assertEquals(
            ClientHooks.ParsedChat("MrElmida", "secret", true),
            ClientHooks.parseChatLine("§d✉ §r★ MrElmida §8→ you »§r secret", players),
        )
        assertEquals(
            ClientHooks.ParsedChat("Alice", "psst", true),
            ClientHooks.parseChatLine("Alice whispers to you: psst", emptyList()),
        )
    }

    @Test
    fun ignoresOutgoingWhispersAndNonPlayerSystemMessages() {
        assertNull(ClientHooks.parseChatLine("§d✉ §8you → §r★ MrElmida §8»§r hi", players))
        assertNull(ClientHooks.parseChatLine("Server » restarting soon", players))
        assertNull(ClientHooks.parseChatLine("★ MrElmida defeated the Ender Dragon!", players))
    }
}
