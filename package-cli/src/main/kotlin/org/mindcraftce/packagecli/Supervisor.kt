package org.mindcraftce.packagecli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText

@Serializable
data class RunState(
    // starting, running, backoff, stopped or failed
    val state: String,
    val reason: String? = null,
    val supervisorPid: Long? = null,
    val launcherPid: Long? = null,
    val launcherStartedAt: Long? = null,
    val restarts: Int = 0,
    val failures: Int = 0,
    val lastExit: Int? = null,
    val since: String = Instant.now().toString(),
    val nextRestartAt: String? = null,
)

class SupervisorLock private constructor(private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
    override fun close() {
        runCatching { lock.release() }
        channel.close()
    }

    companion object {
        fun acquire(file: Path): SupervisorLock? {
            Files.createDirectories(file.toAbsolutePath().parent)
            val ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = try {
                ch.tryLock()
            } catch (e: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                ch.close()
                return null
            }
            return SupervisorLock(ch, lock)
        }

        fun held(file: Path): Boolean {
            if (!file.exists()) return false
            val l = acquire(file) ?: return true
            l.close()
            return false
        }
    }
}

fun lastLogLine(file: Path): String? = runCatching {
    Files.newByteChannel(file).use { ch ->
        val size = ch.size()
        ch.position(maxOf(0L, size - 8192))
        val buf = ByteBuffer.allocate(minOf(size, 8192L).toInt())
        while (buf.hasRemaining() && ch.read(buf) > 0) {}
        String(buf.array(), 0, buf.position(), Charsets.UTF_8).lines().lastOrNull { it.isNotBlank() }?.trim()?.take(200)
    }
}.getOrNull()

fun readRunState(file: Path): RunState? =
    if (file.exists()) runCatching { PkgJson.decodeFromString(RunState.serializer(), file.readText()) }.getOrNull() else null

class Supervisor(private val layout: Layout, private val bot: BotDir) {
    private val log = RotatingLog(bot.supervisorLog)
    private val console = RotatingLog(bot.consoleLog)
    private val policy = RestartPolicy()
    @Volatile private var child: Process? = null
    @Volatile private var finished = false
    private var state = RunState("starting", supervisorPid = ProcessHandle.current().pid())

    fun run(): Int {
        val lock = SupervisorLock.acquire(bot.lock) ?: run {
            System.err.println("${bot.name} is already supervised")
            return 3
        }
        lock.use {
            Files.writeString(bot.pidFile, "${ProcessHandle.current().pid()}\n")
            bot.stopRequest.deleteIfExists()
            Runtime.getRuntime().addShutdownHook(Thread({ onShutdown() }, "supervisor-shutdown"))
            log.line("supervisor started (pid ${ProcessHandle.current().pid()})")
            return try {
                loop()
            } catch (e: Exception) {
                log.line("supervisor failed: $e")
                update(state.copy(state = "failed", reason = e.message ?: e.toString()))
                1
            } finally {
                finished = true
                bot.pidFile.deleteIfExists()
                console.close()
                log.close()
            }
        }
    }

    private fun loop(): Int {
        var restarts = 0
        while (true) {
            val launch = try {
                Launch.prepare(layout, bot)
            } catch (e: PackageException) {
                log.line("cannot launch: ${e.message}")
                update(state.copy(state = "failed", reason = e.message))
                return 2
            }
            launch.warnings.forEach { log.line("warning: $it") }
            val end = runOnce(launch, restarts)
            log.line("game ended: exit ${end.exitCode}, up ${end.uptime.toSeconds()} s" +
                (if (end.unhealthy != null) ", ${end.unhealthy}" else "") + (if (end.stopRequested) ", stop requested" else ""))
            when (val d = policy.onEnd(end)) {
                is RestartPolicy.Decision.Stop -> {
                    update(state.copy(state = "stopped", reason = d.reason, lastExit = end.exitCode, launcherPid = null, nextRestartAt = null))
                    log.line(d.reason)
                    return 0
                }
                is RestartPolicy.Decision.GiveUp -> {
                    val why = "gave up after ${d.failures} failed starts" + (end.unhealthy?.let { " (last: $it)" } ?: " (last exit ${end.exitCode})")
                    update(state.copy(state = "failed", reason = why, lastExit = end.exitCode, failures = d.failures, launcherPid = null, nextRestartAt = null))
                    log.line(why)
                    return 1
                }
                is RestartPolicy.Decision.Restart -> {
                    val at = Instant.now().plus(d.delay)
                    val why = end.unhealthy ?: "exit ${end.exitCode}"
                    update(state.copy(state = "backoff", reason = "restart ${d.failure} in ${d.delay.toSeconds()} s after $why",
                        lastExit = end.exitCode, failures = d.failure, launcherPid = null, nextRestartAt = at.toString()))
                    log.line("restarting in ${d.delay.toSeconds()} s (failure ${d.failure})")
                    if (waitForStop(d.delay)) {
                        update(state.copy(state = "stopped", reason = "stopped on request", nextRestartAt = null))
                        return 0
                    }
                    restarts++
                }
            }
        }
    }

