@file:OptIn(ExperimentalPathApi::class)

package org.mindcraftce.bench

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.mindcraftce.headlessmc.digest
import java.io.IOException
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

object ServerJar {
    private const val MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()

    fun resolve(mc: String, cacheDir: Path, log: (String) -> Unit): Path {
        val loom = Path.of(System.getProperty("user.home"), ".gradle", "caches", "fabric-loom", mc)
        val loomJar = loom.resolve("minecraft-server.jar")
        if (loomJar.exists()) {
            val expected = runCatching { serverDownload(BenchJson.parseToJsonElement(loom.resolve("mojang_minecraft_info.json").readText()).jsonObject) }.getOrNull()
            if (expected == null || sha1(loomJar) == expected.second) {
                log("server: using Loom's cached $loomJar")
                return loomJar
            }
            log("server: Loom's cached jar fails its sha1 check, downloading")
        }
        val target = cacheDir.resolve("server-$mc.jar")
        val versionUrl = (fetchJson(MANIFEST)["versions"] as JsonArray).map { it.jsonObject }
            .firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == mc }
            ?.let { (it["url"] as JsonPrimitive).content }
            ?: throw IllegalStateException("Minecraft $mc is not in Mojang's version manifest")
        val (url, sha1) = serverDownload(fetchJson(versionUrl)) ?: throw IllegalStateException("Minecraft $mc has no server download")
        if (target.exists() && sha1(target) == sha1) return target
        log("server: downloading $url")
        cacheDir.createDirectories()
        val tmp = cacheDir.resolve("server-$mc.jar.part")
        http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofFile(tmp))
        val actual = sha1(tmp)
        if (actual != sha1) {
            Files.deleteIfExists(tmp)
            throw IllegalStateException("server jar sha1 mismatch: expected $sha1, got $actual")
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
        return target
    }

    private fun serverDownload(version: JsonObject): Pair<String, String>? {
        val server = (version["downloads"] as? JsonObject)?.get("server") as? JsonObject ?: return null
        return (server["url"] as JsonPrimitive).content to (server["sha1"] as JsonPrimitive).content
    }

    private fun fetchJson(url: String): JsonObject =
        BenchJson.parseToJsonElement(http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).body()).jsonObject

    fun sha1(file: Path): String = digest("SHA-1", file)
}

