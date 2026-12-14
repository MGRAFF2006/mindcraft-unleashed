package org.mindcraftce.packagecli

import kotlinx.serialization.json.jsonObject
import org.mindcraftce.headlessmc.sha256
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

class Launch(val command: List<String>, val env: Map<String, String>, val api: BotConfig.Api, val warnings: List<String>) {
    companion object {
        fun variables(layout: Layout, bot: BotDir, base: Map<String, String> = System.getenv()): Map<String, String> =
            AcpAgents.withPath(layout, base + DotEnv.read(layout.envFile) + DotEnv.read(bot.env))

        fun api(layout: Layout, bot: BotDir): BotConfig.Api {
            val vars = variables(layout, bot)
            return BotConfig.api(readConfig(bot), vars::get)
        }

        fun readConfig(bot: BotDir) = try {
            PkgJson.parseToJsonElement(bot.config.readText()).jsonObject
        } catch (e: Exception) {
            throw PackageException("${bot.config}: ${e.message}")
        }

        fun prepare(layout: Layout, bot: BotDir, ci: Boolean = System.getenv("CI") == "true"): Launch {
            if (!bot.exists()) throw PackageException("no bot named '${bot.name}' (mindcraft bot add ${bot.name})")
            val meta = bot.meta()
            val manifest = layout.manifest()
            val state = layout.state()
            if (state.javaHome == null || meta.loader !in state.installed) throw PackageException("run `mindcraft setup` first")
            if (meta.offline && !ci) throw PackageException("${bot.name} uses an offline account, which HeadlessMc allows only in CI/CD pipelines (CI=true)")
            if (!meta.offline && meta.account == null) throw PackageException("${bot.name} has no Minecraft account yet: mindcraft bot login ${bot.name}")
            val warnings = mutableListOf<String>()
            for (f in listOf(layout.envFile, bot.env)) if (f.exists() && DotEnv.isPrivate(f) == false) {
                DotEnv.restrict(f)
                warnings += "$f was readable by others; set to owner-only (600)"
            }
            val vars = variables(layout, bot)
            val api = BotConfig.api(readConfig(bot), vars::get)
            BotConfig.bindProblem(api)?.let { throw PackageException("${bot.name}: $it") }
            if (!api.enabled) warnings += "${bot.name}: api.enabled is false; the supervisor cannot check its health and will restart it after 3 min"
            syncMods(layout, bot, manifest, meta.loader)
            if (meta.research) syncPlayingMods(layout, bot)
            // fail startup on incompatible mods instead of silently running without them
            try {
                ModLibrary(layout, { warnings += "${bot.name}: $it" }).sync(bot.dir, meta.loader, ModTarget.Bot(bot.name))
            } catch (e: PackageException) {
                throw e
            } catch (e: Exception) {
                warnings += "${bot.name}: its mods could not be placed: ${e.message}"
            }
            val hmc = Hmc(layout)
            if (meta.offline) hmc.ensureOfflineAccount(bot)
            val env = mapOf("MINDCRAFT_LIBRARY" to layout.library.toString()) + vars + loopbackHost(vars) + hmc.botEnv(bot)
            return Launch(hmc.command(*hmcArgs(meta.name, meta.offline).toTypedArray()), env, api, warnings)
        }

        // force 127.0.0.1 for localhost, neoforge resolves localhost to ipv6 (::1) while local servers bind ipv4
        fun loopbackHost(vars: Map<String, String>): Map<String, String> {
            val host = vars["MC_SERVER_HOST"]
            return if (host.isNullOrBlank() || host.equals("localhost", ignoreCase = true)) mapOf("MC_SERVER_HOST" to "127.0.0.1") else emptyMap()
        }

        fun hmcArgs(name: String, offline: Boolean): List<String> = buildList {
            add("profile")
            add("launch")
            add("--headless")
            if (offline) add("--offline")
            add(name)
        }

        const val PACK_RECORD = ".mindcraft-pack"

        fun syncMods(layout: Layout, bot: BotDir, manifest: Manifest, loader: String) {
            val dir = manifest.loader(loader).mods
            val wanted = manifest.files.filter { it.path.startsWith("$dir/") && it.path.endsWith(".jar") }
            Files.createDirectories(bot.mods)
            val record = bot.mods.resolve(PACK_RECORD)
            val before = if (record.exists()) record.readLines().filter { it.isNotBlank() }.toSet() else emptySet()
            val names = wanted.map { it.path.substringAfterLast('/') }.toSet()
            for (f in wanted) {
                val target = bot.mods.resolve(f.path.substringAfterLast('/'))
                if (target.isRegularFile() && target.fileSize() == f.size && sha256(target) == f.sha256) continue
                val tmp = target.resolveSibling("${target.name}.tmp")
                Files.copy(layout.pack.resolve(f.path), tmp, StandardCopyOption.REPLACE_EXISTING)
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            val stale = before - names
            stale.forEach { bot.mods.resolve(it).deleteIfExists() }
            bot.mods.listDirectoryEntries("mindcraft-unleashed*.jar").filter { it.name !in names }.forEach { it.deleteIfExists() }
            record.writeText(names.sorted().joinToString("\n", postfix = "\n"))
        }

        private const val COPIED = ".mindcraft-research"

        fun syncPlayingMods(layout: Layout, research: BotDir) {
            val loader = research.meta().loader
            Files.createDirectories(research.mods)
            val record = research.mods.resolve(COPIED)
            val before = if (record.exists()) record.readLines().filter { it.isNotBlank() }.toSet() else emptySet()
            val wanted = LinkedHashMap<String, Path>()
            for (name in layout.botNames()) {
                val other = layout.bot(name)
                val m = runCatching { other.meta() }.getOrNull() ?: continue
                if (m.research || m.loader != loader || !other.mods.isDirectory()) continue
                val placed = listOf(PACK_RECORD, ModLibrary.PLACED).flatMap { r -> other.mods.resolve(r).let { if (it.exists()) it.readLines() else emptyList() } }.toSet()
                other.mods.listDirectoryEntries("*.jar")
                    .filter { it.name !in placed && !it.name.startsWith("mindcraft-unleashed") }
                    .forEach { wanted.putIfAbsent(it.name, it) }
            }
            for ((name, src) in wanted) {
                val target = research.mods.resolve(name)
                if (target.isRegularFile() && target.fileSize() == src.fileSize()) continue
                val tmp = target.resolveSibling("$name.tmp")
                Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING)
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
            (before - wanted.keys).forEach { research.mods.resolve(it).deleteIfExists() }
            record.writeText(wanted.keys.sorted().joinToString("\n", postfix = "\n"))
        }

        // scales the initial heap so small -Xmx never fails with Xms > Xmx under zgc
        fun vmArgs(memory: String): String {
            val mb = memoryMb(memory)
            val xms = when {
                mb == null -> "512M"
                mb <= 256 -> "${mb}M"
                mb <= 1024 -> "256M"
                else -> "512M"
            }
            return "-Xms$xms -Xmx$memory -XX:+UseCompactObjectHeaders -XX:+UseStringDeduplication -XX:+UseZGC"
        }

        fun memoryMb(m: String): Int? {
            if (!isValidMemory(m)) return null
            val n = m.dropLast(1).toIntOrNull() ?: return null
            return if (m.last() == 'G' || m.last() == 'g') n * 1024 else n
        }

        fun isValidMemory(m: String) = m.matches(Regex("[1-9][0-9]*[MmGg]"))

        fun copyIfAbsent(from: Path, to: Path) {
            if (to.exists()) return
            Files.createDirectories(to.toAbsolutePath().parent)
            Files.copy(from, to)
        }
    }
}
