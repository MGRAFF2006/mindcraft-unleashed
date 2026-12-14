package org.mindcraftce.bench

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

object RconCodec {
    const val TYPE_RESPONSE = 0
    const val TYPE_COMMAND = 2
    const val TYPE_AUTH = 3
    const val AUTH_FAILED_ID = -1
    const val MAX_FRAGMENT = 4096
    private const val MAX_PACKET = 1_048_576

    data class Packet(val id: Int, val type: Int, val payload: String)

    fun encode(packet: Packet): ByteArray {
        val body = packet.payload.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(4 + 4 + 4 + body.size + 2).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(4 + 4 + body.size + 2)
            .putInt(packet.id)
            .putInt(packet.type)
            .put(body)
            .put(0).put(0)
            .array()
    }

    fun read(input: InputStream): Packet {
        val length = ByteBuffer.wrap(input.readExactly(4)).order(ByteOrder.LITTLE_ENDIAN).int
        if (length < 10 || length > MAX_PACKET) throw RconException("bad RCON packet length $length")
        val buf = ByteBuffer.wrap(input.readExactly(length)).order(ByteOrder.LITTLE_ENDIAN)
        val id = buf.int
        val type = buf.int
        val body = ByteArray(length - 10).also(buf::get)
        return Packet(id, type, body.toString(Charsets.UTF_8))
    }

    private fun InputStream.readExactly(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = read(out, off, n - off)
            if (r < 0) throw EOFException("RCON connection closed")
            off += r
        }
        return out
    }
}

class RconException(message: String) : Exception(message)

// mc reads one rcon packet per socket read and disconnects on pipelining so commands are serialized
// replies over MAX_FRAGMENT get a dummy packet after to mark the end
class RconClient private constructor(private val socket: Socket) : AutoCloseable {
    private val input = socket.getInputStream().buffered()
    private val output = socket.getOutputStream()
    private var nextId = 1

    @Synchronized
    fun command(command: String): String {
        val id = nextId++
        send(RconCodec.Packet(id, RconCodec.TYPE_COMMAND, command))
        val first = readFor(id)
        if (first.payload.toByteArray(Charsets.UTF_8).size < RconCodec.MAX_FRAGMENT) return first.payload
        val marker = nextId++
        send(RconCodec.Packet(marker, RconCodec.TYPE_RESPONSE, ""))
        val out = ByteArrayOutputStream().apply { write(first.payload.toByteArray(Charsets.UTF_8)) }
        while (true) {
            val p = RconCodec.read(input)
            when (p.id) {
                marker -> return out.toString(Charsets.UTF_8)
                id -> out.write(p.payload.toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun readFor(id: Int): RconCodec.Packet {
        while (true) {
            val packet = RconCodec.read(input)
            if (packet.id == id) return packet
        }
    }

    private fun send(p: RconCodec.Packet) {
        output.write(RconCodec.encode(p))
        output.flush()
    }

    override fun close() = runCatching { socket.close() }.let { }

    companion object {
        fun connect(host: String, port: Int, password: String, timeoutMs: Int = 10_000): RconClient {
            val socket = Socket()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            socket.soTimeout = 60_000
            socket.tcpNoDelay = true
            val client = RconClient(socket)
            client.send(RconCodec.Packet(0, RconCodec.TYPE_AUTH, password))
            val reply = RconCodec.read(client.input)
            if (reply.id == RconCodec.AUTH_FAILED_ID) {
                client.close()
                throw RconException("RCON authentication failed")
            }
            return client
        }
    }
}

object RconOutput {
    data class Parsed(val count: Double?, val passed: Boolean?)

    private val number = Regex("""-?\d+(?:\.\d+)?""")
    private val patterns: List<Pair<Regex, (MatchResult) -> Parsed>> = listOf(
        Regex("""Found (\d+) matching item(?:\(s\)|s)? on""") to { m -> Parsed(m.groupValues[1].toDouble(), true) },
        Regex("""No items were found on""") to { _ -> Parsed(0.0, false) },
        // execute if|unless: "Test passed. Count: 4" on 26.3, "Test passed, count: 4" before
        Regex("""Test passed[.,] [Cc]ount: (\d+)""") to { m -> Parsed(m.groupValues[1].toDouble(), true) },
        Regex("""Test failed[.,] [Cc]ount: (\d+)""") to { m -> Parsed(m.groupValues[1].toDouble(), false) },
        Regex("""Test passed""") to { _ -> Parsed(1.0, true) },
        Regex("""Test failed""") to { _ -> Parsed(0.0, false) },
        Regex(""" has (-?\d+) \[""") to { m -> Parsed(m.groupValues[1].toDouble(), null) },
        Regex("""There are (\d+) of a max""") to { m -> Parsed(m.groupValues[1].toDouble(), null) },
    )

    fun parse(output: String): Parsed {
        for ((re, read) in patterns) re.find(output)?.let { return read(it) }
        return Parsed(number.find(output)?.value?.toDouble(), null)
    }

    fun players(listOutput: String): List<String> =
        listOutput.substringAfter("online:", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }
}
