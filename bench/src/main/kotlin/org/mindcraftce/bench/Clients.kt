@file:OptIn(ExperimentalPathApi::class)

package org.mindcraftce.bench

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.headlessmc.HeadlessMcEnv
import org.mindcraftce.headlessmc.HeadlessMcRelease
import org.mindcraftce.headlessmc.JavaHomes
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.headlessmc.sha256
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyTo
import kotlin.io.path.deleteRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

interface BotClient {
    val apiPort: Int
    val apiToken: String
    val modelLabel: String
    val gameDir: Path
    fun prepare()
    fun launch(overrides: Map<String, Any?>, serverPort: Int)
    fun isRunning(): Boolean
    fun stop()
    fun logFiles(): Map<String, Path>
    fun clearWorldCaches()
    fun restore()
}

const val LLM_RECORDING = "mindcraft/bench-llm.jsonl"

object ConfigPatch {
    fun apply(original: JsonObject, serverPort: Int, apiPort: Int, apiToken: String, model: String?, overrides: Map<String, Any?>): JsonObject {
        var c = original
        c = c.set("server.address", JsonPrimitive("127.0.0.1"))
        c = c.set("server.port", JsonPrimitive(serverPort))
        c = c.set("server.autoConnect", JsonPrimitive(true))
        c = c.set("server.autoReconnect", JsonPrimitive(true))
        c = c.set("api.enabled", JsonPrimitive(true))
        c = c.set("api.bindAddress", JsonPrimitive("127.0.0.1"))
        c = c.set("api.port", JsonPrimitive(apiPort))
        c = c.set("api.authKey", JsonPrimitive(apiToken))
        c = c.set("behavior.greetOnJoin", JsonPrimitive(false))
        if (model != null) {
            c = c.set("llm.model", JsonPrimitive(model))
            for (agent in listOf("taskLlm", "rpLlm")) if (c[agent] is JsonObject) c = c.set("$agent.model", JsonPrimitive(model))
        }
        for ((path, value) in overrides) c = c.set(path, scalar(value))
        // The loopback server can share an address with a real save in the Prism profile.
        // Leave legacy file backups in place for clients predating per-world storage.
        return c.set("server.persistAgentState", JsonPrimitive(false))
    }

    fun JsonObject.set(path: String, value: JsonElement): JsonObject {
        val key = path.substringBefore('.')
        if ('.' !in path) return JsonObject(this + (key to value))
        val child = this[key] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(this + (key to child.set(path.substringAfter('.'), value)))
    }

    fun scalar(value: Any?): JsonElement = when (value) {
        null, "null", "~" -> JsonNull
        is String -> value.toBooleanStrictOrNull()?.let(::JsonPrimitive)
            ?: value.toLongOrNull()?.let(::JsonPrimitive)
            ?: value.toDoubleOrNull()?.let(::JsonPrimitive)
            ?: JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }
}

object Gradle {
    fun deployArgs(loader: String, mc: String, modsDir: Path): List<String> = when (loader) {
        "neoforge" -> listOf(":neoforge:copyToMods", "-Pmc=$mc", "-PneoModsDir=$modsDir")
        else -> listOf(":fabric:copyToMods", "-Pmc=$mc", "-PmodsDir=$modsDir")
    }

    fun run(repo: Path, log: (String) -> Unit, vararg args: String) {
        val cmd = listOf(repo.resolve("gradlew").toString(), "--console=plain", "-q") + args
        log("gradle: ${args.joinToString(" ")}")
        val p = ProcessBuilder(cmd).directory(repo.toFile()).inheritIO().start()
        if (p.waitFor() != 0) throw IllegalStateException("gradle ${args.joinToString(" ")} failed (exit ${p.exitValue()})")
    }
}

fun gameProcesses(gameDir: Path): List<ProcessHandle> {
    val real = runCatching { gameDir.toRealPath() }.getOrDefault(gameDir)
    return ProcessHandle.allProcesses().toList().filter { ph ->
        val info = ph.info()
        val command = info.command().orElse("")
        if (!command.endsWith("java") && !command.endsWith("javaw")) return@filter false
        val cwd = runCatching { Files.readSymbolicLink(Path.of("/proc/${ph.pid()}/cwd")) }.getOrNull()
        cwd == real || info.arguments().orElse(emptyArray()).any { it.contains(real.toString()) }
    }
}

