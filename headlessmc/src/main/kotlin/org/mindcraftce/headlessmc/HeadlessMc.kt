package org.mindcraftce.headlessmc

import java.nio.file.Path
import java.util.Properties

data class Platform(val os: String, val arch: String) {
    val id get() = "$os-$arch"
    val windows get() = os == "windows"
    val launcherName get() = if (windows) "headlessmc.exe" else "headlessmc"

    override fun toString() = id

    companion object {
        fun parse(id: String): Platform {
            val os = id.substringBefore('-')
            val arch = id.substringAfter('-', "")
            require(arch.isNotEmpty()) { "platform '$id' is not <os>-<arch>" }
            return Platform(os, arch)
        }

        fun current(osName: String = System.getProperty("os.name"), osArch: String = System.getProperty("os.arch")): Platform {
            val n = osName.lowercase()
            val os = when {
                n.contains("win") -> "windows"
                n.contains("mac") || n.contains("darwin") -> "macos"
                else -> "linux"
            }
            val arch = when (osArch.lowercase()) {
                "amd64", "x86_64", "x64" -> "x64"
                "aarch64", "arm64" -> "arm64"
                else -> osArch.lowercase()
            }
            return Platform(os, arch)
        }
    }
}

class HeadlessMcRelease(val version: String, val assets: Map<String, Asset>) {
    data class Asset(val platform: String, val file: String, val sha256: String, val url: String)

    fun asset(platform: Platform): Asset = assets[platform.id]
        ?: throw IllegalStateException("HeadlessMc $version has no launcher for ${platform.id} (pinned: ${assets.keys.joinToString()})")

    fun ensureLauncher(dir: Path, platform: Platform, log: (String) -> Unit = {}): Path {
        val a = asset(platform)
        val file = Downloads.verified(a.url, a.sha256, dir.resolve(version).resolve(a.file), log)
        file.toFile().setExecutable(true)
        return file
    }

    companion object {
        val pinned: HeadlessMcRelease by lazy {
            val props = Properties()
            val stream = HeadlessMcRelease::class.java.getResourceAsStream("headlessmc.properties")
                ?: throw IllegalStateException("headlessmc.properties is missing from the classpath")
            stream.use { props.load(it) }
            parse(props)
        }

        fun parse(props: Properties): HeadlessMcRelease {
            val version = props.getProperty("version") ?: throw IllegalStateException("headlessmc.properties has no version")
            val assets = props.stringPropertyNames().filter { it != "version" }.associateWith { platform ->
                val (file, sha) = props.getProperty(platform).split(':', limit = 2)
                Asset(platform, file, sha, "https://github.com/headlesshq/headlessmc/releases/download/$version/$file")
            }
            return HeadlessMcRelease(version, assets.toSortedMap())
        }
    }
}

object HeadlessMcEnv {
    fun of(location: Path? = null, mcDir: Path? = null, gameDir: Path? = null, javaHome: Path? = null): Map<String, String> = buildMap {
        location?.let { put("HMC_FILES_LOCATION", it.toString()) }
        mcDir?.let { put("HMC_FILES_MC", it.toString()) }
        gameDir?.let { put("HMC_FILES_GAME", it.toString()) }
        javaHome?.let { put("HMC_JAVA_VERSIONS", listItem(it.toString())) }
        put("HMC_JLINE_ENABLED", "false")
    }

    // headlessmc list props split on commas and treat backslashes as escapes
    fun listItem(path: String): String = path.replace('\\', '/').replace(",", "\\,")
}

object JavaHomes {
    // graalvm jdks ship org.graalvm.word in boot modules, which clashes with the shaded graal sdk under neoforge
    fun bundlesGraalSdk(home: Path): Boolean = runCatching {
        home.resolve("release").toFile().readLines().firstOrNull { it.startsWith("MODULES=") }?.contains("org.graalvm.word") == true
    }.getOrDefault(false)
}
