package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.knowledge.reachfixture.Reacher
import org.mindcraftce.mindcraftUnleashed.client.scripting.BotLayerGuard
import org.mindcraftce.mindcraftUnleashed.client.scripting.PacketWatch
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import java.nio.file.Files
import java.nio.file.Path

class MemberCheckTest {
    @TempDir
    lateinit var dir: Path

    private val cls = Reacher::class.java.name

    private fun index(): CodeIndex {
        val prefix = Reacher::class.java.name.substringBeforeLast('.').replace('.', '/')
        val loader = Reacher::class.java.classLoader
        val folder = Path.of(loader.getResource("$prefix/Reacher.class")!!.toURI()).parent
        Files.list(folder).use { s ->
            s.filter { it.fileName.toString().startsWith("Reacher") }.forEach { f ->
                val target = dir.resolve("root/$prefix/${f.fileName}")
                Files.createDirectories(target.parent)
                Files.copy(f, target)
            }
        }
        return CodeIndex.build("fixturemod", "1.0", listOf(dir.resolve("root")))
    }

    @AfterEach
    fun reset() {
        ModCode.clear()
        BotLayerGuard.clearCaches()
        PacketWatch.remoteServer = { false }
    }

    @Test
    fun fileAccessRefusedSafeAndDeepPass() {
        val idx = index()
        fun check(m: String) = MemberCheck.check(cls, m, null, { idx.get(it) })
        assertTrue(check("energy").allowed)
        assertEquals("$cls.readsFile -> java.io.File.<init>", check("readsFile").reason)
        assertTrue(check("indirect").reason!!.contains("level1 -> $cls.level2 -> java.io.File.<init>"), check("indirect").reason)
        assertFalse(check("viaLambda").allowed)
        assertTrue(check("tooDeep").allowed)
    }

    @Test
    fun allowAndDenyRulesOverrideChecks() {
        val idx = index()
        assertTrue(MemberCheck.check(cls, "readsFile", null, { idx.get(it) }, allow = listOf("$cls#readsFile")).allowed)
        assertFalse(MemberCheck.check(cls, "energy", null, { idx.get(it) }, deny = listOf("$cls#*")).allowed)
    }

    @Test
    fun botLayerGuardBlocksFileAccess() {
        val root = index().classes.values.first().root
        val original = ModCode.source
        ModCode.source = { if (it == "fixturemod") "1.0" to listOf(root) else null }
        try {
            val guard = BotLayerGuard("fixturemod", null)
            guard.check(Reacher::class.java.getMethod("energy"))
            val e = assertThrows(SecurityException::class.java) {
                guard.check(Reacher::class.java.getMethod("readsFile"))
            }
            assertTrue(e.message!!.contains("may not call $cls.readsFile"), e.message)
            val approved = BotLayerGuard("fixturemod", PackApproval("", emptyList(), allow = listOf("$cls#readsFile")))
            approved.check(Reacher::class.java.getMethod("readsFile"))
        } finally {
            ModCode.source = original
        }
    }

    @Test
    fun packetWatchBlocksWritesOnRemoteServer() {
        PacketWatch.remoteServer = { true }
        assertFalse(PacketWatch.blocks("outside a call"))
        val e = assertThrows(SecurityException::class.java) {
            PacketWatch.readOnly("fixturemod+auto") {
                assertTrue(PacketWatch.blocks("FakePacket"))
            }
        }
        assertTrue(e.message!!.contains("sent String to the server"), e.message)
        assertEquals("read", PacketWatch.readOnly("fixturemod+auto") { "read" })
        PacketWatch.remoteServer = { false }
        val result = PacketWatch.readOnly("fixturemod+auto") {
            assertFalse(PacketWatch.blocks("FakePacket"))
            "sent"
        }
        assertEquals("sent", result)
    }
}
