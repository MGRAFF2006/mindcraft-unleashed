package org.mindcraftce.packagecli

import kotlinx.serialization.Serializable
import org.mindcraftce.headlessmc.HeadlessMcRelease
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.headlessmc.sha256
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

// in pack/manifest.json, file entries match the hosted release schema
@Serializable
data class Manifest(
    val format: Int = FORMAT,
    val name: String = "mindcraft-unleashed",
    val modVersion: String,
    val minecraft: String,
    // compat group under common/src/compat/
    val compat: String,
    val configVersion: Int,
    val java: Int = 25,
    val loaders: Map<String, Loader>,
    val headlessmc: HeadlessMcPin,
    val files: List<FileEntry>,
) {
    @Serializable
    data class Loader(val version: String, val hmcBuild: String, val mods: String) {
        fun hmcVersion(loader: String, minecraft: String) = listOf(loader, minecraft, hmcBuild)
    }

    @Serializable
    data class HeadlessMcPin(val version: String, val launchers: Map<String, Launcher>)

    @Serializable
    data class Launcher(val file: String, val sha256: String, val url: String)

    @Serializable
    data class FileEntry(val path: String, val sha256: String, val size: Long, val source: String? = null)

    fun loader(name: String): Loader = loaders[name]
        ?: throw PackageException("this pack has no $name loader (it has ${loaders.keys.joinToString()})")

    fun verify(packDir: Path): List<String> = files.mapNotNull { f ->
        val file = packDir.resolve(f.path)
        when {
            !file.isRegularFile() -> "${f.path}: missing"
            file.fileSize() != f.size -> "${f.path}: size ${file.fileSize()}, expected ${f.size}"
            sha256(file) != f.sha256 -> "${f.path}: sha256 differs from the manifest"
            else -> null
        }
    }

    fun verifyLauncher(launcher: Path, platform: Platform): String? {
        val pin = headlessmc.launchers[platform.id] ?: return "HeadlessMc ${headlessmc.version} has no launcher for $platform"
        if (!launcher.exists()) {
            val other = launcher.resolveSibling(if (platform.windows) "headlessmc" else "headlessmc.exe")
            return if (other.exists()) "this package is for another OS than $platform (download the $platform package)" else "$launcher is missing"
        }
        val actual = sha256(launcher)
        if (actual == pin.sha256) return null
        val other = headlessmc.launchers.entries.firstOrNull { it.value.sha256 == actual }?.key
        return if (other != null) "$launcher is the $other launcher; this machine is $platform (download the $platform package)"
        else "$launcher does not match the pinned HeadlessMc ${headlessmc.version} for $platform"
    }

    companion object {
        const val FORMAT = 1

        fun build(
            packDir: Path,
            modVersion: String,
            minecraft: String,
            compat: String,
            loaders: Map<String, Loader>,
            sources: Map<String, String> = emptyMap(),
            release: HeadlessMcRelease = HeadlessMcRelease.pinned,
        ): Manifest {
            val files = Files.walk(packDir).use { s -> s.filter { it.isRegularFile() }.toList() }
                .map { it.relativeTo(packDir).joinToString("/") }
                .filter { it != "manifest.json" }
                .sorted()
                .map { path ->
                    val file = packDir.resolve(path)
                    FileEntry(path, sha256(file), file.fileSize(), sources[path])
                }
            return Manifest(
                modVersion = modVersion,
                minecraft = minecraft,
                compat = compat,
                configVersion = ConfigMigrations.CURRENT,
                loaders = loaders,
                headlessmc = HeadlessMcPin(release.version, release.assets.mapValues { (_, a) -> Launcher(a.file, a.sha256, a.url) }),
                files = files,
            )
        }
    }
}