class NeoForgeServer(val version: String, private val install: Path, private val mods: List<Path>) {
    fun prepare(root: Path) {
        val libs = root.resolve("libraries")
        if (!Files.exists(libs, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(libs, install.resolve("libraries"))
        val modsDir = root.resolve("mods").createDirectories()
        Files.list(modsDir).use { it.toList() }.filter { it.toString().endsWith(".jar") }.forEach(Files::delete)
        mods.forEach { Files.copy(it, modsDir.resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
    }

    fun command(java: String): List<String> {
        val args = if (System.getProperty("os.name").startsWith("Windows")) "win_args.txt" else "unix_args.txt"
        return listOf(java, "-Xms1G", "-Xmx3G", "@libraries/net/neoforged/neoforge/$version/$args", "--nogui")
    }

    companion object {
        fun install(installer: Path, cacheDir: Path, java: String, mods: List<Path>, log: (String) -> Unit): NeoForgeServer {
            val version = installer.fileName.toString().removePrefix("neoforge-").removeSuffix("-installer.jar")
            val dir = cacheDir.resolve("neoforge-server-$version")
            if (!dir.resolve("libraries/net/neoforged/neoforge/$version/unix_args.txt").exists()) {
                dir.createDirectories()
                log("server: installing NeoForge $version server into $dir")
                val p = ProcessBuilder(java, "-jar", installer.toString(), "--install-server", dir.toString())
                    .directory(dir.toFile()).redirectErrorStream(true).redirectOutput(dir.resolve("install.log").toFile()).start()
                if (!p.waitFor(15, TimeUnit.MINUTES) || p.exitValue() != 0) throw IllegalStateException("NeoForge server install failed; see ${dir.resolve("install.log")}")
            }
            log("server: NeoForge $version with ${mods.size} mod(s): ${mods.joinToString { it.fileName.toString() }}")
            return NeoForgeServer(version, dir, mods)
        }
    }
}

fun freePort(): Int = ServerSocket(0).use { it.localPort }

fun portFree(port: Int): Boolean = runCatching { ServerSocket(port).use { } }.isSuccess

class VanillaServer(
    private val jar: Path,
    private val root: Path,
    private val java: String,
    val port: Int,
    private val acceptEula: Boolean,
    private val log: (String) -> Unit,
    private val neoforge: NeoForgeServer? = null,
) : AutoCloseable {
    val rconPort = freePort()
    private val rconPassword = randomToken()
    private var process: Process? = null
    private var killHook: Thread? = null
    private var consoleFile: Path? = null
    var rcon: RconClient? = null
        private set

    fun start(world: WorldSpec, levelName: String, console: Path) {
        root.createDirectories()
        val eula = root.resolve("eula.txt")
        if (acceptEula) eula.writeText("# Accepted with --accept-eula (https://aka.ms/MinecraftEULA)\neula=true\n")
        else if (!eula.exists() || !eula.readText().contains("eula=true")) {
            throw IllegalStateException("The server needs the Minecraft EULA (https://aka.ms/MinecraftEULA) accepted: pass --accept-eula")
        }
        root.resolve(levelName).takeIf { it.exists() }?.deleteRecursively()
        root.resolve("server.properties").writeText(properties(world, levelName))
        consoleFile = console
        console.parent.createDirectories()
        neoforge?.prepare(root)
        log("server: starting${neoforge?.let { " NeoForge ${it.version}" } ?: ""} on port $port (world $levelName, ${world.levelType}, seed ${world.seed ?: "random"})")
        process = ProcessBuilder(neoforge?.command(java) ?: listOf(java, "-Xms1G", "-Xmx2G", "-jar", jar.toString(), "--nogui"))
            .directory(root.toFile())
            .redirectErrorStream(true)
            .redirectOutput(console.toFile())
            .redirectInput(ProcessBuilder.Redirect.PIPE)
            .start()
        // a server started while ctrl-c cleanup runs would outlive the runner
        val p = process!!
        val hook = Thread({ if (p.isAlive) p.destroy() }, "bench-server-kill")
        try {
            Runtime.getRuntime().addShutdownHook(hook)
        } catch (e: IllegalStateException) {
            p.destroyForcibly()
            process = null
            throw IllegalStateException("the runner is shutting down")
        }
        killHook = hook
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
        while (System.nanoTime() < deadline) {
            val text = consoleText()
            if (Regex("""\]: Done \(""").containsMatchIn(text)) break
            if (process?.isAlive != true) throw IllegalStateException("server exited during startup; see $console")
            Thread.sleep(500)
        }
        if (!Regex("""\]: Done \(""").containsMatchIn(consoleText())) throw IllegalStateException("server did not start within 5 minutes; see $console")
        rcon = retry(20) { RconClient.connect("127.0.0.1", rconPort, rconPassword) }
        log("server: ready")
    }

    fun consoleText(): String = consoleFile?.takeIf { it.exists() }?.readText().orEmpty()

    fun command(cmd: String): String {
        val client = rcon ?: throw IllegalStateException("server not running")
        return try {
            client.command(cmd)
        } catch (e: IOException) {
            if (process?.isAlive != true) throw e
            log("server: RCON dropped (${e.message}), reconnecting")
            client.close()
            RconClient.connect("127.0.0.1", rconPort, rconPassword).also { rcon = it }.command(cmd)
        }
    }

    fun stop() {
        val p = process ?: return
        if (runCatching { rcon?.command("stop") }.isFailure) runCatching {
            p.outputStream.write("stop\n".toByteArray())
            p.outputStream.flush()
        }
        rcon?.close()
        rcon = null
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            log("server: did not stop in 60s, killing")
            p.destroy()
            if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroyForcibly().waitFor()
        }
        process = null
        killHook?.let { h -> runCatching { Runtime.getRuntime().removeShutdownHook(h) } }
        killHook = null
        log("server: stopped")
    }

    override fun close() = stop()

    private fun properties(world: WorldSpec, levelName: String): String = buildString {
        val props = linkedMapOf(
            "server-port" to port.toString(),
            "server-ip" to "127.0.0.1",
            "online-mode" to "false",
            "enforce-secure-profile" to "false",
            "enable-rcon" to "true",
            "rcon.port" to rconPort.toString(),
            "rcon.password" to rconPassword,
            "broadcast-rcon-to-ops" to "false",
            "spawn-protection" to "0",
            "white-list" to "false",
            "enforce-whitelist" to "false",
            "level-name" to levelName,
            "level-seed" to (world.seed ?: ""),
            "level-type" to world.levelType,
            "difficulty" to world.difficulty,
            "gamemode" to "survival",
            "max-players" to "4",
            "view-distance" to "8",
            "simulation-distance" to "8",
            "spawn-monsters" to "true",
            "generate-structures" to "true",
            "motd" to "mindcraft bench",
        )
        props.forEach { (k, v) -> append(k).append('=').append(v.replace("\\", "\\\\").replace(":", "\\:")).append('\n') }
    }
}

fun randomToken(bytes: Int = 18): String {
    val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}

fun <T> retry(times: Int, delayMs: Long = 1_000, block: () -> T): T {
    var last: Exception? = null
    repeat(times) {
        try {
            return block()
        } catch (e: Exception) {
            last = e
            Thread.sleep(delayMs)
        }
    }
    throw last!!
}
