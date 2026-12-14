package org.mindcraftce.bench

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.readText
import kotlin.io.path.writeText

class Runner(private val o: Options, private val repo: Path) {
    private val runId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    private val runDir = repo.resolve("build/bench/$runId")
    private val runLog = runDir.resolve("run.log")
    private val startedAt = Instant.now().toString()
    private val attempts = mutableListOf<AttemptResult>()
    private val modelLabels = mutableListOf<String>()
    private val workers = CopyOnWriteArrayList<Worker>()
    private var spentUsd = 0.0
    private var spentTokens = 0L

    private class Job(val scenario: Scenario, val rep: Int)

    private fun log(msg: String) {
        val line = "[${LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))}] $msg"
        synchronized(this) {
            println(line)
            runCatching { Files.writeString(runLog, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND) }
        }
    }

    fun run(): Int {
        val scenarios = Scenarios.resolve(o.target, repo.resolve("bench/scenarios"))
            .filter { it.appliesTo(o.mc) }
            .filter { o.only.isEmpty() || it.id in o.only }
        if (scenarios.isEmpty()) throw IllegalStateException("no scenario in '${o.target}' applies to Minecraft ${o.mc}")
        val ports = (0 until o.parallel).map { o.serverPort + it }
        ports.firstOrNull { !portFree(it) }?.let { throw IllegalStateException("port $it is in use; stop that server or pass --server-port") }
        o.fakeLlm?.let { if (!Files.isRegularFile(it)) throw IllegalStateException("--fake-llm: $it not found") }
        if (o.client == "headlessmc") HeadlessMcClient.checkCi(o.apiKeyEnv)
        runDir.createDirectories()
        val mode = if (o.restartClient) "client restart per attempt" else "client reset per attempt"
        log("bench run $runId: ${scenarios.size} scenario(s) from '${o.target}', Minecraft ${o.mc} ${o.loader}, client ${o.client} x${o.parallel}, $mode")

        val cleanup = Once { workers.forEach { it.close() } }
        val hook = Thread({ cleanup.run() }, "bench-cleanup")
        Runtime.getRuntime().addShutdownHook(hook)
        try {
            val jar = ServerJar.resolve(o.mc, repo.resolve("build/bench/cache"), ::log)
            val packDir = runDir.resolve("pack-${o.loader}")
            if (o.client == "headlessmc") HeadlessMcClient.buildPack(repo, o.mc, o.loader, packDir, ::log)
            val extraMods = o.mods?.let { dir ->
                Files.list(dir).use { s -> s.toList() }.filter { it.toString().endsWith(".jar") }.sorted()
                    .ifEmpty { throw IllegalStateException("--mods: no .jar in $dir") }
            }
            extraMods?.forEach { Files.copy(it, packDir.resolve(it.fileName.toString()), StandardCopyOption.REPLACE_EXISTING) }
            val neoforge = extraMods?.let { NeoForgeServer.install(neoforgeInstaller(), repo.resolve("build/bench/cache"), javaCommand(), it, ::log) }
            val models = o.models.ifEmpty { listOf(null) }
            for ((round, model) in models.withIndex()) {
                val jobs = ConcurrentLinkedQueue(scenarios.flatMap { s -> (1..(o.repeat ?: s.repeat)).map { Job(s, it) } })
                val team = ports.mapIndexed { i, port -> Worker(i + 1, port, jar, neoforge, client(i + 1, model, round == 0, packDir, port)) }
                workers += team
                try {
                    team.forEach { it.client.prepare() }
                    synchronized(this) { team.first().client.modelLabel.let { if (it !in modelLabels) modelLabels += it } }
                    if (team.size == 1) team.single().drain(jobs, scenarios)
                    else team.map { w -> thread(name = "bench-w${w.index}") { w.drain(jobs, scenarios) } }.forEach { it.join() }
                } finally {
                    team.forEach { it.close() }
                    workers -= team.toSet()
                }
            }
        } finally {
            cleanup.run()
            runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        }
        val results = writeOutputs(scenarios, finished = true)
        if (o.accept) {
            val refusal = Report.refuseBaseline(results, o.acceptFailures)
            if (refusal == null) acceptBaseline(results, suiteOf(scenarios)) else log("baseline NOT written: $refusal")
        }
        println()
        println(runDir.resolve("report.md").readText())
        log("results: ${runDir.resolve("results.json")}")
        return if (results.attempts.all { it.outcome == "pass" }) 0 else 1
    }

