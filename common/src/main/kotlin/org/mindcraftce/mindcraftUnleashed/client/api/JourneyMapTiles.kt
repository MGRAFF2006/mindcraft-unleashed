package org.mindcraftce.mindcraftUnleashed.client.api

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.ChunkPos
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

/** Optional JourneyMap 6 integration. Only request surface imagery from the active client. */
internal object JourneyMapTiles {
    private val logger = LoggerFactory.getLogger("JourneyMapTiles")
    private val bridge by lazy {
        if (!Platform.INSTANCE.isModLoaded("journeymap")) null
        else try {
            Bridge()
        } catch (_: ReflectiveOperationException) {
            logger.warn("JourneyMap renderer unavailable, using nearby view")
            null
        } catch (_: LinkageError) {
            null
        }
    }

    // All game state is captured on the client thread. Merging and encoding run on the HTTP thread.
    internal class Source(val directory: File, val type: Any)

    fun source(client: Minecraft): Source? {
        val key = client.level?.dimension() ?: return null
        val api = bridge ?: return null
        return try {
            val jm = api.instance.invoke(null)
            if (api.mapping.invoke(jm) != true || api.suspended.invoke(jm) == true ||
                api.allowed.invoke(api.manager.invoke(null), api.surface) != true) return null
            val directory = api.world.invoke(null, client) as? File ?: return null
            Source(directory, api.day.invoke(null, key))
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    fun tile(source: Source, x: Int, z: Int): ByteArray? {
        val api = bridge ?: return null
        val first = ChunkPos(x * 32, z * 32)
        val last = ChunkPos(x * 32 + 31, z * 32 + 31)
        val image = try {
            api.merge.invoke(null, source.directory, first, last, source.type, true, null, 512, 512, false, false)
                as? NativeImage ?: return null
        } catch (_: ReflectiveOperationException) {
            return null
        }
        val pixels = image.use { it.pixels }
        if (pixels.none { it ushr 24 != 0 }) return null
        val png = BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB)
        png.setRGB(0, 0, 512, 512, pixels, 0, 512)
        val bytes = ByteArrayOutputStream()
        ImageIO.write(png, "png", bytes)
        return bytes.toByteArray()
    }

    // Keep the third-party mod optional for both loaders. Resolve signatures once and fail closed.
    private class Bridge {
        private fun jm(path: String) = Class.forName("journeymap.client.$path")
        private val client = jm("JourneymapClient")
        private val features = jm("feature.FeatureManager")
        private val feature = jm("feature.Feature")
        private val type = jm("model.map.MapType")
        val instance = client.getMethod("getInstance")
        val mapping = client.getMethod("isMapping")
        val suspended = client.getMethod("isMappingSuspended")
        val manager = features.getMethod("getInstance")
        val allowed = features.getMethod("isAllowed", feature)
        val surface = feature.getField("MapSurface").get(null)
        val world = jm("io.FileHandler").getMethod("getJMWorldDir", Minecraft::class.java)
        val day = type.getMethod("day", ResourceKey::class.java)
        val merge = jm("io.RegionImageHandler").getMethod("getMergedChunks",
            File::class.java, ChunkPos::class.java, ChunkPos::class.java, type,
            Boolean::class.javaObjectType, NativeImage::class.java, Int::class.javaObjectType,
            Int::class.javaObjectType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
    }
}
