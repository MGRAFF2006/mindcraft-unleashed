package org.mindcraftce.mindcraftUnleashed.client.platform

import java.nio.file.Path
import java.util.ServiceLoader

data class ModInfo(val id: String, val name: String, val version: String)

// loader abstraction through ServiceLoader, loader events go the other way into ClientHooks
interface Platform {
    // "fabric" or "neoforge"
    val loaderName: String

    fun isModLoaded(id: String): Boolean

    fun loadedMods(): List<ModInfo>

    val gameDir: Path

    // vanilla data/minecraft in the game jar, null if missing
    fun findVanillaDataRoot(): Path?

    // non-vanilla mod data dirs for recipe and tag indexing
    fun modDataRoots(): List<Path>

    // content roots (jar fs or dev dir) per loaded mod
    fun modRoots(): Map<String, List<Path>>

    companion object {
        val INSTANCE: Platform by lazy {
            ServiceLoader.load(Platform::class.java, Platform::class.java.classLoader)
                .findFirst()
                .orElseThrow { IllegalStateException("No Platform implementation on the classpath") }
        }
    }
}
