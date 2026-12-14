@file:OptIn(ExperimentalPathApi::class)

package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.JavaHomes
import org.mindcraftce.headlessmc.Platform
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipInputStream
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal fun usd(v: Double) = "$%.4f".format(Locale.ROOT, v)

private fun askConsole(question: String): Boolean {
    if (System.console() == null) throw PackageException("$question Pass --yes to confirm non-interactively.")
    print("$question [y/N] ")
    return readlnOrNull()?.trim()?.lowercase() in setOf("y", "yes")
}

// headlessmc output that means login failed even on exit 0
internal val loginFailure = Regex("(?i)timed out|failed|exception|error|cancel")

class Commands(
    private val layout: Layout,
    private val out: (String) -> Unit = ::println,
    private val ask: (String) -> Boolean = ::askConsole,
    hmc: Hmc? = null,
    private val spawn: (cmd: List<String>, dir: Path, output: Path) -> Unit = { cmd, dir, output -> Processes.spawnDetached(cmd, dir, output) },
    private val ci: Boolean = System.getenv("CI") == "true",
    private val releases: GithubReleases = GithubReleases(),
) {
    private val hmc = hmc ?: Hmc(layout, echo = out)

    fun setup(yes: Boolean, loaders: List<String>) {
        val m = layout.manifest()
        out("Mindcraft Unleashed ${m.modVersion} for Minecraft ${m.minecraft} (HeadlessMc ${m.headlessmc.version}, ${Platform.current()})")
        verify(m)
        layout.hmc.createDirectories()
        val props = layout.hmc.resolve("config.properties")
        if (!props.exists()) props.writeText("# HeadlessMc settings for this package (hmc.* keys, see `bin/headlessmc config ls`)\nhmc.jline.enabled=false\nhmc.java.download=true\n")
        val javaHome = findJava(m, yes)
        layout.saveState(layout.state().copy(javaHome = javaHome.toString()))
        out("Java ${m.java}: $javaHome")
        for (l in loaders) install(m, l)
        out("")
        out("Ready. Next: mindcraft bot add <name>, then mindcraft bot login <name> and mindcraft start <name>.")
    }

    fun verify(m: Manifest = layout.manifest()) {
        val problems = m.verify(layout.pack) + listOfNotNull(m.verifyLauncher(hmc.launcher, Platform.current()))
        if (problems.isNotEmpty()) throw PackageException("the package does not match its manifest:\n  " + problems.joinToString("\n  "))
        hmc.launcher.toFile().setExecutable(true)
        out("Checksums: ${m.files.size} pack files and the HeadlessMc launcher match the manifest")
    }

    private fun findJava(m: Manifest, yes: Boolean): Path {
        val own = Path.of(System.getProperty("java.home"))
        if (Runtime.version().feature() >= m.java) {
            if (!JavaHomes.bundlesGraalSdk(own)) return own
            out("Not using $own for the game: a GraalVM JDK clashes with the scripting jar on NeoForge")
        }
        fun listed() = Hmc.table(hmc.require(hmc.packageEnv(), "java", "list"))
            .filter { it["version"] == m.java.toString() && it["home"].let { h -> h != null && h != "null" && Path.of(h).isDirectory() && !JavaHomes.bundlesGraalSdk(Path.of(h)) } }
            .sortedByDescending { it["home"]!!.startsWith(layout.hmc.toString()) }
            .firstOrNull()?.get("home")?.let(Path::of)
        listed()?.let { return it }
        val javaDir = layout.home.resolve("java")
        javaDir.takeIf { it.isDirectory() }?.listDirectoryEntries("jdk-${m.java}*")
            ?.filterNot { it.name.endsWith(".part") }
            ?.firstNotNullOfOrNull { Temurin.home(it) }
            ?.let { return it }
        out("Minecraft ${m.minecraft} needs Java ${m.java}; this CLI runs on Java ${Runtime.version().feature()} and none was found.")
        if (!confirm("Download Java ${m.java} (Temurin, from adoptium.net) into $javaDir?", yes)) {
            throw PackageException("install Java ${m.java} (https://adoptium.net) and run setup with it (JAVA_HOME or MINDCRAFT_JAVA)")
        }
        try {
            return Temurin.install(m.java, Platform.current(), javaDir) { out("  $it") }
        } catch (e: Exception) {
            out("  Adoptium download failed (${e.message}); trying HeadlessMc")
        }
        hmc.require(hmc.packageEnv(), "java", "install", m.java.toString(), echo = true)
        return listed() ?: throw PackageException("HeadlessMc installed Java ${m.java} but does not list it; run setup again")
    }

    private fun install(m: Manifest, loader: String) {
        val l = m.loader(loader)
        val version = l.hmcVersion(loader, m.minecraft)
        out("Installing ${version.joinToString(" ")} into ${layout.mcDir} (the rest of the game downloads on the first start)")
        hmc.require(hmc.packageEnv(), "version", "install", *version.toTypedArray(), echo = true)
        val s = layout.state()
        layout.saveState(s.copy(installed = s.installed + (loader to version.joinToString(" "))))
    }

    fun botAdd(name: String, loader: String, server: String?, apiBind: String, apiPort: Int?, memory: String, offline: Boolean) {
        if (!Layout.NAME.matches(name)) throw UsageException("a bot name is 1-16 letters, digits or _ (it is also the game dir and the HeadlessMc profile)")
        val bot = layout.bot(name)
        if (bot.exists() || bot.dir.exists()) throw PackageException("${bot.dir} already exists")
        if (!Launch.isValidMemory(memory)) throw UsageException("--memory is a heap size like 3G or 2048M")
        val m = layout.manifest()
        m.loader(loader)
        if (layout.state().javaHome == null) throw PackageException("run `mindcraft setup` first")
        if (loader !in layout.state().installed) install(m, loader)
        val taken = layout.botNames().mapNotNull { runCatching { Launch.api(layout, layout.bot(it)).port }.getOrNull() }.toSet()
        val port = apiPort?.also { if (it in taken) throw PackageException("API port $it is used by another bot") } ?: Ports.next(taken)
        val host = server?.let { parseHostPort(it) }

        try {
            bot.dir.createDirectories()
            val template = PkgJson.parseToJsonElement(layout.defaults.resolve("mindcraft.json").readText()).jsonObject
            writeAtomically(bot.config, PkgJson.encodeToString(JsonObject.serializer(), BotConfig.render(template, port, apiBind)))
            Launch.copyIfAbsent(layout.defaults.resolve("profiles/default.json"), bot.profiles.resolve("default.json"))
            Launch.copyIfAbsent(layout.defaults.resolve("options.txt"), bot.dir.resolve("options.txt"))
            val env = linkedMapOf("MINDCRAFT_BOT_NAME" to name, "MINDCRAFT_API_KEY" to randomToken())
            host?.let { (h, p) ->
                env["MC_SERVER_HOST"] = h
                env["MC_SERVER_PORT"] = p.toString()
            }
            DotEnv.update(bot.env, env, header = "Variables for bot $name, read by config/mindcraft.json (env:NAME). Owner-only (600).\nShared ones (ANDY_API_KEY, OPENROUTER_API_KEY) can go in the package's .env instead.")
            bot.saveMeta(BotMeta(name, loader, memory, offline))
            val l = m.loader(loader)
            val env2 = hmc.botEnv(bot)
            hmc.require(env2, "profile", "add", "-n", name, "-d", bot.dir.toString(), *l.hmcVersion(loader, m.minecraft).toTypedArray())
            hmc.require(env2, "profile", "edit", name, "vm-args", "--", Launch.vmArgs(memory))
            if (offline) hmc.ensureOfflineAccount(bot)
            Launch.syncMods(layout, bot, m, loader)
        } catch (e: Exception) {
            bot.dir.deleteRecursively()
            bot.hmcLocation.deleteRecursively()
            throw e
        }
        out("Added $name ($loader, API ${apiBind}:$port, game dir ${bot.dir})")
        out("  server: " + (host?.let { "${it.first}:${it.second}" } ?: "localhost:25565 (set MC_SERVER_HOST / MC_SERVER_PORT in ${bot.env})"))
        val hasAndyOAuth = AndyOAuth.load(AndyOAuth.authFile(layout)) != null
        val sharedEnv = DotEnv.read(layout.envFile)
        val hasKey = !sharedEnv["ANDY_API_KEY"].isNullOrBlank() || !System.getenv("ANDY_API_KEY").isNullOrBlank() ||
            !sharedEnv["OPENROUTER_API_KEY"].isNullOrBlank() || !System.getenv("OPENROUTER_API_KEY").isNullOrBlank()
        if (!hasAndyOAuth && !hasKey) {
            out("  Andy API: run `mindcraft andy login` to sign in with Mindcraft CE (or set ANDY_API_KEY in ${layout.envFile})")
        }
        out(if (offline) "Next: mindcraft start $name" else "Next: mindcraft bot login $name")
    }

    fun researchDeep(mod: String, stop: Boolean) {
        val k = ModKnowledge(layout)
        k.deep(mod, stop)
        if (stop) {
            out("Asked the research bot to stop the deep research of $mod; what passed so far stays.")
            return
        }
        if (RESEARCH_BOT !in layout.botNames()) throw PackageException("there is no research bot yet: mindcraft research add, then log it in")
        val bot = layout.bot(RESEARCH_BOT)
        if (SupervisorLock.held(bot.lock)) out("Deep research of $mod requested; the running research bot takes it next.")
        else {
            out("Deep research of $mod requested; starting the research bot.")
            start(listOf(bot.name), false, Duration.ofMinutes(15))
        }
    }

    fun researchAdd(loader: String?, memory: String) {
        val name = RESEARCH_BOT
        val playing = layout.botNames().map(layout::bot).filter { runCatching { !it.meta().research }.getOrDefault(false) }
        val l = loader ?: playing.firstOrNull()?.meta()?.loader ?: "fabric"
        botAdd(name, l, null, "127.0.0.1", null, memory, ci)
        val bot = layout.bot(name)
        val config = PkgJson.parseToJsonElement(bot.config.readText()).jsonObject
        writeAtomically(bot.config, PkgJson.encodeToString(JsonObject.serializer(), BotConfig.research(config)))
        bot.saveMeta(bot.meta().copy(research = true))
        Launch.syncPlayingMods(layout, bot)
        out("$name is the research bot: no server, its own world (saves/mindcraft-research), the pack developer and the block experiments.")
        out("  While it runs, the playing bots leave the gaps to it; its in-world tests gate every change.")
        out("  It shares the library (${layout.library}) and copies the playing bots' extra mods at every start.")
        if (playing.isNotEmpty()) out("  A playing bot's Microsoft account works for it (singleplayer needs no server login).")
    }

    fun botLogin(name: String, onProcess: ((Process) -> Unit)? = null) {
        val bot = existing(name)
        out("Log in with the Microsoft account of the Minecraft account $name plays as.")
        out("Every bot that runs at the same time needs its own Minecraft account.")
        val env = hmc.botEnv(bot)
        var failure: String? = null
        val code = if (onProcess == null) hmc.interactive(env, "account", "login")
        else hmc.stream(env, "account", "login", onStart = onProcess) { line ->
            out(line)
            if (failure == null && loginFailure.containsMatchIn(line)) failure = line.trim()
        }
        // a previously logged-in bot still lists its old account so account list alone can't detect a failed login
        if (code != 0 || failure != null) {
            throw PackageException("login did not finish (${failure ?: "exit $code"}); run `mindcraft bot login $name` again")
        }
        val accounts = Hmc.table(hmc.require(env, "account", "list"))
        val account = accounts.firstOrNull()?.get("name") ?: throw PackageException("login did not finish (exit $code); run `mindcraft bot login $name` again")
        bot.saveMeta(bot.meta().copy(account = account))
        val others = layout.botNames().filter { it != name && layout.bot(it).meta().account == account }
        if (others.isNotEmpty()) out("Note: ${others.joinToString()} use the same account; only one of them can run at a time.")
        out("$name plays as $account.")
    }

    fun botSetOffline(name: String, offline: Boolean) {
        val bot = existing(name)
        if (SupervisorLock.held(bot.lock)) throw PackageException("$name is running; mindcraft stop $name first")
        val meta = bot.meta()
        if (offline) {
            hmc.ensureOfflineAccount(bot)
            bot.saveMeta(meta.copy(offline = true))
            out("$name now uses an offline account (joins offline-mode servers only).")
        } else {
            bot.saveMeta(meta.copy(offline = false))
            out("$name now requires a Microsoft account (run `mindcraft bot login $name`).")
        }
    }

    fun andyLogin(
        baseUrl: String = AndyOAuth.DEFAULT_BASE_URL,
        onDeviceCode: ((url: String, code: String) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
    ) {
        val target = baseUrl.trim().ifEmpty { AndyOAuth.DEFAULT_BASE_URL }
        out("Requesting a Mindcraft CE sign-in code for Andy API...")
        val auth = AndyOAuth.startDeviceFlow(target)
        val openUrl = auth.verificationUriComplete ?: auth.verificationUri
        onDeviceCode?.invoke(openUrl, auth.userCode)
        out("Sign in with your Mindcraft CE account for Andy API (${auth.discovery.apiOrigin}).")
        out("  Open: $openUrl")
        out("  Code: ${auth.userCode}")
        out("Waiting for approval in your browser...")
        val creds = AndyOAuth.pollDeviceToken(auth, file = AndyOAuth.authFile(layout), isCancelled = isCancelled)
        val who = creds.username.ifBlank { creds.email.ifBlank { creds.accountId.ifBlank { "your Mindcraft CE account" } } }
        val tier = creds.tier.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        out("Signed in to Andy API as $who$tier.")
    }

    fun andyStatus(baseUrl: String = AndyOAuth.DEFAULT_BASE_URL, json: Boolean = false) {
        val status = AndyOAuth.statusJson(baseUrl, AndyOAuth.authFile(layout), refreshAccount = true)
        if (json) return out(PkgJson.encodeToString(JsonObject.serializer(), status))
        val signedIn = (status["signedIn"] as? JsonPrimitive)?.booleanOrNull == true
        val origin = (status["origin"] as? JsonPrimitive)?.contentOrNull ?: AndyOAuth.DEFAULT_ORIGIN
        if (!signedIn) {
            out("Not signed in to Andy API ($origin). Run `mindcraft andy login` to sign in with Mindcraft CE.")
            return
        }
        val user = (status["username"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            .ifBlank { (status["email"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
            .ifBlank { (status["accountId"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
            .ifBlank { "Mindcraft CE account" }
        val tier = (status["tier"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        out("Signed in to Andy API ($origin) as $user$tier.")
        if ((status["suspended"] as? JsonPrimitive)?.booleanOrNull == true) {
            out("  Warning: this account is currently suspended.")
        }
        (status["refreshError"] as? JsonPrimitive)?.contentOrNull?.let {
            out("  Note: could not refresh account details ($it).")
        }
    }

    fun andyLogout(baseUrl: String? = null) {
        val removed = AndyOAuth.signOut(baseUrl, AndyOAuth.authFile(layout))
        out(if (removed) "Signed out of Andy API." else "Not signed in to Andy API.")
    }

    fun botRemove(name: String, yes: Boolean) {
        val bot = existing(name)
        if (SupervisorLock.held(bot.lock)) throw PackageException("$name is running; mindcraft stop $name first")
        if (!confirm("Delete ${bot.dir} (game dir, config, logs, memory) and its HeadlessMc account?", yes)) return
        bot.dir.deleteRecursively()
        bot.hmcLocation.deleteRecursively()
        ModLibrary(layout).forget(ModTarget.Bot(name)).takeIf { it.isNotEmpty() }?.let { out("No other bot had ${it.joinToString()}; removed from the package") }
        out("Removed $name")
    }

    fun botList() {
        val rows = layout.botNames().map { n ->
            val b = layout.bot(n)
            val meta = b.meta()
            val api = runCatching { Launch.api(layout, b) }.getOrNull()
            listOf(n, meta.loader, api?.let { "${it.bind}:${it.port}" } ?: "?", meta.account ?: if (meta.offline) "(offline)" else "(not logged in)", meta.memory)
        }
        if (rows.isEmpty()) return out("No bots yet: mindcraft bot add <name>")
        out(table(listOf("BOT", "LOADER", "API", "ACCOUNT", "MEMORY"), rows))
    }

    fun start(names: List<String>, wait: Boolean, timeout: Duration): Int {
        val targets = targets(names)
        val accounts = layout.botNames().filter { SupervisorLock.held(layout.bot(it).lock) }
            .mapNotNull { n -> layout.bot(n).meta().takeIf { !it.research }?.account?.let { it to n } }.toMap().toMutableMap()
        val ready = mutableListOf<Pair<BotDir, Launch>>()
        for (bot in targets) {
            if (SupervisorLock.held(bot.lock)) {
                out("${bot.name}: already running")
                continue
            }
            val launch = Launch.prepare(layout, bot, hmc = hmc)
            launch.warnings.forEach { out("${bot.name}: warning: $it") }
            val account = bot.meta().account
            if (account != null) {
                // research bot plays alone in its own world so it can share a playing bot's account
                if (!bot.meta().research) {
                    accounts[account]?.let { throw PackageException("${bot.name} and $it share the Minecraft account $account; one account per running bot") }
                    accounts[account] = bot.name
                }
            }
            ready += bot to launch
        }
        val started = mutableListOf<BotDir>()
        for ((bot, launch) in ready) {
            leftover(bot)?.let {
                out("${bot.name}: stopping a game an earlier supervisor left behind (pid ${it.pid()})")
                Processes.terminateTree(it)
            }
            bot.stopRequest.deleteIfExists()
            writeAtomically(bot.stateFile, PkgJson.encodeToString(RunState.serializer(), RunState("starting")))
            bot.logs.createDirectories()
            spawn(Processes.selfCommand(layout, "supervise", bot.name, detached = true), bot.dir, bot.run.resolve("supervisor.out"))
            val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
            while (!SupervisorLock.held(bot.lock) && System.nanoTime() < deadline) Thread.sleep(200)
            if (!SupervisorLock.held(bot.lock)) throw PackageException("${bot.name}: the supervisor did not start; see ${bot.run.resolve("supervisor.out")}")
            out("${bot.name}: starting (API ${launch.api.bind}:${launch.api.port}); mindcraft logs ${bot.name} -f")
            started += bot
        }
        if (!wait || started.isEmpty()) return 0
        out("Waiting up to ${timeout.toMinutes()} min for ${started.joinToString { it.name }} to connect...")
        val deadline = System.nanoTime() + timeout.toNanos()
        val pending = started.toMutableList()
        var failed = 0
        while (pending.isNotEmpty() && System.nanoTime() < deadline) {
            for (bot in pending.toList()) {
                val s = readRunState(bot.stateFile)
                when {
                    s?.state == "running" -> {
                        out("${bot.name}: connected")
                        pending -= bot
                    }
                    s?.state in setOf("failed", "stopped") || !SupervisorLock.held(bot.lock) -> {
                        out("${bot.name}: ${s?.state ?: "stopped"}: ${s?.reason ?: "see ${bot.supervisorLog}"}")
                        failed++
                        pending -= bot
                    }
                }
            }
            Thread.sleep(1_000)
        }
        pending.forEach { out("${it.name}: not connected after ${timeout.toMinutes()} min (still starting; see mindcraft logs ${it.name})") }
        return if (failed + pending.size == 0) 0 else 1
    }

    fun stop(names: List<String>) {
        val running = targets(names).filter { SupervisorLock.held(it.lock) || leftover(it) != null }
        if (running.isEmpty()) return out("Nothing to stop")
        running.forEach {
            it.run.createDirectories()
            Files.writeString(it.stopRequest, "")
        }
        val deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos()
        while (running.any { SupervisorLock.held(it.lock) } && System.nanoTime() < deadline) Thread.sleep(500)
        for (bot in running) {
            if (SupervisorLock.held(bot.lock)) {
                val pid = runCatching { bot.pidFile.readText().trim().toLong() }.getOrNull()
                pid?.let { ProcessHandle.of(it).orElse(null) }?.let { sup ->
                    out("${bot.name}: the supervisor did not stop in time; terminating it")
                    sup.destroy()
                    val until = System.nanoTime() + Duration.ofSeconds(30).toNanos()
                    while (sup.isAlive && System.nanoTime() < until) Thread.sleep(200)
                    if (sup.isAlive) sup.destroyForcibly()
                }
            }
            leftover(bot)?.let {
                out("${bot.name}: stopping a game the supervisor left behind (pid ${it.pid()})")
                Processes.terminateTree(it)
            }
            bot.stopRequest.deleteIfExists()
            out("${bot.name}: stopped")
        }
    }

    private fun leftover(bot: BotDir): ProcessHandle? {
        if (SupervisorLock.held(bot.lock)) return null
        val s = readRunState(bot.stateFile) ?: return null
        return s.launcherPid?.let { Processes.find(it, s.launcherStartedAt) }
    }

    fun statusJson(details: Boolean = false): JsonObject = buildJsonObject {
        put("server", serverStatus(details))
        put("bots", buildJsonArray { layout.botNames().forEach { add(botStatus(layout.bot(it), details)) } })
    }

    fun status(json: Boolean) {
        val all = statusJson()
        if (json) return out(PkgJson.encodeToString(JsonObject.serializer(), all))
        val rows = (all["bots"] as JsonArray).map { it.jsonObject }
        val server = all["server"]!!.jsonObject
        server["type"]?.let { out("Server: ${(it as JsonPrimitive).content} on port ${server["port"]}, ${(server["state"] as JsonPrimitive).content}") }
        if (rows.isEmpty()) return out("No bots yet: mindcraft bot add <name>")
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull ?: "-"
        out(table(
            listOf("BOT", "STATE", "API", "CONNECTED", "HEALTH", "ACTION", "OBJECTIVE", "TODAY", "SESSION", "BUDGET", "RESTARTS"),
            rows.map { r -> listOf(r.s("name"), r.s("state"), r.s("api"), r.s("connected"), r.s("health"), r.s("action"),
                r.s("objective").let { if (it.length > 32) it.take(31) + "..." else it }, r.s("today"), r.s("session"), r.s("budget"), r.s("restarts")) },
        ))
        rows.filter { (it["reason"] as? JsonPrimitive)?.contentOrNull != null }.forEach { out("${it.s("name")}: ${it.s("reason")}") }
    }

    private fun botStatus(bot: BotDir, details: Boolean = false): JsonObject {
        val running = SupervisorLock.held(bot.lock)
        val s = readRunState(bot.stateFile)
        val api = runCatching { Launch.api(layout, bot) }.getOrNull()
        val client = api?.let(ModApi::of)
        val status = if (running) client?.get("/api/status") else null
        val budget = if (running) client?.get("/api/budget") else null
        val session = if (running) client?.get("/api/session?format=json") else null
        fun JsonObject?.path(vararg keys: String): JsonPrimitive? =
            keys.fold<String, Any?>(this) { o, k -> (o as? JsonObject)?.get(k) } as? JsonPrimitive
        val today = budget.path("used", "usdToday")?.doubleOrNull ?: savedSpendToday(bot)
        val paused = budget.path("paused")?.booleanOrNull == true
        return buildJsonObject {
            put("name", bot.name)
            put("state", if (running) s?.state ?: "starting" else if (s?.state == "failed") "failed" else "stopped")
            put("api", api?.let { "${it.bind}:${it.port}" })
            put("connected", status.path("connected")?.booleanOrNull?.let { if (it) "yes" else "no" })
            status?.let { st -> put("health", "${st.path("health")?.doubleOrNull?.toInt()}/${st.path("max_health")?.doubleOrNull?.toInt()}") }
            put("action", status.path("action")?.contentOrNull)
            put("objective", status.path("objective")?.contentOrNull?.ifEmpty { null } ?: status.path("goal")?.contentOrNull?.ifEmpty { null })
            put("today", today?.let { usd(it) })
            put("session", session.path("totals", "cost_usd")?.doubleOrNull?.let { usd(it) })
            put("budget", if (budget == null) null else if (paused) "paused (${budget.path("paused_by")?.contentOrNull})" else "ok")
            put("budgetPaused", paused)
            put("restarts", s?.restarts ?: 0)
            put("reason", s?.reason?.takeIf { s.state in setOf("failed", "backoff") || (!running && s.state != "stopped") })
            if (details) {
                val meta = runCatching { bot.meta() }.getOrNull()
                put("loader", meta?.loader)
                put("memory", meta?.memory)
                put("account", meta?.account)
                if (meta != null) runCatching { ModLibrary(layout).problems(ModTarget.Bot(bot.name)).size }.getOrNull()?.takeIf { it > 0 }?.let { put("modProblems", it) }
                put("offline", meta?.offline == true)
                put("connectedBool", status.path("connected")?.booleanOrNull)
                val supPid = if (running) runCatching { bot.pidFile.readText().trim().toLong() }.getOrNull() ?: s?.supervisorPid else null
                val gamePid = if (running) s?.launcherPid else null
                put("supervisorPid", supPid)
                put("gamePid", gamePid)
                if (running) {
                    val javaPid = gamePid?.let { ProcessHandle.of(it).orElse(null) }
                        ?.let { Processes.javaDescendants(it).firstOrNull()?.pid() }
                    if (javaPid != null) put("javaPid", javaPid)
                    Processes.treeRssMb(supPid ?: -1L, gamePid ?: -1L)?.let { put("rssMb", it) }
                }
                put("since", s?.since)
                put("uptimeSeconds", if (running && s?.state == "running") runCatching { Duration.between(Instant.parse(s.since), Instant.now()).seconds }.getOrNull() else null)
                put("lastExit", s?.lastExit)
                put("nextRestartAt", s?.nextRestartAt)
                put("apiPort", api?.port)
                put("apiEnabled", api?.enabled)
                put("dashboard", api?.takeIf { it.enabled }?.let { "http://${ModApi.of(it).address}/" })
            }
        }
    }

    private fun savedSpendToday(bot: BotDir): Double? = runCatching {
        val j = PkgJson.parseToJsonElement(bot.dir.resolve("mindcraft/budget.json").readText()).jsonObject
        if ((j["date"] as JsonPrimitive).content != LocalDate.now().toString()) 0.0 else (j["usd"] as JsonPrimitive).doubleOrNull
    }.getOrNull()

    fun logFile(name: String, source: String): Path {
        val bot = existing(name)
        return when (source) {
            "client" -> bot.clientLog.takeIf { it.exists() } ?: bot.consoleLog
            "console" -> bot.consoleLog
            "supervisor" -> bot.supervisorLog
            "session" -> bot.sessions.takeIf { it.isDirectory() }?.listDirectoryEntries()?.filter { it.isRegularFile() }?.maxByOrNull { Files.getLastModifiedTime(it) }
                ?: throw PackageException("$name has no session log yet")
            else -> throw UsageException("--source is client, console, supervisor or session")
        }
    }

    fun logs(name: String, source: String, follow: Boolean, lines: Int) {
        val file = logFile(name, source)
        if (!file.exists()) throw PackageException("$file does not exist yet")
        out("==> $file <==")
        val text = file.readText()
        text.lines().dropLastWhile { it.isEmpty() }.takeLast(lines).forEach(out)
        if (!follow) return
        var pos = file.fileSize()
        while (true) {
            Thread.sleep(500)
            if (!file.exists()) continue
            val size = file.fileSize()
            if (size < pos) pos = 0
            if (size > pos) {
                Files.newByteChannel(file).use { ch ->
                    ch.position(pos)
                    val buf = ByteBuffer.allocate((size - pos).toInt().coerceAtMost(1 shl 20))
                    ch.read(buf)
                    print(String(buf.array(), 0, buf.position()))
                    pos += buf.position()
                }
                System.out.flush()
            }
        }
    }

    private val serverName = "local"
    private val serverLock get() = layout.server.resolve("run/supervisor.lock")

    fun serverAdd(type: String, port: Int, offlineMode: Boolean, public: Boolean) {
        val m = layout.manifest()
        if (layout.state().javaHome == null) throw PackageException("run `mindcraft setup` first")
        val version = when (type) {
            "vanilla" -> listOf("vanilla", m.minecraft)
            "fabric", "neoforge" -> m.loader(type).hmcVersion(type, m.minecraft)
            else -> throw UsageException("server type is vanilla, fabric or neoforge")
        }
        out("Installing a ${version.joinToString(" ")} server into ${layout.server}")
        layout.state().server?.let { throw PackageException("a ${it.type} server is already set up in ${layout.server}") }
        hmc.require(hmc.packageEnv(), "server", "add", "-n", serverName, "-d", layout.server.toString(), *version.toTypedArray(), echo = true)
        val propsFile = layout.server.resolve("server.properties")
        val props = Properties().apply { if (propsFile.exists()) propsFile.toFile().reader().use(::load) }
        props["server-port"] = port.toString()
        props.putIfAbsent("motd", "Mindcraft Unleashed")
        if (!public) {
            props["server-ip"] = "127.0.0.1"
            props["white-list"] = "false"
        }
        if (offlineMode) {
            props["online-mode"] = "false"
            props["enforce-secure-profile"] = "false"
        }
        propsFile.toFile().writer().use { props.store(it, "Written by mindcraft server add; the server fills in the rest") }
        layout.saveState(layout.state().copy(server = ServerState(type, port, serverName, m.loaders[type]?.version)))
        out("Server added on port $port." + if (type != "vanilla") " Mods from the package's mod library with \"server\" on go into it at every start." else "")
        out("The Minecraft EULA (https://aka.ms/MinecraftEULA) must be accepted before it can start: mindcraft server eula accept")
    }

    fun serverEulaAccept() {
        requireServer()
        out("Accepting the Minecraft EULA (https://aka.ms/MinecraftEULA) for the server in ${layout.server}.")
        hmc.require(hmc.packageEnv(), "server", "eula", "accept", serverName)
        if (!eulaAccepted()) throw PackageException("HeadlessMc did not record the acceptance in ${layout.server.resolve("eula.txt")}")
        out("EULA accepted. Start the server with: mindcraft server start")
    }

    fun serverSetOfflineMode(offlineMode: Boolean) {
        requireServer()
        if (SupervisorLock.held(serverLock)) throw PackageException("the server is running; stop it first")
        val propsFile = layout.server.resolve("server.properties")
        val props = Properties().apply { if (propsFile.exists()) propsFile.toFile().reader().use(::load) }
        props["online-mode"] = if (offlineMode) "false" else "true"
        props["enforce-secure-profile"] = if (offlineMode) "false" else "true"
        propsFile.toFile().writer().use { props.store(it, "Updated by mindcraft") }
        out(if (offlineMode) "Server switched to offline mode (online-mode=false)." else "Server switched to online mode (online-mode=true).")
    }

    fun serverUpdate(yes: Boolean) {
        val s = requireServer()
        if (s.type == "vanilla") throw PackageException("a vanilla server has no loader to update")
        if (SupervisorLock.held(serverLock)) throw PackageException("the server is running; stop it first")
        val m = layout.manifest()
        val target = m.loader(s.type)
        val current = s.loaderVersion(layout)
        if (current == target.version) {
            out("The server already runs ${s.type} ${target.version}.")
            layout.saveState(layout.state().copy(server = s.copy(version = current)))
            return
        }
        val backup = layout.hmc.resolve("backup").resolve("server-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()))
        if (!confirm("Update the server from ${s.type} ${current ?: "(unknown)"} to ${target.version}? Its folder is moved to $backup first and stays there.", yes)) return
        Files.createDirectories(backup.parent)
        layout.server.moveTo(backup)
        out("Moved the server to $backup")
        try {
            runCatching { hmc.run(hmc.packageEnv(), "server", "remove", s.name) }
            hmc.require(hmc.packageEnv(), "server", "add", "-n", s.name, "-d", layout.server.toString(), *target.hmcVersion(s.type, m.minecraft).toTypedArray(), echo = true)
        } catch (e: Exception) {
            if (!layout.server.exists()) backup.copyToRecursively(layout.server, followLinks = false)
            throw PackageException("installing ${s.type} ${target.version} failed (${e.message}); the old server is back in place and in $backup")
        }
        val fresh = setOf("libraries", "run.sh", "run.bat", "user_jvm_args.txt")
        Files.list(backup).use { it.toList() }.filter { it.fileName.toString() !in fresh && !it.fileName.toString().endsWith("installer.jar.log") }.forEach { p ->
            p.copyToRecursively(layout.server.resolve(p.fileName.toString()), followLinks = false, overwrite = true)
        }
        layout.saveState(layout.state().copy(server = s.copy(version = target.version)))
        out("The server runs ${s.type} ${target.version} now, with its world, settings and mods. The old copy stays in $backup until you delete it.")
    }

    private fun eulaAccepted() = layout.server.resolve("eula.txt").let { it.exists() && Regex("(?m)^\\s*eula\\s*=\\s*true\\s*$").containsMatchIn(it.readText()) }

    private fun requireServer(): ServerState = layout.state().server ?: throw PackageException("no local server: mindcraft server add [vanilla|fabric|neoforge]")

    fun serverRemove(yes: Boolean) {
        val s = requireServer()
        if (SupervisorLock.held(serverLock)) throw PackageException("the server is running; stop it first")
        val backup = layout.hmc.resolve("backup").resolve("server-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()))
        if (!yes && !ask("Remove the ${s.type} server? Its folder and world move to $backup.")) return out("Kept the server.")
        if (layout.server.exists()) {
            Files.createDirectories(backup.parent)
            layout.server.moveTo(backup)
        }
        runCatching { hmc.run(hmc.packageEnv(), "server", "remove", s.name) }
        layout.saveState(layout.state().copy(server = null))
        ModLibrary(layout).forget(ModTarget.Server)
        out("Removed the ${s.type} server; its folder is now $backup")
    }

    fun serverStart(wait: Duration = Duration.ofMinutes(3)) {
        val s = requireServer()
        if (!eulaAccepted()) throw PackageException("the Minecraft EULA (https://aka.ms/MinecraftEULA) is not accepted: mindcraft server eula accept")
        if (SupervisorLock.held(serverLock)) return out("Server: already running")
        if (s.type != "vanilla") {
            val lib = ModLibrary(layout, { out("Server: $it") })
            lib.sync(layout.server, s.type, ModTarget.Server)
            lib.selection(s.type, ModTarget.Server).takeIf { it.isNotEmpty() }?.let { out("Server mods: ${it.joinToString { m -> m.name }}") }
        }
        val console = layout.server.resolve("logs/console.log")
        val before = if (console.exists()) console.fileSize() else 0L
        spawn(Processes.selfCommand(layout, "supervise-server", serverName, detached = true), layout.server, layout.server.resolve("run/supervisor.out"))
        out("Server: starting on port ${s.port}")
        val deadline = System.nanoTime() + wait.toNanos()
        while (System.nanoTime() < deadline) {
            Thread.sleep(1_000)
            val text = if (console.exists() && console.fileSize() >= before) {
                Files.newInputStream(console).use {
                    it.skip(before)
                    it.readBytes().toString(Charsets.UTF_8)
                }
            } else ""
            if (Regex("\\]: Done \\(").containsMatchIn(text)) return out("Server: ready")
            if (!SupervisorLock.held(serverLock)) throw PackageException("the server exited; see $console")
        }
        out("Server: still starting after ${wait.toMinutes()} min; see $console")
    }

    fun serverStop() {
        if (!SupervisorLock.held(serverLock)) return out("Server: not running")
        Files.writeString(layout.server.resolve("run/stop"), "")
        val deadline = System.nanoTime() + Duration.ofSeconds(150).toNanos()
        while (SupervisorLock.held(serverLock) && System.nanoTime() < deadline) Thread.sleep(500)
        if (SupervisorLock.held(serverLock)) throw PackageException("the server did not stop within 150 s")
        out("Server: stopped")
    }

    private fun serverStatus(details: Boolean = false): JsonObject {
        val s = layout.state().server ?: return JsonObject(emptyMap())
        return buildJsonObject {
            put("type", s.type)
            put("port", s.port)
            put("state", if (SupervisorLock.held(serverLock)) "running" else "stopped")
            put("eulaAccepted", eulaAccepted())
            put("version", s.loaderVersion(layout))
            if (details && s.type != "vanilla") runCatching { ModLibrary(layout).problems(ModTarget.Server) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { p ->
                put("modProblems", buildJsonArray { p.values.forEach { add(JsonPrimitive(it)) } })
            }
            if (s.type != "vanilla") runCatching { layout.manifest().loader(s.type).version }.getOrNull()?.let { put("packVersion", it) }
            if (details) {
                val props = Properties().apply { layout.server.resolve("server.properties").takeIf { it.exists() }?.toFile()?.reader()?.use(::load) }
                val ip = props.getProperty("server-ip").orEmpty().ifBlank { null }
                put("address", "${ip ?: "0.0.0.0"}:${props.getProperty("server-port") ?: s.port}")
                put("public", ip == null || !BotConfig.isLoopback(ip))
                put("onlineMode", props.getProperty("online-mode") != "false")
                put("eulaUrl", EULA_URL)
            }
        }
    }

    fun serverLogFile(source: String): Path {
        requireServer()
        return when (source) {
            "console" -> layout.server.resolve("logs/console.log")
            "latest" -> layout.server.resolve("logs/latest.log")
            else -> throw UsageException("server logs are console or latest")
        }
    }

    fun botSettings(name: String): JsonObject {
        val bot = existing(name)
        val meta = bot.meta()
        val env = DotEnv.read(bot.env)
        val api = runCatching { Launch.api(layout, bot) }.getOrNull()
        val config = runCatching { Launch.readConfig(bot) }
        return buildJsonObject {
            put("name", name)
            put("loader", meta.loader)
            put("memory", meta.memory)
            put("account", meta.account)
            put("offline", meta.offline)
            put("server", env["MC_SERVER_HOST"]?.let { h -> h + (env["MC_SERVER_PORT"]?.let { ":$it" } ?: "") })
            put("apiPort", api?.port)
            put("apiBind", api?.bind)
            put("apiEnabled", api?.enabled)
            put("apiKeySet", api?.authKey?.isNotBlank() == true)
            put("running", SupervisorLock.held(bot.lock))
            put("dir", bot.dir.toString())
            put("envFile", bot.env.toString())
            put("configFile", bot.config.toString())
            put("env", Secrets.envView(env))
            config.fold({ put("config", Secrets.maskConfig(it)) }, { put("configError", it.message) })
        }
    }

    // null params stay unchanged, null env values delete the variable
    fun botConfigure(name: String, server: String? = null, memory: String? = null, apiPort: Int? = null, apiBind: String? = null, env: Map<String, String?> = emptyMap()) {
        val bot = existing(name)
        env.keys.firstOrNull { !DotEnv.isName(it) }?.let { throw UsageException("'$it' is not a variable name") }
        if (memory != null && !Launch.isValidMemory(memory)) throw UsageException("memory is a heap size like 3G or 2048M")
        val changes = LinkedHashMap(env)
        val host = server?.trim()?.takeIf { it.isNotEmpty() }?.let(::parseHostPort)
        if (server != null) {
            changes["MC_SERVER_HOST"] = host?.first
            changes["MC_SERVER_PORT"] = host?.second?.toString()
        }
        val config = if (apiPort == null && apiBind == null) null else {
            apiPort?.let { p ->
                if (p !in 1..65535) throw UsageException("the API port is 1-65535")
                val others = layout.botNames().filter { it != name }.mapNotNull { runCatching { Launch.api(layout, layout.bot(it)).port }.getOrNull() }
                if (p in others) throw PackageException("API port $p is used by another bot")
            }
            if (apiBind != null && apiBind.isBlank()) throw UsageException("the API bind address is empty")
            var c = Launch.readConfig(bot)
            with(BotConfig) {
                apiPort?.let { c = c.set("api.port", JsonPrimitive(it)) }
                apiBind?.let { c = c.set("api.bindAddress", JsonPrimitive(it.trim())) }
            }
            val vars = Launch.variables(layout, bot).toMutableMap().apply { changes.forEach { (k, v) -> if (v == null) remove(k) else put(k, v) } }
            BotConfig.bindProblem(BotConfig.api(c, vars::get))?.let { throw PackageException("$name: $it") }
            c
        }
        val meta = bot.meta()
        if (memory != null && memory != meta.memory) {
            hmc.require(hmc.botEnv(bot), "profile", "edit", name, "vm-args", "--", Launch.vmArgs(memory))
            bot.saveMeta(meta.copy(memory = memory))
            out("$name: memory $memory")
        }
        config?.let {
            writeAtomically(bot.config, PkgJson.encodeToString(JsonObject.serializer(), it))
            val api = BotConfig.api(it, Launch.variables(layout, bot)::get)
            out("$name: API ${api.bind}:${api.port}")
        }
        if (changes.isNotEmpty()) {
            DotEnv.update(bot.env, changes)
            if (server != null) out("$name: server " + (host?.let { "${it.first}:${it.second}" } ?: "localhost:25565 (default)"))
            (changes.keys - setOf("MC_SERVER_HOST", "MC_SERVER_PORT")).takeIf { it.isNotEmpty() }?.let { out("$name: ${it.joinToString()} updated in ${bot.env}") }
        }
        if (SupervisorLock.held(bot.lock)) out("$name is running; restart it to apply the changes")
    }

    fun packageEnv(): JsonObject = buildJsonObject {
        put("file", layout.envFile.toString())
        put("env", Secrets.envView(DotEnv.read(layout.envFile)))
    }

    fun packageEnvUpdate(changes: Map<String, String?>) {
        changes.keys.firstOrNull { !DotEnv.isName(it) }?.let { throw UsageException("'$it' is not a variable name") }
        if (changes.isEmpty()) return
        DotEnv.update(layout.envFile, changes, header = "Variables for all bots, read by their config/mindcraft.json (env:NAME). Owner-only (600).")
        out("${changes.keys.joinToString()} updated in ${layout.envFile}; running bots pick it up on their next start")
    }

    fun update(source: Path, yes: Boolean) {
        val running = layout.botNames().filter { SupervisorLock.held(layout.bot(it).lock) }
        if (running.isNotEmpty()) throw PackageException("stop the running bots first: mindcraft stop ${running.joinToString(" ")}")
        if (SupervisorLock.held(serverLock)) throw PackageException("stop the server first: mindcraft server stop")
        val backup = withUpdateSource(source) { next ->
            describeUpdate(next, source)
            if (confirm("Replace pack/, lib/ and bin/ (the old ones go to hmc/backup/)?", yes)) swapIn(next) else null
        } ?: return
        out("Files replaced (backup in $backup). Migrating with the new CLI...")
        val cmd = listOf(Processes.javaExecutable().toString(),
            "-Dmindcraft.home=${layout.home}", "-cp", layout.lib.resolve("mindcraft-cli.jar").toString(), Processes.MAIN, "post-update")
        val code = ProcessBuilder(cmd).inheritIO().start().waitFor()
        if (code != 0) throw PackageException("post-update failed (exit $code); the previous files are in $backup")
    }

    fun updateCheck(source: Path) = withUpdateSource(source) { describeUpdate(it, source) }

    fun updateCheckGithub(version: String? = null, compat: String? = null): GithubReleases.CheckResult {
        val r = releases.check(layout.manifest(), version, compat)
        val status = when {
            r.updateAvailable -> "Update available: ${r.currentVersion} (mc ${r.currentCompat}) -> ${r.release.version} (mc ${r.targetCompat})"
            r.release.version == r.currentVersion -> "Up to date: ${r.currentVersion} (mc ${r.currentCompat})"
            else -> "Installed ${r.currentVersion} is newer than release ${r.release.version}"
        }
        out(status)
        if (r.asset != null) {
            out("Package: ${r.asset.name}")
        } else {
            val avail = r.availableCompat.joinToString().ifEmpty { "none" }
            out("No ${r.platform} package for mc ${r.targetCompat} in ${r.release.tag} (available mc: $avail)")
        }
        out("Release: ${r.release.url}")
        return r
    }

    fun updateFromGithub(yes: Boolean, version: String? = null, compat: String? = null) {
        val running = layout.botNames().filter { SupervisorLock.held(layout.bot(it).lock) }
        if (running.isNotEmpty()) throw PackageException("stop the running bots first: mindcraft stop ${running.joinToString(" ")}")
        if (SupervisorLock.held(serverLock)) throw PackageException("stop the server first: mindcraft server stop")
        val check = releases.check(layout.manifest(), version, compat)
        if (version == null && !check.updateAvailable) {
            out("Already up to date (${check.currentVersion}, mc ${check.currentCompat}). Pass --version ${check.release.tag} to reinstall.")
            return
        }
        val asset = check.asset ?: run {
            val avail = check.availableCompat.joinToString().ifEmpty { "none" }
            throw PackageException("release ${check.release.tag} has no ${check.platform} package for mc ${check.targetCompat} (available mc: $avail)")
        }
        out("Update from GitHub (${check.repo}): ${check.currentVersion} (mc ${check.currentCompat}) -> ${check.release.version} (mc ${check.targetCompat})")
        if (!confirm("Download ${asset.name} and replace pack/, lib/ and bin/ (old ones go to hmc/backup/)?", yes)) return
        val zip = releases.download(check.release, asset, layout.hmc.resolve("update").resolve("downloads"), out)
        update(zip, yes = true)
    }

    private fun <T> withUpdateSource(source: Path, body: (Layout) -> T): T {
        val unpacked = layout.hmc.resolve("update").resolve("new")
        try {
            val root = when {
                source.isDirectory() -> source
                source.isRegularFile() -> {
                    unpacked.deleteRecursively()
                    unzip(source, unpacked)
                    unpacked
                }
                else -> throw PackageException("$source is neither a package zip nor a directory")
            }.let(::packageRoot)
            return body(Layout(root))
        } finally {
            unpacked.deleteRecursively()
        }
    }

    private fun describeUpdate(next: Layout, source: Path) {
        val newM = next.manifest()
        val oldM = layout.manifest()
        val problems = newM.verify(next.pack) + listOfNotNull(newM.verifyLauncher(next.launcher(), Platform.current()))
        if (problems.isNotEmpty()) throw PackageException("$source does not match its manifest:\n  " + problems.joinToString("\n  "))
        out("Update: ${oldM.modVersion} (Minecraft ${oldM.minecraft}) -> ${newM.modVersion} (Minecraft ${newM.minecraft}), HeadlessMc ${oldM.headlessmc.version} -> ${newM.headlessmc.version}")
    }

    private fun swapIn(next: Layout): Path {
        val oldM = layout.manifest()
        val backup = layout.hmc.resolve("backup").resolve("${oldM.modVersion}-mc${oldM.minecraft}-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}")
        backup.createDirectories()
        for (dir in listOf("pack", "lib", "bin")) {
            val cur = layout.home.resolve(dir)
            if (cur.exists()) cur.moveTo(backup.resolve(dir))
            next.home.resolve(dir).copyToRecursively(cur, followLinks = false, overwrite = true)
        }
        for (file in listOf("mindcraft", "mindcraft.cmd", "PACKAGE.md", "LICENSE.txt")) {
            val src = next.home.resolve(file)
            val dst = layout.home.resolve(file)
            if (!src.exists() || (dst.exists() && dst.readBytes().contentEquals(src.readBytes()))) continue
            if (dst.exists()) Files.copy(dst, backup.resolve(file), StandardCopyOption.REPLACE_EXISTING)
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        }
        layout.launcher().toFile().setExecutable(true)
        layout.home.resolve("mindcraft").toFile().takeIf { it.exists() }?.setExecutable(true)
        return backup
    }

    fun postUpdate() {
        val m = layout.manifest()
        val loaders = (layout.botNames().map { layout.bot(it).meta().loader } + "fabric").distinct().filter { it in m.loaders }
        setup(yes = true, loaders = loaders)
        for (name in layout.botNames()) {
            val bot = layout.bot(name)
            val config = Launch.readConfig(bot)
            val r = ConfigMigrations.migrate(config, m.configVersion)
            if (r.changed) {
                Files.copy(bot.config, bot.config.resolveSibling("mindcraft.json.v${r.from}.bak"), StandardCopyOption.REPLACE_EXISTING)
                writeAtomically(bot.config, PkgJson.encodeToString(JsonObject.serializer(), r.config))
                out("$name: config migrated from version ${r.from} to ${r.to} (old file kept as mindcraft.json.v${r.from}.bak)")
            }
            val meta = bot.meta()
            val env = hmc.botEnv(bot)
            // `profile add -f` reinstalls the version and fails on 3.0.0-RC8, replace the profile instead
            hmc.run(env, "profile", "remove", name)
            hmc.require(env, "profile", "add", "-n", name, "-d", bot.dir.toString(), *m.loader(meta.loader).hmcVersion(meta.loader, m.minecraft).toTypedArray())
            hmc.require(env, "profile", "edit", name, "vm-args", "--", Launch.vmArgs(meta.memory))
            Launch.syncMods(layout, bot, m, meta.loader)
            out("$name: profile and mods updated")
        }
        out("Update done. Start the bots again with: mindcraft start")
    }

    private fun existing(name: String): BotDir = layout.bot(name).also {
        if (!it.exists()) throw PackageException("no bot named '$name' (bots: ${layout.botNames().joinToString().ifEmpty { "none" }})")
    }

    private fun targets(names: List<String>): List<BotDir> {
        val all = layout.botNames()
        if (names.isEmpty() || names == listOf("--all")) {
            if (all.isEmpty()) throw PackageException("no bots yet: mindcraft bot add <name>")
            return all.map(layout::bot)
        }
        return names.map(::existing)
    }

    private fun confirm(question: String, yes: Boolean): Boolean = yes || ask(question)

    companion object {
        const val RESEARCH_BOT = "research"
        const val EULA_URL = "https://aka.ms/MinecraftEULA"

        fun parseHostPort(s: String): Pair<String, Int> {
            val host = s.substringBeforeLast(':', s).removePrefix("[").removeSuffix("]")
            val port = if (':' in s && !s.endsWith("]")) s.substringAfterLast(':').toIntOrNull() ?: throw UsageException("--server is host[:port]") else 25565
            if (host.isBlank() || port !in 1..65535) throw UsageException("--server is host[:port]")
            return host to port
        }

        fun randomToken(bytes: Int = 24): String {
            val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        }

        fun table(header: List<String>, rows: List<List<String>>): String {
            val widths = header.indices.map { i -> (rows.map { it[i].length } + header[i].length).max() }
            return (listOf(header) + rows).joinToString("\n") { r -> r.mapIndexed { i, c -> c.padEnd(widths[i]) }.joinToString("  ").trimEnd() }
        }

        fun packageRoot(dir: Path): Path {
            if (dir.resolve("pack/manifest.json").exists()) return dir
            val inner = dir.listDirectoryEntries().filter { it.isDirectory() }
            return inner.singleOrNull()?.takeIf { it.resolve("pack/manifest.json").exists() }
                ?: throw PackageException("$dir holds no package (pack/manifest.json)")
        }

        fun unzip(zip: Path, into: Path) {
            into.createDirectories()
            val root = into.toAbsolutePath().normalize()
            ZipInputStream(Files.newInputStream(zip)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val target = root.resolve(e.name).normalize()
                    if (!target.startsWith(root)) throw PackageException("$zip: entry ${e.name} points outside the package")
                    if (e.isDirectory) target.createDirectories()
                    else {
                        target.parent.createDirectories()
                        Files.copy(z, target, StandardCopyOption.REPLACE_EXISTING)
                        if (e.name.endsWith("bin/headlessmc") || e.name.substringAfterLast('/') == "mindcraft") target.toFile().setExecutable(true)
                    }
                }
            }
        }
    }
}
