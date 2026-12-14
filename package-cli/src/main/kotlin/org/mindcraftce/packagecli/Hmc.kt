package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.mindcraftce.headlessmc.HeadlessMcEnv
import org.mindcraftce.headlessmc.Platform
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import java.nio.file.Files

open class Hmc(private val layout: Layout, private val platform: Platform = Platform.current(), private val echo: (String) -> Unit = ::println) {
    val launcher: Path get() = layout.launcher(platform)

    data class Output(val exit: Int, val text: String)

    fun packageEnv(): Map<String, String> = env(layout.hmc)

    fun botEnv(bot: BotDir): Map<String, String> = env(bot.hmcLocation)

    private fun env(location: Path) =
        HeadlessMcEnv.of(location = location, mcDir = layout.mcDir, javaHome = layout.state().javaHome?.let(Path::of))

    fun command(vararg args: String) = listOf(launcher.toString()) + args

    open fun run(env: Map<String, String>, vararg args: String, echo: Boolean = false, timeout: Duration = Duration.ofMinutes(20), input: String? = null): Output {
        val p = ProcessBuilder(command(*args)).directory(layout.home.toFile()).redirectErrorStream(true)
            .also { if (input == null) it.redirectInput(ProcessBuilder.Redirect.from(nullFile())) }
            .also { it.environment().putAll(env) }.start()
        if (input != null) p.outputStream.use { it.write(input.toByteArray()) }
        val text = StringBuilder()
        val reader = Thread {
            p.inputStream.bufferedReader().forEachLine { line ->
                synchronized(text) { text.appendLine(line) }
                if (echo) this.echo("  $line")
            }
        }.apply {
            isDaemon = true
            start()
        }
        if (!p.waitFor(timeout.toSeconds(), TimeUnit.SECONDS)) {
            p.descendants().forEach { it.destroyForcibly() }
            p.destroyForcibly()
            throw PackageException("headlessmc ${args.joinToString(" ")} did not finish within ${timeout.toMinutes()} min")
        }
        reader.join(5_000)
        return Output(p.exitValue(), synchronized(text) { text.toString() })
    }

    open fun interactive(env: Map<String, String>, vararg args: String): Int =
        ProcessBuilder(command(*args)).directory(layout.home.toFile()).inheritIO()
            .also { it.environment().putAll(env) }.start().waitFor()

    open fun stream(env: Map<String, String>, vararg args: String, onStart: (Process) -> Unit = {}, onLine: (String) -> Unit): Int {
        val p = ProcessBuilder(command(*args)).directory(layout.home.toFile()).redirectErrorStream(true)
            .also { it.environment().putAll(env) }.start()
        onStart(p)
        p.inputStream.bufferedReader().forEachLine(onLine)
        return p.waitFor()
    }

    fun require(env: Map<String, String>, vararg args: String, echo: Boolean = false, input: String? = null): String {
        val out = run(env, *args, echo = echo, input = input)
        if (out.exit != 0) throw PackageException("headlessmc ${args.joinToString(" ")} failed (exit ${out.exit}):\n${out.text.trim()}")
        return out.text
    }

    // without a per-bot offline account headlessmc names every offline player "Offline"
    // jline must be on so the hidden token prompt accepts piped stdin
    fun ensureOfflineAccount(bot: BotDir) {
        val env = botEnv(bot)
        if (table(require(env, "account", "-p", "offline", "list")).any { it["name"] == bot.name }) return
        require(env + ("HMC_JLINE_ENABLED" to "true"), "account", "-p", "offline", "login", input = bot.name + "\n\n\n\n\n")
        if (table(require(env, "account", "-p", "offline", "list")).none { it["name"] == bot.name })
            throw PackageException("HeadlessMc did not store an offline account named ${bot.name}")
    }

    companion object {
        fun nullFile() = File(if (Platform.current().windows) "NUL" else "/dev/null")

        // parses headlessmc fixed width tables by header column offsets so paths with spaces stay intact
        fun table(text: String): List<Map<String, String>> {
            val lines = text.lines().filter { it.isNotBlank() }
            val headerAt = lines.indexOfFirst { it.trimStart().startsWith("name ") }
            if (headerAt < 0) return emptyList()
            val header = lines[headerAt]
            val starts = Regex("\\S+").findAll(header).map { it.range.first to it.value }.toList()
            return lines.drop(headerAt + 1).map { line ->
                starts.mapIndexed { i, (start, name) ->
                    val end = if (i + 1 < starts.size) starts[i + 1].first else line.length
                    name to (if (start >= line.length) "" else line.substring(start, minOf(end, line.length)).trim())
                }.toMap()
            }.filter { row -> row["name"].let { it != null && it != "-" && it.isNotEmpty() } }
        }
    }
}

class ModApi(host: String, private val port: Int, private val authKey: String) {
    private val host = if (host == "0.0.0.0" || host == "::" || host == "[::]") "127.0.0.1" else host

    fun get(path: String): JsonObject? = runCatching {
        val req = HttpRequest.newBuilder(URI.create("http://${hostPart()}:$port$path")).timeout(Duration.ofSeconds(3))
        if (authKey.isNotBlank()) req.header("Authorization", "Bearer $authKey")
        val res = http.send(req.build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) null else PkgJson.parseToJsonElement(res.body()).jsonObject
    }.getOrNull()

