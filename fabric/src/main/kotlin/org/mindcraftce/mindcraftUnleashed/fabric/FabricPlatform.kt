package org.mindcraftce.mindcraftUnleashed.fabric

import net.fabricmc.loader.api.FabricLoader
import org.mindcraftce.mindcraftUnleashed.client.platform.ModInfo
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import java.nio.file.Files
import java.nio.file.Path

class FabricPlatform : Platform {
    override val loaderName: String = "fabric"

    override val gameDir: Path
        get() = FabricLoader.getInstance().gameDir

    override fun isModLoaded(id: String): Boolean = FabricLoader.getInstance().isModLoaded(id)

    override fun loadedMods(): List<ModInfo> = FabricLoader.getInstance().allMods.map {
        ModInfo(it.metadata.id, it.metadata.name, it.metadata.version.friendlyString)
    }

    override fun findVanillaDataRoot(): Path? = FabricLoader.getInstance()
        .getModContainer("minecraft")
        .flatMap { it.findPath("data/minecraft") }
        .orElse(null)

    override fun modDataRoots(): List<Path> = FabricLoader.getInstance().allMods
        .filter { it.metadata.id != "minecraft" }
        .flatMap { it.rootPaths }
        .map { it.resolve("data") }
        .filter { Files.isDirectory(it) }
        .distinct()

    override fun modRoots(): Map<String, List<Path>> = FabricLoader.getInstance().allMods
        .associate { it.metadata.id to it.rootPaths.toList() }
}