fun terminate(processes: List<ProcessHandle>, log: (String) -> Unit, graceSeconds: Long = 40) {
    if (processes.isEmpty()) return
    processes.forEach { it.destroy() }
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(graceSeconds)
    while (processes.any { it.isAlive } && System.nanoTime() < deadline) Thread.sleep(250)
    processes.filter { it.isAlive }.forEach {
        log("client: pid ${it.pid()} ignored SIGTERM, killing")
        it.destroyForcibly()
    }
}

class PrismClient(
    private val instance: String,
    prismDir: Path,
    private val repo: Path,
    private val mc: String,
    private val loader: String,
    private val model: String?,
    private val deploy: Boolean,
    serverPort: Int,
    private val log: (String) -> Unit,
) : BotClient {
    private val instanceDir = prismDir.resolve("instances").resolve(instance)
    override val gameDir: Path = listOf("minecraft", ".minecraft").map(instanceDir::resolve).firstOrNull { it.isDirectory() } ?: instanceDir.resolve("minecraft")
    private val configFile = gameDir.resolve("config/mindcraft.json")
    private val configBackup = gameDir.resolve("config/mindcraft.json.bench-backup")
    private val stateFile = gameDir.resolve("mindcraft/bot-state.json")
    private val stateBackup = gameDir.resolve("mindcraft/bot-state.json.bench-backup")
    private val stateAbsent = gameDir.resolve("mindcraft/bot-state.json.bench-absent")
    // baritone caches chunks per server address so each new world would get the last one's
    private val baritoneCache = gameDir.resolve("baritone/127.0.0.1:$serverPort")
    private val baritoneBackup = gameDir.resolve("baritone/127.0.0.1:$serverPort.bench-backup")
    private var originalConfig: ByteArray? = null
    private var originalSha: String? = null
    private var originalState: ByteArray? = null
    private var hadState = false
    @Volatile private var restored = true

    override val apiPort = freePort()
    override val apiToken = randomToken()
    override var modelLabel = model ?: "(instance default)"
        private set

    override fun prepare() {
        if (!instanceDir.isDirectory()) throw IllegalStateException("Prism instance '$instance' not found at $instanceDir")
        recoverStaleBackups()
        if (gameProcesses(gameDir).isNotEmpty()) throw IllegalStateException("instance '$instance' is running; quit Minecraft first")
        instanceMcVersion()?.let { if (it != mc) throw IllegalStateException("instance '$instance' is Minecraft $it, not $mc (pass --mc $it or another --instance)") }
        if (!configFile.exists()) throw IllegalStateException("$configFile not found; launch the instance once so the mod writes its config")
        if (deploy) Gradle.run(repo, log, *Gradle.deployArgs(loader, mc, gameDir.resolve("mods")).toTypedArray())

        val bytes = configFile.readBytes()
        val original = BenchJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
        if (model == null) ((original["llm"] as? JsonObject)?.get("model") as? JsonPrimitive)?.contentOrNull?.let { modelLabel = it }
        originalConfig = bytes
        originalSha = sha256(bytes)
        Files.write(configBackup, bytes)
        hadState = stateFile.exists()
        if (hadState) {
            originalState = stateFile.readBytes()
            Files.copy(stateFile, stateBackup, StandardCopyOption.REPLACE_EXISTING)
        } else {
            stateAbsent.parent.createDirectories()
            stateAbsent.writeText("")
        }
        if (baritoneCache.exists()) Files.move(baritoneCache, baritoneBackup)
        restored = false
        log("client: prism instance '$instance' ready (config backed up, sha256 ${originalSha!!.take(12)}...)")
    }

    override fun launch(overrides: Map<String, Any?>, serverPort: Int) {
        val original = BenchJson.parseToJsonElement(originalConfig!!.toString(Charsets.UTF_8)).jsonObject
        val patched = ConfigPatch.apply(original, serverPort, apiPort, apiToken, model, overrides)
        configFile.writeText(BenchJson.encodeToString(JsonObject.serializer(), patched))
        stateFile.deleteIfExists()
        baritoneCache.deleteRecursively()
        log("client: prismlauncher --launch $instance")
        val p = ProcessBuilder("prismlauncher", "--launch", instance)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        // if prism already runs this just signals it, otherwise it spawns the gui
        p.waitFor(15, TimeUnit.SECONDS)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
        while (gameProcesses(gameDir).isEmpty()) {
            if (System.nanoTime() > deadline) throw IllegalStateException("the game did not start within 120s")
            Thread.sleep(500)
        }
    }

    override fun isRunning() = gameProcesses(gameDir).isNotEmpty()

    override fun stop() {
        val ps = gameProcesses(gameDir)
        if (ps.isEmpty()) return
        log("client: stopping (SIGTERM pid ${ps.joinToString { it.pid().toString() }})")
        terminate(ps, log)
    }

    override fun logFiles() = mapOf("client.log" to gameDir.resolve("logs/latest.log"))

    override fun clearWorldCaches() = baritoneCache.deleteRecursively()

    @Synchronized
    override fun restore() {
        if (restored) return
        stop()
        originalConfig?.let { bytes ->
            configFile.writeBytes(bytes)
            val now = sha256(configFile.readBytes())
            if (now != originalSha) throw IllegalStateException("restored $configFile does not match its backup (kept at $configBackup)")
            configBackup.deleteIfExists()
        }
        if (hadState) originalState?.let { stateFile.writeBytes(it) } else stateFile.deleteIfExists()
        stateBackup.deleteIfExists()
        stateAbsent.deleteIfExists()
        gameDir.resolve(LLM_RECORDING).deleteIfExists()
        baritoneCache.deleteRecursively()
        if (baritoneBackup.exists()) Files.move(baritoneBackup, baritoneCache)
        restored = true
        log("client: instance config and bot state restored (sha256 ${originalSha?.take(12)}... verified)")
    }

    private fun recoverStaleBackups() {
        if (configBackup.exists()) {
            if (gameProcesses(gameDir).isNotEmpty()) throw IllegalStateException("instance '$instance' is running with a bench config; quit it first")
            Files.move(configBackup, configFile, StandardCopyOption.REPLACE_EXISTING)
            log("client: restored $configFile from an interrupted run")
        }
        if (stateBackup.exists()) Files.move(stateBackup, stateFile, StandardCopyOption.REPLACE_EXISTING)
        else if (stateAbsent.exists()) stateFile.deleteIfExists()
        stateAbsent.deleteIfExists()
        if (baritoneBackup.exists()) {
            baritoneCache.deleteRecursively()
            Files.move(baritoneBackup, baritoneCache)
        }
    }

    private fun instanceMcVersion(): String? = runCatching {
        val pack = BenchJson.parseToJsonElement(instanceDir.resolve("mmc-pack.json").readText()).jsonObject
        (pack["components"] as JsonArray).map { it.jsonObject }
            .first { (it["uid"] as JsonPrimitive).content == "net.minecraft" }["version"].let { (it as JsonPrimitive).content }
    }.getOrNull()
}

