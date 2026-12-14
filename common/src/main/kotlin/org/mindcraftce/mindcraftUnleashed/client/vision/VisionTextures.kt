package org.mindcraftce.mindcraftUnleashed.client.vision

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import java.io.ByteArrayInputStream
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionTexture

// loads textures via ImageIO so headlessmc works without opengl, downloaded skins return null
class VisionTextures(private val client: Minecraft, private val scope: CoroutineScope) {

    private val cache = ConcurrentHashMap<Identifier, Optional<VisionTexture>>()
    private val pending = ConcurrentHashMap.newKeySet<Identifier>()

    fun get(id: Identifier): VisionTexture? {
        cache[id]?.let { return it.orElse(null) }
        if (pending.add(id)) {
            scope.launch(Dispatchers.IO) {
                try {
                    put(id, read(id))
                } finally {
                    pending.remove(id)
                }
            }
        }
        return null
    }

    fun load(id: Identifier): VisionTexture? {
        cache[id]?.let { return it.orElse(null) }
        return read(id).also { put(id, it) }
    }

    private fun put(id: Identifier, tex: VisionTexture?) {
        if (cache.size > 1024) cache.clear()
        cache[id] = Optional.ofNullable(tex)
    }

    private fun read(id: Identifier): VisionTexture? = runCatching {
        val res = client.resourceManager.getResource(id).orElse(null) ?: return null
        val img = res.open().use { ImageIO.read(ByteArrayInputStream(it.readBytes())) } ?: return null
        // animated block textures are vertical strips, take the first frame
        val w = img.width
        val h = if (img.height > w && img.height % w == 0 && id.path.startsWith("textures/block/")) w else img.height
        val argb = img.getRGB(0, 0, w, h, null, 0, w)
        VisionTexture(w, h, argb, averageOpaque(argb))
    }.getOrNull()

    companion object {
        fun spriteResource(sprite: Identifier): Identifier =
            Identifier.fromNamespaceAndPath(sprite.namespace, "textures/${sprite.path}.png")

        fun averageOpaque(argb: IntArray): Int {
            var r = 0L
            var g = 0L
            var b = 0L
            var n = 0L
            for (c in argb) {
                if ((c ushr 24) < 128) continue
                r += (c shr 16) and 0xFF
                g += (c shr 8) and 0xFF
                b += c and 0xFF
                n++
            }
            if (n == 0L) return 0x7F7F7F
            return (((r / n).toInt()) shl 16) or (((g / n).toInt()) shl 8) or (b / n).toInt()
        }
    }
}
