package org.mindcraftce.mindcraftUnleashed.core.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object Pcm {
    const val SAMPLE_RATE = 48_000
    const val FRAME = 960
    const val FRAME_MS = 20L

    fun resample(pcm: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || pcm.isEmpty()) return pcm
        val out = ShortArray(((pcm.size.toLong() * to) / from).toInt().coerceAtLeast(1))
        val step = from.toDouble() / to
        for (i in out.indices) {
            val pos = i * step
            val a = pos.toInt().coerceAtMost(pcm.lastIndex)
            val b = (a + 1).coerceAtMost(pcm.lastIndex)
            val t = pos - a
            out[i] = (pcm[a] * (1 - t) + pcm[b] * t).toInt().toShort()
        }
        return out
    }

    fun frames(pcm: ShortArray): List<ShortArray> =
        (pcm.indices step FRAME).map { start -> ShortArray(FRAME).also { pcm.copyInto(it, 0, start, minOf(start + FRAME, pcm.size)) } }

    fun rms(pcm: ShortArray): Double {
        if (pcm.isEmpty()) return 0.0
        var sum = 0.0
        for (v in pcm) sum += v.toDouble() * v
        return sqrt(sum / pcm.size)
    }

    fun concat(parts: List<ShortArray>): ShortArray {
        val out = ShortArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    fun silence(ms: Long, rate: Int = SAMPLE_RATE) = ShortArray((rate * ms / 1000).toInt())

    fun toWav(pcm: ShortArray, rate: Int): ByteArray {
        val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { data.putShort(it) }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + pcm.size * 2).put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        header.put("data".toByteArray()).putInt(pcm.size * 2)
        return ByteArrayOutputStream().apply {
            write(header.array())
            write(data.array())
        }.toByteArray()
    }

    data class Audio(val pcm: ShortArray, val rate: Int)

    fun fromWav(bytes: ByteArray): Audio {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "not a WAV file" }
        var pos = 12
        var format = 0
        var channels = 0
        var rate = 0
        var bits = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt ") {
                format = b.getShort(body).toInt() and 0xffff
                channels = b.getShort(body + 2).toInt()
                rate = b.getInt(body + 4)
                bits = b.getShort(body + 14).toInt()
                if (format == 0xfffe) format = b.getShort(body + 24).toInt() and 0xffff
            } else if (id == "data") {
                require(channels > 0 && rate > 0) { "WAV data before its format" }
                val end = if (size <= 0 || body.toLong() + size > bytes.size) bytes.size else body + size
                return Audio(decode(b, body, end, format, channels, bits), rate)
            }
            if (size < 0) break
            pos = body + size + (size and 1)
        }
        throw IllegalArgumentException("WAV has no data chunk")
    }

    private fun decode(b: ByteBuffer, start: Int, end: Int, format: Int, channels: Int, bits: Int): ShortArray {
        val width = when {
            format == 1 && bits == 16 -> 2
            format == 3 && bits == 32 -> 4
            else -> throw IllegalArgumentException("WAV format $format/$bits-bit is not supported (16-bit PCM or 32-bit float)")
        }
        val frames = (end - start) / (width * channels)
        return ShortArray(frames) { i ->
            var sum = 0.0
            for (c in 0 until channels) {
                val at = start + (i * channels + c) * width
                sum += if (width == 2) b.getShort(at).toDouble() else (b.getFloat(at) * 32767.0).coerceIn(-32768.0, 32767.0)
            }
            (sum / channels).toInt().toShort()
        }
    }
}
