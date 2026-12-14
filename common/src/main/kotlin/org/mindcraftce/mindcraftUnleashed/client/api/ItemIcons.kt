package org.mindcraftce.mindcraftUnleashed.client.api

import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import net.minecraft.client.Minecraft
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

object ItemIcons {
    private val logger = LoggerFactory.getLogger("MindcraftIcons")

    // empty array = cached miss, ConcurrentHashMap doesn't allow null
    private val cache = ConcurrentHashMap<String, ByteArray>()
    private val MISS = ByteArray(0)

    private val PRIORITY = listOf(
        "layer0", "texture", "all", "cross", "plant", "rail", "lantern",
        "side", "front", "fire", "top", "end", "up", "north", "fan", "pane", "edge",
        "particle", "layer1"
    )

    fun pngFor(client: Minecraft, itemId: String): ByteArray? {
        cache[itemId]?.let { return if (it === MISS || it.isEmpty()) null else it }
        val resolved = try {
            resolve(client.resourceManager, itemId)
        } catch (e: Exception) {
            logger.debug("icon resolve failed for {}: {}", itemId, e.message)
            null
        }
        cache[itemId] = resolved ?: MISS
        return resolved
    }

    private fun resolve(rm: ResourceManager, itemId: String): ByteArray? {
        val id = Identifier.tryParse(itemId) ?: return null

        // 1.21.4+ item model selector first, then the legacy item model
        val modelRef = loadJson(rm, Identifier.fromNamespaceAndPath(id.namespace, "items/${id.path}.json"))
            ?.let { findModelRef(it) }
            ?: "${id.namespace}:item/${id.path}"

        val textures = HashMap<String, String>()
        var current: Identifier? = modelIdToResource(modelRef)
        var depth = 0
        while (current != null && depth++ < 16) {
            val obj = loadJson(rm, current) ?: break
            (obj["textures"] as? JsonObject)?.forEach { (k, v) ->
                if (k !in textures) (v as? JsonPrimitive)?.takeIf { it.isString }?.let { textures[k] = it.content }
            }
            val parent = (obj["parent"] as? JsonPrimitive)?.contentOrNull
            if (parent == null || parent.startsWith("builtin/") || parent.endsWith("builtin/generated")) break
            current = modelIdToResource(parent)
        }
        if (textures.isEmpty()) return null

        val ref = pickTexture(textures)?.let { resolveRef(it, textures) } ?: return null
        val raw = loadTexture(rm, ref) ?: return null
        return normalize(raw)
    }

    private fun pickTexture(t: Map<String, String>): String? {
        for (k in PRIORITY) t[k]?.let { return it }
        return t.values.firstOrNull()
    }

    private fun resolveRef(ref: String, t: Map<String, String>): String? {
        var v = ref
        var guard = 0
        while (v.startsWith("#") && guard++ < 8) v = t[v.substring(1)] ?: return null
        return if (v.startsWith("#")) null else v
    }

    private fun modelIdToResource(ref: String): Identifier? {
        val pid = Identifier.tryParse(ref) ?: return null
        return Identifier.fromNamespaceAndPath(pid.namespace, "models/${pid.path}.json")
    }

    private fun loadTexture(rm: ResourceManager, ref: String): ByteArray? {
        val tid = Identifier.tryParse(ref) ?: return null
        val res = rm.getResource(Identifier.fromNamespaceAndPath(tid.namespace, "textures/${tid.path}.png")).orElse(null) ?: return null
        return res.open().use { it.readBytes() }
    }

    private fun loadJson(rm: ResourceManager, id: Identifier): JsonObject? {
        val res = rm.getResource(id).orElse(null) ?: return null
        val text = res.open().use { it.readBytes().decodeToString() }
        return runCatching { LenientJson.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun findModelRef(el: JsonElement): String? {
        when (el) {
            is JsonObject -> {
                (el["model"] as? JsonPrimitive)?.takeIf { it.isString }?.let { return it.content }
                for (v in el.values) findModelRef(v)?.let { return it }
            }
            is JsonArray -> for (v in el) findModelRef(v)?.let { return it }
            else -> {}
        }
        return null
    }

    // crop animated strips to the first frame
    private fun normalize(bytes: ByteArray): ByteArray {
        return try {
            val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: return bytes
            if (img.width in 1 until img.height && img.height % img.width == 0) {
                val frame = img.getSubimage(0, 0, img.width, img.width)
                ByteArrayOutputStream().use { out ->
                    ImageIO.write(frame, "png", out)
                    out.toByteArray()
                }
            } else bytes
        } catch (_: Exception) {
            bytes
        }
    }
}
