package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.vision.sha256Hex
import java.util.Base64

// dedups image attachments by sha-256 into the protocol's top-level screenshots array
internal class MindcraftScreenshots(private val sourceOf: ((ByteArray) -> String?)?) {
    private class Shot(val id: String, val image: ImageAttachment, val bytes: ByteArray, val sha: String, val usedBy: MutableList<Int>)

    private val shots = LinkedHashMap<String, Shot>()

    fun add(image: ImageAttachment, index: Int): String {
        val bytes = try {
            Base64.getDecoder().decode(image.base64)
        } catch (_: IllegalArgumentException) {
            ByteArray(0)
        }
        val sha = sha256Hex(bytes)
        val shot = shots.getOrPut(sha) { Shot("s${shots.size}", image, bytes, sha, mutableListOf()) }
        if (index >= 0 && index !in shot.usedBy) shot.usedBy += index
        return shot.id
    }

    val size get() = shots.size

    fun toJson(): JsonArray = buildJsonArray {
        for (s in shots.values) addJsonObject {
            put("id", s.id)
            put("mimeType", s.image.mimeType)
            put("bytes", s.bytes.size)
            put("sha256", s.sha)
            dimensions(s.bytes)?.let { (w, h) ->
                put("width", w)
                put("height", h)
            }
            put("source", sourceOf?.invoke(s.bytes) ?: "unknown")
            putJsonArray("messages") { s.usedBy.forEach { add(it) } }
            put("base64", s.image.base64)
        }
    }

    companion object {
        fun dimensions(b: ByteArray): Pair<Int, Int>? {
            fun u8(i: Int) = b[i].toInt() and 0xff
            fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
            fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
            if (b.size >= 24 && u8(0) == 0x89 && u8(1) == 'P'.code) return u32(16) to u32(20)
            if (b.size < 4 || u8(0) != 0xff || u8(1) != 0xd8) return null
            var i = 2
            while (i + 9 < b.size) {
                if (u8(i) != 0xff) return null
                val marker = u8(i + 1)
                // SOF markers 0xC0..0xCF carry frame size, excluding DHT (C4), JPG (C8) and DAC (CC)
                if (marker in 0xc0..0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) return u16(i + 7) to u16(i + 5)
                i += 2 + u16(i + 2)
            }
            return null
        }
    }
}