    private fun runOnce(launch: Launch, restarts: Int): RunEnd {
        val started = Instant.now()
        log.line("launching: ${launch.command.drop(1).joinToString(" ")}")
        val p = ProcessBuilder(launch.command)
            .directory(bot.dir.toFile())
            .redirectErrorStream(true)
            .also {
                it.environment().clear()
                it.environment().putAll(launch.env)
            }
            .start()
        child = p
        val pump = Thread({ runCatching { p.inputStream.copyTo(console.stream()) } }, "console").apply {
            isDaemon = true
            start()
        }
        update(RunState("starting", supervisorPid = ProcessHandle.current().pid(), launcherPid = p.pid(),
            launcherStartedAt = Processes.startedAt(p.toHandle()), restarts = restarts, failures = policy.failures))
        val api = ModApi.of(launch.api)
        val health = HealthWatch(started)
        var healthy = false
        var stop = false
        var unhealthy: String? = null
        var nextCheck = Instant.now()
        var progressAt: Instant? = null
        var logSizes = emptyList<Long>()
        while (p.isAlive) {
            if (bot.stopRequest.exists()) {
                stop = true
                log.line("stop requested")
                Processes.terminateTree(p.toHandle(), log = log::line)
                break
            }
            val now = Instant.now()
            if (!healthy && now >= nextCheck) {
                nextCheck = now.plusSeconds(5)
                val game = Processes.javaDescendants(p.toHandle()).isNotEmpty()
                val connected = game && (api.get("/api/status")?.get("connected") as? JsonPrimitive)?.booleanOrNull == true
                // growth of latest.log or console.log counts as startup progress
                val sizes = listOf(bot.clientLog, bot.consoleLog).map { runCatching { Files.size(it) }.getOrDefault(-1L) }
                if (sizes != logSizes) {
                    logSizes = sizes
                    progressAt = now
                }
                when (val v = health.observe(now, game, connected, progressAt)) {
                    HealthWatch.Verdict.Healthy -> {
                        healthy = true
                        log.line("healthy: connected (API ${api.address})")
                        update(state.copy(state = "running", reason = null, since = now.toString()))
                    }
                    is HealthWatch.Verdict.Unhealthy -> {
                        unhealthy = v.reason + (lastLogLine(bot.clientLog)?.let { "; last log line: $it" } ?: "")
                        log.line("unhealthy: ${v.reason}; stopping it")
                        Processes.terminateTree(p.toHandle(), log = log::line)
                        break
                    }
                    HealthWatch.Verdict.Waiting -> {}
                }
            }
            Thread.sleep(500)
        }
        p.waitFor()
        pump.join(5_000)
        child = null
        return RunEnd(p.exitValue(), stop, Duration.between(started, Instant.now()), healthy, unhealthy)
    }

    private fun waitForStop(delay: Duration): Boolean {
        val deadline = System.nanoTime() + delay.toNanos()
        while (System.nanoTime() < deadline) {
            if (bot.stopRequest.exists()) return true
            Thread.sleep(500)
        }
        return false
    }

    private fun onShutdown() {
        if (finished) return
        child?.takeIf { it.isAlive }?.let {
            log.line("supervisor terminated; stopping the game")
            Processes.terminateTree(it.toHandle(), Duration.ofSeconds(20), log::line)
        }
        update(state.copy(state = "stopped", reason = "supervisor terminated", launcherPid = null))
    }

    @Synchronized
    private fun update(s: RunState) {
        state = s.copy(supervisorPid = ProcessHandle.current().pid(), restarts = s.restarts.coerceAtLeast(state.restarts))
        runCatching { writeAtomically(bot.stateFile, PkgJson.encodeToString(RunState.serializer(), state)) }
    }
}

class ServerSupervisor(private val layout: Layout, private val name: String) {
    private val dir = layout.server
    private val run = dir.resolve("run")
    val lockFile: Path = run.resolve("supervisor.lock")
    val stopRequest: Path = run.resolve("stop")

    fun run(): Int {
        val lock = SupervisorLock.acquire(lockFile) ?: return 3
        lock.use {
            stopRequest.deleteIfExists()
            val console = RotatingLog(dir.resolve("logs/console.log"))
            val hmc = Hmc(layout)
            val p = ProcessBuilder(hmc.command("server", "launch", name)).directory(dir.toFile()).redirectErrorStream(true)
                .also { it.environment().putAll(hmc.packageEnv()) }.start()
            writeAtomically(run.resolve("state.json"), PkgJson.encodeToString(RunState.serializer(),
                RunState("running", supervisorPid = ProcessHandle.current().pid(), launcherPid = p.pid(), launcherStartedAt = Processes.startedAt(p.toHandle()))))
            Runtime.getRuntime().addShutdownHook(Thread { if (p.isAlive) Processes.terminateTree(p.toHandle(), Duration.ofSeconds(30)) })
            Thread({ runCatching { p.inputStream.copyTo(console.stream()) } }, "console").apply {
                isDaemon = true
                start()
            }
            var stopping = false
            while (p.isAlive) {
                if (!stopping && stopRequest.exists()) {
                    stopping = true
                    runCatching {
                        p.outputStream.write("stop\n".toByteArray())
                        p.outputStream.flush()
                    }
                    Thread {
                        if (!p.waitFor(90, TimeUnit.SECONDS)) Processes.terminateTree(p.toHandle(), Duration.ofSeconds(30))
                    }.apply {
                        isDaemon = true
                        start()
                    }
                }
                Thread.sleep(500)
            }
            val exit = p.waitFor()
            writeAtomically(run.resolve("state.json"), PkgJson.encodeToString(RunState.serializer(),
                RunState("stopped", reason = if (stopping) "stopped on request" else "exited", lastExit = exit)))
            console.close()
            return 0
        }
    }
}