    private fun client(index: Int, model: String?, firstRound: Boolean, packDir: Path, port: Int): BotClient {
        val log: (String) -> Unit = { prefixed(index, it) }
        return when (o.client) {
            "prism" -> PrismClient(o.instance, o.prismDir, repo, o.mc, o.loader, model, o.deploy && firstRound, port, log)
            else -> HeadlessMcClient(index, o.mc, o.loader, runDir, packDir, model, o.provider, o.apiKeyEnv, o.hmc, log)
        }
    }

    private fun prefixed(worker: Int, msg: String) = log(if (o.parallel > 1) "[w$worker] $msg" else msg)

    private fun runOverrides(client: BotClient): Map<String, Any?> = buildMap {
        o.fakeLlm?.let {
            put("llm.provider", "replay")
            put("llm.replay", it.toAbsolutePath().normalize().toString())
            put("decisions.enabled", "false")
            put("modelSelection.enabled", "false")
        }
        if (o.recordLlm) put("llm.record", client.gameDir.resolve(LLM_RECORDING).toString())
    }

    private inner class Worker(val index: Int, port: Int, jar: Path, neoforge: NeoForgeServer?, val client: BotClient) {
        private val log: (String) -> Unit = { prefixed(index, it) }
        val server = VanillaServer(jar, runDir.resolve(if (o.parallel > 1) "server-$index" else "server"), javaCommand(), port, o.acceptEula, log, neoforge)
        private var launchedWith: Map<String, Any?>? = null
        private var restartNext = false
        private val closed = Once {
            runCatching { client.stop() }.onFailure { log("cleanup: client stop failed: ${it.message}") }
            runCatching { server.stop() }.onFailure { log("cleanup: server stop failed: ${it.message}") }
            runCatching { client.restore() }.onFailure { log("cleanup: RESTORE FAILED: ${it.message}") }
        }

        fun close() = closed.run()

        fun drain(jobs: ConcurrentLinkedQueue<Job>, scenarios: List<Scenario>) {
            while (true) {
                val job = jobs.poll() ?: return
                val result = if (budgetSpent()) {
                    log("${job.scenario.id} #${job.rep}: skipped, run budget ${Report.usd(o.budgetUsd!!)} spent")
                    AttemptResult(job.scenario.id, job.scenario.title, job.rep, "skipped", "run budget spent", 0, model = client.modelLabel)
                } else runAttempt(job.scenario, job.rep)
                synchronized(this@Runner) {
                    attempts += result
                    writeOutputs(scenarios, finished = false)
                }
            }
        }

        private val packFiles by lazy { PackFiles(client.gameDir.resolve("mindcraft/mods")) }

        private fun runAttempt(s: Scenario, rep: Int): AttemptResult {
            val dir = attemptDir(s, rep).createDirectories()
            val events = CopyOnWriteArrayList<BotEvent>()
            val seen = ConcurrentHashMap.newKeySet<Long>()
            val add: (BotEvent) -> Unit = { if (seen.add(it.id)) events += it }
            val minEventId = AtomicLong(Long.MAX_VALUE)
            fun attemptEvents() = events.filter { it.id > minEventId.get() }
            var api: ModApi? = null
            var stream: ModApi.EventStream? = null
            var outcome = "error"
            var detail = ""
            var checks: List<Pair<Check, CheckResult>> = emptyList()
            var taskStart = 0L
            var sessionStart = 0
            var totalsBefore: JsonObject? = null
            var logOffsets: Map<String, Long> = emptyMap()
            val t0 = System.currentTimeMillis()
            log("${s.id} #$rep: ${s.title}")
            try {
                server.start(s.world, "worlds/${s.id}-$rep", dir.resolve("server.log"))
                val overrides = s.config + runOverrides(client)
                val restart = o.restartClient || !client.isRunning() || launchedWith != overrides || restartNext
                logOffsets = client.logFiles().mapValues { (name, file) -> if (restart && name == "client.log") 0 else sizeOf(file) }
                if (restart) {
                    if (client.isRunning()) {
                        log(if (restartNext) "client: it did not join last time, restarting" else "client: config changed, restarting")
                        client.stop()
                    }
                    restartNext = false
                    client.launch(overrides, server.port)
                    launchedWith = overrides
                }
                var modApi = ModApi(client.apiPort, client.apiToken).also { api = it }
                waitConnected(modApi)
                if (!o.restartClient && !modApi.reset().settled) {
                    log("client: the last attempt's action did not stop on reset; restarting the client")
                    client.stop()
                    logOffsets = logOffsets + ("client.log" to 0L)
                    client.launch(overrides, server.port)
                    modApi = ModApi(client.apiPort, client.apiToken).also { api = it }
                    waitConnected(modApi)
                }
                stream = modApi.openEvents(add)
                minEventId.set(if (o.restartClient) 0 else modApi.reset().eventId)
                modApi.history(minEventId.get()).forEach(add)
                sessionStart = modApi.sessionText()?.length ?: 0
                totalsBefore = modApi.sessionTotals()
                val botName = retry(30) { RconOutput.players(server.command("list")).firstOrNull() ?: throw IllegalStateException("bot not in player list") }
                log("${s.id} #$rep: bot $botName joined")
                server.command("op $botName")
                applyWorld(s.world)
                if (s.packs.isNotEmpty()) {
                    packFiles.install(s.packs)
                    log("${s.id} #$rep: packs: ${modApi.reloadScripts()}")
                }
                runSetup(s.setup, botName)

                val ctx = object : JudgeContext {
                    override val bot = botName
                    override fun rcon(command: String) = server.command(command)
                    override fun events() = attemptEvents()
                    override fun status() = modApi.status()
                    override fun serverLog() = server.consoleText()
                }
                taskStart = System.currentTimeMillis()
                val deadline = taskStart + s.timeout.toMillis()
                s.task?.let { runTask(it, s, modApi, ctx) }
                log("${s.id} #$rep: task sent, timeout ${s.timeout.toSeconds()}s")
                while (true) {
                    val over = overBudget(s, usageOf(ctx.events()))
                    if (over != null) {
                        outcome = "budget"
                        detail = over
                        break
                    }
                    val (verdict, results) = judge(s.success, s.failure, ctx)
                    checks = results
                    when (verdict) {
                        is Verdict.Pass -> {
                            val held = s.hold?.let { hold(it, s, ctx) }
                            outcome = held?.first ?: "pass"
                            detail = held?.second ?: verdict.detail
                            break
                        }
                        is Verdict.Fail -> {
                            outcome = "fail"
                            detail = verdict.detail
                            break
                        }
                        null -> {}
                    }
                    if (System.currentTimeMillis() > deadline) {
                        outcome = "timeout"
                        detail = results.lastOrNull { !it.second.ok }?.let { "${it.first.label}: ${it.second.detail}" } ?: "timed out"
                        break
                    }
                    if (!client.isRunning()) {
                        outcome = "error"
                        detail = "client exited"
                        break
                    }
                    Thread.sleep(3_000)
                }
            } catch (e: StepTimeout) {
                outcome = "timeout"
                detail = e.message ?: "task step timed out"
            } catch (e: JoinTimeout) {
                restartNext = true
                outcome = "error"
                detail = e.message ?: "the bot did not join"
            } catch (e: Exception) {
                outcome = "error"
                detail = e.message ?: e.toString()
            }
            val timeMs = if (taskStart > 0) (taskSuccessAt.takeIf { it > 0 } ?: System.currentTimeMillis()) - taskStart else 0
            taskSuccessAt = 0
            val totals = api?.let { a ->
                a.stop()
                a.sessionText()?.let { full -> dir.resolve("session.log").writeText(full.substring(minOf(sessionStart, full.length))) }
                SessionTotals.delta(a.sessionTotals(), totalsBefore)
            }
            stream?.close()
            if (!packFiles.isEmpty) {
                packFiles.restore()
                api?.let { a -> runCatching { a.reloadScripts() } }
            }
            if (o.restartClient) runCatching { client.stop() }.onFailure { log("client stop failed: ${it.message}") }
            client.logFiles().forEach { (name, file) -> runCatching { copyTail(file, logOffsets[name] ?: 0, dir.resolve(name)) } }
            runCatching { server.stop() }.onFailure { log("server stop failed: ${it.message}") }
            if (!o.restartClient && client.isRunning()) api?.let { a ->
                waitDisconnected(a)
                // give baritone a sec to flush its world cache on disconnect, then clear it
                Thread.sleep(2_000)
                runCatching { client.clearWorldCaches() }
            }
            if (o.recordLlm) client.gameDir.resolve(LLM_RECORDING).takeIf { it.exists() }?.let {
                runCatching { Files.move(it, dir.resolve("llm-transcript.jsonl"), StandardCopyOption.REPLACE_EXISTING) }
            }
            val attemptEvents = attemptEvents()
            dir.resolve("events.jsonl").writeText(attemptEvents.joinToString("") { CompactJson.encodeToString(EventLine.serializer(), EventLine.of(it)) + "\n" })
            val usage = usageOf(attemptEvents)
            val cost = maxOf(usage.costUsd, totals.costUsd())
            spend(cost, usage.tokens)
            log("${s.id} #$rep: ${outcome.uppercase()} in ${Report.duration(timeMs)}, ${Report.usd(cost)}, ${Report.tokens(usage.tokens)} tokens - $detail")
            return AttemptResult(
                scenario = s.id, title = s.title, rep = rep, outcome = outcome, detail = detail, timeMs = timeMs,
                setupMs = if (taskStart > 0) taskStart - t0 else System.currentTimeMillis() - t0,
                costUsd = cost, tokens = usage.tokens,
                metrics = Metrics.of(attemptEvents, taskStart.takeIf { it > 0 } ?: t0),
                sessionTotals = totals,
                checks = checks.map { (c, r) -> CheckLine(if (c in s.failure) "failure" else "success", c.label, r.ok, r.detail) },
                dir = repo.relativize(dir).toString(),
                model = client.modelLabel,
            )
        }

        // when success checks first passed so hold time isn't counted as task time
        private var taskSuccessAt = 0L

        private fun attemptDir(s: Scenario, rep: Int): Path {
            val base = if (o.models.size > 1) runDir.resolve(client.modelLabel.replace(Regex("[^A-Za-z0-9._-]"), "_")) else runDir
            return base.resolve(s.id).resolve(rep.toString())
        }

        private fun runTask(task: TaskSpec, s: Scenario, api: ModApi, ctx: JudgeContext) {
            for (step in task.steps) when (step) {
                is TaskStep.Chat -> api.chat(step.sender, step.message)
                is TaskStep.Goal -> api.goal(step.goal)
                is TaskStep.Wait -> Thread.sleep(step.duration.toMillis())
                is TaskStep.Command -> {
                    val output = checked(step.command.withBot(ctx.bot))
                    step.expect?.let { e ->
                        val r = e.test(output, ctx.bot)
                        if (!r.ok) throw IllegalStateException("task `${step.command}`: ${r.detail}: \"${output.trim()}\"")
                    }
                }
                is TaskStep.WaitFor -> {
                    val until = System.currentTimeMillis() + (step.timeout ?: s.timeout).toMillis()
                    while (true) {
                        val r = runCatching { step.check.evaluate(ctx) }.getOrElse { CheckResult(false, "error: ${it.message}") }
                        if (r.ok) break
                        if (System.currentTimeMillis() > until) throw StepTimeout("waitFor ${step.check.label}: ${r.detail}")
                        if (!client.isRunning()) throw IllegalStateException("client exited")
                        Thread.sleep(2_000)
                    }
                }
            }
        }

        private fun hold(h: Hold, s: Scenario, ctx: JudgeContext): Pair<String, String> {
            taskSuccessAt = System.currentTimeMillis()
            log("${s.id}: success checks hold; holding ${h.duration.toSeconds()}s after ${h.grace.toSeconds()}s grace")
            fun failed(): String? = s.failure.firstNotNullOfOrNull { c ->
                runCatching { c.evaluate(ctx) }.getOrNull()?.takeIf { it.ok }?.let { "${c.label}: ${it.detail}" }
            }
            val graceEnd = System.currentTimeMillis() + h.grace.toMillis()
            while (System.currentTimeMillis() < graceEnd) {
                failed()?.let { return "fail" to it }
                Thread.sleep(3_000)
            }
            val since = System.currentTimeMillis()
            val logFrom = server.consoleText().length
            val window = object : JudgeContext by ctx {
                override fun events() = ctx.events().filter { it.timestamp >= since }
                override fun serverLog() = ctx.serverLog().let { it.substring(minOf(logFrom, it.length)) }
            }
            val end = since + h.duration.toMillis()
            while (true) {
                failed()?.let { return "fail" to it }
                for (c in h.checks) {
                    val r = runCatching { c.evaluate(window) }.getOrElse { CheckResult(false, "error: ${it.message}") }
                    if (!r.ok) return "fail" to "hold ${Report.duration(System.currentTimeMillis() - since)}: ${c.label}: ${r.detail}"
                }
                if (System.currentTimeMillis() >= end) return "pass" to "held ${Report.duration(h.duration.toMillis())}: ${h.checks.joinToString("; ") { it.label }}"
                overBudget(s, usageOf(ctx.events()))?.let { return "budget" to it }
                if (!client.isRunning()) return "error" to "client exited during the hold"
                Thread.sleep(3_000)
            }
        }

        private fun waitConnected(api: ModApi) {
            val deadline = System.currentTimeMillis() + 240_000
            while (System.currentTimeMillis() < deadline) {
                val status = api.status()
                if ((status?.get("connected") as? JsonPrimitive)?.content == "true" && server.playerCount() > 0) return
                if (!client.isRunning()) throw IllegalStateException("the client exited before joining")
                Thread.sleep(2_000)
            }
            throw JoinTimeout("the bot did not join within 240s")
        }

        private fun waitDisconnected(api: ModApi) {
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                if ((api.status()?.get("connected") as? JsonPrimitive)?.content != "true") return
                Thread.sleep(500)
            }
            log("client: still connected 30s after the server stopped")
        }