class HeadlessMcClient(
    val index: Int,
    private val mc: String,
    private val loader: String,
    runDir: Path,
    private val packDir: Path,
    private val model: String?,
    private val provider: String,
    private val apiKeyEnv: String,
    private val launcherOverride: Path?,
    private val log: (String) -> Unit,
) : BotClient {
    override val gameDir: Path = runDir.resolve("client-$index")
    val offlineName = "bot$index"
    private val cacheDir = Path.of(System.getProperty("user.home"), ".cache", "mindcraft-bench")
    private var launcher: Path? = null
    private var process: Process? = null
    private val consoleFile = gameDir.resolve("console.log")

    override val apiPort = freePort()
    override val apiToken = randomToken()
    override val modelLabel get() = model ?: DEFAULT_MODEL

    override fun prepare() {
        checkCi(apiKeyEnv)
        launcher = launcherOverride ?: ensureLauncher()
        val mods = gameDir.resolve("mods").createDirectories()
        packDir.listDirectoryEntries("*.jar").forEach { it.copyTo(mods.resolve(it.name), overwrite = true) }
        gameDir.resolve("options.txt").writeText("pauseOnLostFocus:false\nonboardAccessibility:false\nnarrator:0\n")
    }

    override fun launch(overrides: Map<String, Any?>, serverPort: Int) {
        gameDir.resolve("config").createDirectories().resolve("mindcraft.json")
            .writeText(BenchJson.encodeToString(JsonObject.serializer(), config(serverPort, overrides)))
        gameDir.resolve("mindcraft/bot-state.json").deleteIfExists()
        clearWorldCaches()
        val cmd = launchCommand(launcher.toString(), loader, mc)
        log("client: ${cmd.drop(1).joinToString(" ")} as $offlineName")
        process = ProcessBuilder(cmd)
            .directory(gameDir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(consoleFile.toFile()))
            .also { it.environment().putAll(environment(gameDir, cacheDir, offlineName)) }
            .start()
    }

    fun config(serverPort: Int, overrides: Map<String, Any?>): JsonObject {
        val base = buildJsonObject {
            putJsonObject("llm") {
                put("provider", provider)
                put("model", model ?: DEFAULT_MODEL)
                put("apiKey", "env:$apiKeyEnv")
            }
            putJsonObject("vision") { put("source", "raycast") }
        }
        return ConfigPatch.apply(base, serverPort, apiPort, apiToken, null, overrides)
    }

    override fun isRunning() = process?.isAlive == true

    override fun stop() {
        val p = process ?: return
        val tree = p.toHandle().descendants().toList() + p.toHandle()
        log("client: stopping headlessmc $offlineName (${tree.size} processes)")
        terminate(tree.filter { it.isAlive }, log)
        process = null
    }

    override fun logFiles() = mapOf("client-console.log" to consoleFile, "client.log" to gameDir.resolve("logs/latest.log"))

    override fun clearWorldCaches() = gameDir.resolve("baritone").deleteRecursively()

    override fun restore() = stop()

    private fun ensureLauncher(): Path {
        val platform = Platform.current()
        if (platform.id != "linux-x64") throw IllegalStateException("the bench runs HeadlessMc on linux-x64 (CI); pass --hmc <launcher> on $platform")
        return HeadlessMcRelease.pinned.ensureLauncher(cacheDir.resolve("headlessmc"), platform) { log("client: $it") }
    }

    companion object {
        val loaders = setOf("fabric", "neoforge")

        fun launchCommand(launcher: String, loader: String, mc: String) =
            listOf(launcher, "launch", "--headless", "--offline", loader, mc)

        fun environment(gameDir: Path, cacheDir: Path, offlineName: String) =
            HeadlessMcEnv.of(mcDir = cacheDir.resolve("minecraft"), gameDir = gameDir, javaHome = gameJava()) + ("HMC_OFFLINE_USERNAME" to offlineName)

        // skip graalvm jdks (neoforge rejects the scripting jar on them), null lets headlessmc pick
        fun gameJava(): Path? = Path.of(System.getProperty("java.home")).takeIf { Runtime.version().feature() >= 25 && !JavaHomes.bundlesGraalSdk(it) }

        fun checkCi(apiKeyEnv: String) {
            if (System.getenv("CI") != "true") {
                throw IllegalStateException("--client headlessmc uses an offline account, which HeadlessMc allows only in CI/CD (set CI=true there); use --client prism locally")
            }
            if (System.getenv(apiKeyEnv).isNullOrBlank()) throw IllegalStateException("$apiKeyEnv is not set; the generated config reads the LLM key from it")
        }

        fun buildPack(repo: Path, mc: String, loader: String, dest: Path, log: (String) -> Unit) {
            dest.createDirectories()
            val packTask = if (loader == "neoforge") ":bench:packNeoforge" else ":bench:pack"
            Gradle.run(repo, log, *(Gradle.deployArgs(loader, mc, dest) + packTask).toTypedArray())
            val pack = repo.resolve("bench/build/pack/$mc" + if (loader == "neoforge") "-neoforge" else "")
            pack.listDirectoryEntries("*.jar").forEach { it.copyTo(dest.resolve(it.name), overwrite = true) }
        }

        const val DEFAULT_MODEL = "openai/gpt-6-luna"
    }
}

