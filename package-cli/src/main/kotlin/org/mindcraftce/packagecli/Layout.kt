package org.mindcraftce.packagecli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.mindcraftce.headlessmc.Platform
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

val PkgJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
}

class UsageException(message: String) : Exception(message)

// user-facing error, printed without stack trace
class PackageException(message: String) : Exception(message)

class Layout(home: Path) {
    val home: Path = home.toAbsolutePath().normalize()
    val pack: Path = this.home.resolve("pack")
    val manifestFile: Path = pack.resolve("manifest.json")
    val defaults: Path = pack.resolve("defaults")
    val bin: Path = this.home.resolve("bin")
    val lib: Path = this.home.resolve("lib")
    val bots: Path = this.home.resolve("bots")
    val server: Path = this.home.resolve("server")
    val hmc: Path = this.home.resolve("hmc")
    val mcDir: Path = hmc.resolve("minecraft")
    val stateFile: Path = hmc.resolve("package.json")
    val andyAuthFile: Path = hmc.resolve("andy-auth.json")
    val envFile: Path = this.home.resolve(".env")
    // shared mod knowledge and packs, passed via MINDCRAFT_LIBRARY
    val library: Path = this.home.resolve("library")
    val mods: Path = this.home.resolve("mods")

    fun launcher(platform: Platform = Platform.current()): Path = bin.resolve(platform.launcherName)

    fun bot(name: String) = BotDir(this, name)

    fun botNames(): List<String> =
        if (!bots.isDirectory()) emptyList()
        else bots.listDirectoryEntries().filter { it.resolve("bot.json").exists() }.map { it.name }.sorted()

    fun manifest(): Manifest {
        if (!manifestFile.exists()) throw PackageException("$manifestFile is missing; is ${home} an unpacked Mindcraft Unleashed package?")
        return PkgJson.decodeFromString(Manifest.serializer(), manifestFile.readText())
    }

    fun state(): PackageState =
        if (stateFile.exists()) PkgJson.decodeFromString(PackageState.serializer(), stateFile.readText()) else PackageState()

    fun saveState(state: PackageState) = writeAtomically(stateFile, PkgJson.encodeToString(PackageState.serializer(), state))

    companion object {
        val NAME = Regex("[A-Za-z0-9_]{1,16}")
    }
}

class BotDir(layout: Layout, val name: String) {
    val dir: Path = layout.bots.resolve(name)
    val meta: Path = dir.resolve("bot.json")
    val env: Path = dir.resolve(".env")
    val config: Path = dir.resolve("config/mindcraft.json")
    val profiles: Path = dir.resolve("config/profiles")
    val mods: Path = dir.resolve("mods")
    val logs: Path = dir.resolve("logs")
    val run: Path = dir.resolve("run")
    val hmcLocation: Path = layout.hmc.resolve("bots").resolve(name)
    val lock: Path = run.resolve("supervisor.lock")
    val pidFile: Path = run.resolve("supervisor.pid")
    val stateFile: Path = run.resolve("state.json")
    val stopRequest: Path = run.resolve("stop")
    val consoleLog: Path = logs.resolve("console.log")
    val supervisorLog: Path = logs.resolve("supervisor.log")
    val clientLog: Path = logs.resolve("latest.log")
    val sessions: Path = dir.resolve("mindcraft/sessions")

    fun exists() = meta.exists()

    fun meta(): BotMeta = PkgJson.decodeFromString(BotMeta.serializer(), meta.readText())

    fun saveMeta(m: BotMeta) = writeAtomically(meta, PkgJson.encodeToString(BotMeta.serializer(), m))
}

@Serializable
data class PackageState(
    val javaHome: String? = null,
    // loader -> headlessmc version string (e.g. "fabric 26.3 0.19.5")
    val installed: Map<String, String> = emptyMap(),
    val server: ServerState? = null,
)

@Serializable
data class ServerState(
    val type: String,
    val port: Int,
    val name: String = "local",
    // recorded at install so package updates don't silently change it
    val version: String? = null,
)

@Serializable
data class BotMeta(
    val name: String,
    val loader: String = "fabric",
    val memory: String = "3G",
    val offline: Boolean = false,
    val account: String? = null,
    val research: Boolean = false,
)

// fallback for servers installed before version was recorded
fun ServerState.loaderVersion(layout: Layout): String? = version ?: run {
    val dir = when (type) {
        "neoforge" -> layout.server.resolve("libraries/net/neoforged/neoforge")
        "fabric" -> layout.server.resolve("libraries/net/fabricmc/fabric-loader")
        else -> return null
    }
    if (!dir.isDirectory()) null else dir.listDirectoryEntries().filter { it.isDirectory() }.map { it.name }.maxWithOrNull(VersionRanges::compare)
}

fun writeAtomically(file: Path, text: String) {
    Files.createDirectories(file.toAbsolutePath().parent)
    val tmp = file.resolveSibling("${file.fileName}.tmp")
    tmp.writeText(text)
    try {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: AtomicMoveNotSupportedException) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
    }
}