    fun forward(method: String, path: String, body: ByteArray?, timeout: Duration): Triple<Int, String, ByteArray>? = runCatching {
        val req = HttpRequest.newBuilder(URI.create("http://${hostPart()}:$port$path")).timeout(timeout)
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body))
        if (body != null) req.header("Content-Type", "application/json")
        if (authKey.isNotBlank()) req.header("Authorization", "Bearer $authKey")
        val res = http.send(req.build(), HttpResponse.BodyHandlers.ofByteArray())
        Triple(res.statusCode(), res.headers().firstValue("Content-Type").orElse("application/json"), res.body())
    }.getOrNull()

    private fun hostPart() = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

    val address get() = "$host:$port"

    companion object {
        private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

        fun of(api: BotConfig.Api) = ModApi(api.bind, api.port, api.authKey)
    }
}

object Processes {
    // guards against pid reuse by checking start time
    fun find(pid: Long, startedAt: Long?): ProcessHandle? {
        val h = ProcessHandle.of(pid).orElse(null)?.takeIf { it.isAlive } ?: return null
        val actual = h.info().startInstant().orElse(null)?.toEpochMilli()
        if (startedAt != null && actual != null && abs(actual - startedAt) > 2_000) return null
        return h
    }

    fun startedAt(h: ProcessHandle): Long? = h.info().startInstant().orElse(null)?.toEpochMilli()

    fun javaDescendants(root: ProcessHandle): List<ProcessHandle> =
        root.descendants().filter { isJava(it.info().command().orElse("")) }.toList()

    fun treeRssMb(vararg rootPids: Long): Double? {
        val proc = Path.of("/proc")
        if (!Files.isDirectory(proc)) return null
        val pids = linkedSetOf<Long>()
        for (rootPid in rootPids) {
            if (rootPid <= 0L) continue
            val handle = ProcessHandle.of(rootPid).orElse(null)?.takeIf { it.isAlive } ?: continue
            pids += handle.pid()
            handle.descendants().forEach { child -> if (child.isAlive) pids += child.pid() }
        }
        if (pids.isEmpty()) return null
        var totalKb = 0L
        var found = false
        for (pid in pids) {
            val text = runCatching { Files.readString(proc.resolve(pid.toString()).resolve("status")) }.getOrNull() ?: continue
            val line = text.lineSequence().firstOrNull { it.startsWith("VmRSS:") } ?: continue
            val kb = line.substringAfter(':').trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: continue
            totalKb += kb
            found = true
        }
        return if (found) kotlin.math.round((totalKb / 1024.0) * 100.0) / 100.0 else null
    }

    fun isJava(command: String): Boolean =
        command.substringAfterLast('/').substringAfterLast('\\').lowercase() in setOf("java", "java.exe", "javaw.exe")

    // stop children before the root so the game shuts down cleanly instead of being orphaned
    fun terminateTree(root: ProcessHandle, grace: Duration = Duration.ofSeconds(40), log: (String) -> Unit = {}) {
        val below = root.descendants().toList().reversed()
        below.forEach { it.destroy() }
        waitGone(below, grace)
        below.filter { it.isAlive }.forEach {
            log("pid ${it.pid()} ignored the stop request, killing it")
            it.destroyForcibly()
        }
        if (root.isAlive) {
            root.destroy()
            waitGone(listOf(root), Duration.ofSeconds(10))
            if (root.isAlive) root.destroyForcibly()
        }
    }

    private fun waitGone(hs: List<ProcessHandle>, max: Duration) {
        val deadline = System.nanoTime() + max.toNanos()
        while (hs.any { it.isAlive } && System.nanoTime() < deadline) Thread.sleep(200)
    }

    fun javaExecutable(): Path =
        Path.of(System.getProperty("java.home"), "bin", if (Platform.current().windows) "java.exe" else "java")

    fun selfCommand(layout: Layout, vararg args: String, detached: Boolean = false): List<String> {
        val javaBin = Path.of(System.getProperty("java.home"), "bin")
        val windows = Platform.current().windows
        val java = when {
            windows && detached && javaBin.resolve("javaw.exe").toFile().exists() -> javaBin.resolve("javaw.exe")
            windows -> javaBin.resolve("java.exe")
            else -> javaBin.resolve("java")
        }
        val cmd = listOf(java.toString(), "-Xmx128m", "-Dmindcraft.home=${layout.home}", "-cp", System.getProperty("java.class.path"), MAIN) + args
        val setsid = listOf("/usr/bin/setsid", "/bin/setsid").map(::File).firstOrNull { it.canExecute() }
        return if (detached && !windows && setsid != null) listOf(setsid.path) + cmd else cmd
    }

    fun spawnDetached(cmd: List<String>, dir: Path, output: Path): Process {
        output.parent.toFile().mkdirs()
        return ProcessBuilder(cmd).directory(dir.toFile())
            .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
            .start()
    }

    const val MAIN = "org.mindcraftce.packagecli.MainKt"
}
