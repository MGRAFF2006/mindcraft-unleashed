package org.mindcraftce.mindcraftUnleashed.neoforge

import net.neoforged.fml.ModList
import net.neoforged.fml.loading.FMLPaths
import org.mindcraftce.mindcraftUnleashed.client.platform.ModInfo
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

class NeoForgePlatform : Platform {
    override val loaderName: String = "neoforge"

    override val gameDir: Path
        get() = FMLPaths.GAMEDIR.get()

    override fun isModLoaded(id: String): Boolean = ModList.get().isLoaded(id)

    override fun loadedMods(): List<ModInfo> = ModList.get().mods.map {
        ModInfo(it.modId, it.displayName, it.version.toString())
    }

    override fun findVanillaDataRoot(): Path? = ModList.get()
        .getModFileById("minecraft")
        ?.file?.contents?.contentRoots
        ?.firstNotNullOfOrNull { root -> open(root)?.resolve("data/minecraft")?.takeIf { Files.isDirectory(it) } }

    override fun modDataRoots(): List<Path> {
        val game = ModList.get().getModFileById("minecraft")?.file
        return ModList.get().modFiles
            .filter { it.file !== game }
            .flatMap { it.file.contents.contentRoots }
            .mapNotNull { root -> open(root)?.resolve("data")?.takeIf { Files.isDirectory(it) } }
            .distinct()
    }

    override fun modRoots(): Map<String, List<Path>> = ModList.get().modFiles.flatMap { info ->
        val roots = info.file.contents.contentRoots.mapNotNull { open(it) }
        info.mods.map { it.modId to roots }
    }.toMap()

    // a jar content root gets opened as a zip fs once and stays open for the session (the index rebuilds on pack reloads)
    private val opened = ConcurrentHashMap<Path, Path>()

    private fun open(root: Path): Path? =
        if (Files.isDirectory(root)) root
        else opened[root] ?: runCatching { FileSystems.newFileSystem(root).getPath("/") }.getOrNull()?.also { opened[root] = it }
}