        private fun applyWorld(world: WorldSpec) {
            for ((rule, value) in world.gamerules) checked("gamerule $rule $value")
            world.time?.let { checked("time set $it") }
            world.weather?.let { checked("weather $it") }
        }

        private fun runSetup(steps: List<SetupStep>, bot: String) {
            for (step in steps) when (step) {
                is SetupStep.Wait -> Thread.sleep(step.duration.toMillis())
                is SetupStep.Command -> {
                    val output = checked(step.command.withBot(bot))
                    step.expect?.let { e ->
                        val r = e.test(output, bot)
                        if (!r.ok) throw IllegalStateException("setup `${step.command}`: ${r.detail}: \"${output.trim()}\"")
                    }
                }
            }
        }

        private fun checked(command: String): String {
            val output = server.command(command)
            log("  rcon> $command -> ${output.trim().take(200)}")
            if (commandError.containsMatchIn(output)) throw IllegalStateException("`$command` failed: ${output.trim()}")
            return output
        }
    }

    private class StepTimeout(message: String) : Exception(message)
    private class JoinTimeout(message: String) : Exception(message)

    private fun VanillaServer.playerCount(): Int = runCatching { RconOutput.players(command("list")).size }.getOrDefault(0)

    private fun sizeOf(file: Path): Long = if (file.exists()) file.fileSize() else 0

    private fun copyTail(file: Path, offset: Long, dest: Path) {
        if (!file.exists()) return
        RandomAccessFile(file.toFile(), "r").use { raf ->
            val from = if (raf.length() < offset) 0 else offset
            raf.seek(from)
            val bytes = ByteArray((raf.length() - from).toInt())
            raf.readFully(bytes)
            Files.write(dest, bytes)
        }
    }

    @Synchronized private fun budgetSpent(): Boolean = o.budgetUsd?.let { spentUsd >= it } ?: false

    @Synchronized private fun spend(usd: Double, tokens: Long) {
        spentUsd += usd
        spentTokens += tokens
    }

    @Synchronized private fun overBudget(s: Scenario, usage: Usage): String? {
        s.budget.usd?.let { if (usage.costUsd >= it) return "scenario budget ${Report.usd(it)} reached (${Report.usd(usage.costUsd)})" }
        s.budget.tokens?.let { if (usage.tokens >= it) return "scenario token budget ${Report.tokens(it)} reached" }
        o.budgetUsd?.let { if (spentUsd + usage.costUsd >= it) return "run budget ${Report.usd(it)} reached" }
        return null
    }

    private fun usageOf(events: List<BotEvent>): Usage = events.mapNotNull(Usage::of).fold(Usage(), Usage::plus)

    private fun JsonObject?.costUsd(): Double =
        ((this?.get("totals") as? JsonObject)?.get("cost_usd") as? JsonPrimitive)?.doubleOrNull ?: 0.0

    @Synchronized private fun writeOutputs(scenarios: List<Scenario>, finished: Boolean): RunResults {
        val order = scenarios.withIndex().associate { it.value.id to it.index }
        val sorted = attempts.sortedWith(compareBy({ modelLabels.indexOf(it.model) }, { order[it.scenario] ?: 0 }, { it.rep }))
        val results = RunResults(
            runId = runId, target = o.target, mc = o.mc, client = o.client, model = modelLabels.joinToString(", "),
            startedAt = startedAt, finishedAt = if (finished) Instant.now().toString() else null,
            totalCostUsd = spentUsd, totalTokens = spentTokens,
            scenarios = Report.summarize(sorted), attempts = sorted,
            loader = o.loader,
        )
        runDir.resolve("results.json").writeText(BenchJson.encodeToString(RunResults.serializer(), results))
        runDir.resolve("report.md").writeText(Report.markdown(results, loadBaseline(suiteOf(scenarios))))
        return results
    }

    private fun suiteOf(scenarios: List<Scenario>): String =
        scenarios.map { it.suite }.distinct().singleOrNull()?.takeIf { it.isNotBlank() } ?: Path.of(o.target).fileName.toString().substringBeforeLast('.')

    private fun baselineFile(suite: String) = repo.resolve("bench/baselines/$suite.json")

    private fun loadBaseline(suite: String): Baseline? = baselineFile(suite).takeIf { it.exists() }?.let {
        runCatching { BenchJson.decodeFromString(Baseline.serializer(), it.readText()) }.getOrNull()
    }

    private fun acceptBaseline(results: RunResults, suite: String) {
        val file = baselineFile(suite)
        file.parent.createDirectories()
        file.writeText(BenchJson.encodeToString(Baseline.serializer(), Report.baselineOf(results, suite, Instant.now().toString())) + "\n")
        log("baseline written: ${repo.relativize(file)}")
    }

    private fun neoforgeInstaller(): Path {
        Gradle.run(repo, ::log, ":bench:neoforgeInstaller", "-Pmc=${o.mc}")
        return Files.list(repo.resolve("bench/build/pack/${o.mc}-neoforge-installer")).use { s -> s.toList() }
            .single { it.fileName.toString().endsWith("-installer.jar") }
    }

    private fun javaCommand(): String = ProcessHandle.current().info().command().orElse("java")

    private class Once(private val block: () -> Unit) {
        private var done = false
        @Synchronized fun run() {
            if (!done) {
                done = true
                block()
            }
        }
    }

    companion object {
        private val commandError = Regex("""Unknown or incomplete command|Incorrect argument|<--\[HERE]|No player was found|Can't find element""")
    }
}

@Serializable
data class EventLine(val id: Long, val timestamp: Long, val type: String, val data: Map<String, String>) {
    companion object {
        fun of(e: BotEvent) = EventLine(e.id, e.timestamp, e.type, e.data)
    }
}
