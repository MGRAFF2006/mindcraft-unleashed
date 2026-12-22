package org.mindcraftce.mindcraftUnleashed.client.api

import net.minecraft.client.Minecraft
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import java.util.Optional

/** Resolve the integrated server's current level, never guess a map ID from a save name. */
internal object BlueMap {
    private val bridge by lazy {
        if (!Platform.INSTANCE.isModLoaded("bluemap")) null
        else try {
            Bridge()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    fun mapId(client: Minecraft): String? {
        val key = client.level?.dimension() ?: return null
        val level = client.singleplayerServer?.getLevel(key) ?: return null
        val api = bridge ?: return null
        return try {
            val instance = (api.instance.invoke(null) as? Optional<*>)?.orElse(null) ?: return null
            val world = (api.world.invoke(instance, level) as? Optional<*>)?.orElse(null) ?: return null
            val maps = api.maps.invoke(world) as? Collection<*> ?: return null
            maps.firstOrNull()?.let { api.id.invoke(it) as? String }
        } catch (_: ReflectiveOperationException) {
            null
        }
    }

    private class Bridge {
        private val api = Class.forName("de.bluecolored.bluemap.api.BlueMapAPI")
        val instance = api.getMethod("getInstance")
        val world = api.getMethod("getWorld", Any::class.java)
        val maps = Class.forName("de.bluecolored.bluemap.api.BlueMapWorld").getMethod("getMaps")
        val id = Class.forName("de.bluecolored.bluemap.api.BlueMapMap").getMethod("getId")
    }
}
