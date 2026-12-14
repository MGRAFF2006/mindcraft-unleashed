package org.mindcraftce.bench

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.net.ServerSocket
import kotlin.concurrent.thread

class RconTest {
    @Test
    fun encodesLittleEndianFrame() {
        val bytes = RconCodec.encode(RconCodec.Packet(7, RconCodec.TYPE_COMMAND, "list"))
        assertArrayEquals(
            byteArrayOf(14, 0, 0, 0, 7, 0, 0, 0, 2, 0, 0, 0, 'l'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 't'.code.toByte(), 0, 0),
            bytes,
        )
    }

    @Test
    fun roundTripsUtf8AndNegativeIds() {
        val packets = listOf(RconCodec.Packet(-1, 2, ""), RconCodec.Packet(42, 0, "Gave 1 [Böttle] to Steve"))
        val input = ByteArrayInputStream(packets.flatMap { RconCodec.encode(it).toList() }.toByteArray())
        assertEquals(packets, packets.map { RconCodec.read(input) })
    }

    @Test
    fun rejectsTruncatedAndInvalidFrames() {
        assertThrows<EOFException> { RconCodec.read(ByteArrayInputStream(RconCodec.encode(RconCodec.Packet(1, 0, "abc")).copyOf(12))) }
        assertThrows<RconException> { RconCodec.read(ByteArrayInputStream(byteArrayOf(3, 0, 0, 0))) }
    }

    @Volatile private var pipelined = false

    private fun fakeServer(password: String, reply: (String) -> String): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            server.accept().use { s ->
                val input = s.getInputStream()
                val out = s.getOutputStream()
                var authed = false
                while (true) {
                    val p = runCatching { RconCodec.read(input) }.getOrNull() ?: break
                    Thread.sleep(20)
                    if (input.available() > 0) pipelined = true
                    when (p.type) {
                        RconCodec.TYPE_AUTH -> {
                            authed = p.payload == password
                            out.write(RconCodec.encode(RconCodec.Packet(if (authed) p.id else -1, 2, "")))
                        }
                        RconCodec.TYPE_COMMAND -> reply(p.payload).chunked(4096).ifEmpty { listOf("") }
                            .forEach { out.write(RconCodec.encode(RconCodec.Packet(p.id, 0, it))) }
                        else -> out.write(RconCodec.encode(RconCodec.Packet(p.id, 0, "Unknown request ${p.type}")))
                    }
                    out.flush()
                }
            }
        }
        return server
    }

    @Test
    fun joinsSplitRepliesWithoutPipelining() {
        val long = "x".repeat(10_000)
        val exact = "y".repeat(4096)
        fakeServer("pw") { cmd ->
            when (cmd) {
                "long" -> long
                "exact" -> exact
                else -> "echo $cmd"
            }
        }.use { server ->
            RconClient.connect("127.0.0.1", server.localPort, "pw").use { rcon ->
                assertEquals(long, rcon.command("long"))
                assertEquals("echo list", rcon.command("list"))
                assertEquals(exact, rcon.command("exact"))
                assertEquals("echo ", rcon.command(""))
            }
        }
        assertFalse(pipelined, "sent a packet before the previous reply")
    }

    @Test
    fun wrongPasswordFails() {
        fakeServer("pw") { it }.use { server ->
            assertThrows<RconException> { RconClient.connect("127.0.0.1", server.localPort, "nope") }
        }
    }

    @Test
    fun parsesVanillaOutputFeedback() {
        fun p(s: String) = RconOutput.parse(s)
        assertEquals(RconOutput.Parsed(3.0, true), p("Found 3 matching item(s) on player Steve"))
        assertEquals(RconOutput.Parsed(1.0, true), p("Found 1 matching item on player Steve"))
        assertEquals(RconOutput.Parsed(0.0, false), p("No items were found on player Steve"))
        assertEquals(RconOutput.Parsed(4.0, true), p("Test passed. Count: 4"))
        assertEquals(RconOutput.Parsed(2.0, true), p("Test passed, count: 2"))
        assertEquals(RconOutput.Parsed(2.0, false), p("Test failed. Count: 2"))
        assertEquals(RconOutput.Parsed(1.0, true), p("Test passed"))
        assertEquals(RconOutput.Parsed(0.0, false), p("Test failed"))
        assertEquals(RconOutput.Parsed(1.0, null), p("There are 1 of a max of 20 players online: Steve"))
        assertEquals(RconOutput.Parsed(5.0, null), p("Bot2 has 5 [bench_kills]"))
        assertEquals(RconOutput.Parsed(13000.0, null), p("Timeline minecraft:day is at 13000 tick(s)"))
        val none = p("Can't get value of bench_kills for Steve; none is set")
        assertNull(none.count)
        assertNull(none.passed)
    }

    @Test
    fun parsesPlayerNamesFromList() {
        assertEquals(listOf("Steve", "Alex"), RconOutput.players("There are 2 of a max of 20 players online: Steve, Alex"))
        assertTrue(RconOutput.players("There are 0 of a max of 20 players online: ").isEmpty())
        assertFalse(RconOutput.players("There are 1 of a max of 20 players online: Steve").isEmpty())
    }
}
