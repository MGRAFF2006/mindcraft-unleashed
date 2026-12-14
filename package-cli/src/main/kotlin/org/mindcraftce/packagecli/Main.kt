package org.mindcraftce.packagecli

import java.net.BindException
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlin.io.path.absolute
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess

val USAGE = """
    Usage: mindcraft <command> [options]

      setup [--yes] [--loader fabric|neoforge|all]
                                 check Java and the pack's checksums, install the game through HeadlessMc
      bot add <name> [--loader fabric|neoforge] [--server host[:port]] [--api-bind <addr>]
                     [--api-port <port>] [--memory 3G] [--offline]
                                 create bots/<name>/ with its config, .env and HeadlessMc profile
      bot login <name>           log the bot's Minecraft account in (Microsoft device code)
      bot remove <name> [--yes]  delete the bot's folder and account
      bot list                   bots, loaders, API ports and accounts
      andy login [--url <url>]   sign in to Andy API with Mindcraft CE (OAuth device code)
      andy status [--url <url>] [--json]
                                 show Andy API sign-in and account status
      andy logout [--url <url>]  sign out of Andy API and revoke saved tokens
      start [<name>...|--all] [--wait] [--timeout <min>]
                                 launch bots headless, each under a restarting supervisor
      stop [<name>...|--all]       stop bots (and their supervisors)
      restart [<name>...|--all]    stop, then start
      status [--json]            state, health, action, objective, today's cost and budget of every bot
      logs <name> [-f] [-n <lines>] [--source client|console|supervisor|session]
      server add [vanilla|fabric|neoforge] [--port 25565] [--offline-mode] [--public]
                                 a local server, on 127.0.0.1 without a whitelist unless --public
      server eula accept         accept the Minecraft EULA (https://aka.ms/MinecraftEULA) for that server
      server start | stop
      server remove [--yes]      move the server (world included) to hmc/backup/ so another can be added
      server update [--yes]      move a Fabric/NeoForge server to the package's loader version, keeping its world
      mods list [--bot <name>|--server]
                                 every mod in the package and who has it, or one bot's (the server's) mods
      mods search <words...> [--source modrinth|curseforge] [--loader fabric|neoforge]
      mods add <modrinth:<slug>|curseforge:<id>|file.jar> --bot <name>|--server [--version <id>]
                                 give a bot (the server) a mod and the mods it requires (CurseForge needs CURSEFORGE_API_KEY)
      mods remove <loader:modid> [--bot <name>|--server]
                                 take it from one bot (the server), or from all and the package
      mods enable|disable <loader:modid> --bot <name>|--server
      mods update [<loader:modid>...]  newest builds, for everyone that has them
      update [<package.zip|dir>] [--check] [--version <tag>] [--mc <26.1|26.2|26.3>] [--yes]
                                 update from GitHub releases (or a local zip/dir); bots, accounts and settings stay
      web [--port 8070] [--host 127.0.0.1] [--open]
                                 the control UI in a browser: bots, logins, server, logs, settings
                                 (also web-serve; a host other than loopback needs the printed token)
      verify                     check the pack against its manifest
      version
""".trimIndent()

private val VALUE_FLAGS = setOf("--loader", "--server", "--api-bind", "--api-port", "--memory", "--timeout", "--source", "-n", "--port", "--host",
    "--mod-version", "--minecraft", "--compat", "--fabric-loader", "--neoforge", "--source-of", "--version", "--bot", "--mc", "--url")

class Args(raw: List<String>) {
    val positional = mutableListOf<String>()
    private val values = mutableMapOf<String, MutableList<String>>()
    private val switches = mutableSetOf<String>()

    init {
        val it = raw.iterator()
        while (it.hasNext()) {
            val a = it.next()
            when {
                a == "--all" -> switches += a
                a.startsWith("--") && '=' in a -> values.getOrPut(a.substringBefore('=')) { mutableListOf() } += a.substringAfter('=')
                a in VALUE_FLAGS -> values.getOrPut(a) { mutableListOf() } += if (it.hasNext()) it.next() else throw UsageException("$a needs a value")
                a.startsWith("-") && a.length > 1 -> switches += a
                else -> positional += a
            }
        }
    }

    fun value(flag: String): String? = values[flag]?.last()
    fun all(flag: String): List<String> = values[flag].orEmpty()
    fun has(flag: String) = flag in switches

    fun only(vararg allowed: String): Args {
        val unknown = (switches + values.keys) - allowed.toSet()
        if (unknown.isNotEmpty()) throw UsageException("unknown option ${unknown.first()}")
        return this
    }
}

fun main(argv: Array<String>) {
    val code = try {
        run(argv.toList())
    } catch (e: UsageException) {
        System.err.println("mindcraft: ${e.message}\n\n$USAGE")
        2
    } catch (e: PackageException) {
        System.err.println("mindcraft: ${e.message}")
        1
    }
    exitProcess(code)
}

private fun home(): Path {
    System.getProperty("mindcraft.home")?.let { return Path.of(it).absolute() }
    val jar = Path.of(Commands::class.java.protectionDomain.codeSource.location.toURI())
    return jar.parent.parent
}

fun run(argv: List<String>): Int {
    if (argv.isEmpty() || argv.first() in setOf("-h", "--help", "help")) {
        println(USAGE)
        return 0
    }
    val cmd = argv.first()
    val a = Args(argv.drop(1))
    if (cmd == "write-manifest") return writeManifest(a)
    val layout = Layout(home())
    val c = Commands(layout)
    when (cmd) {
        "setup" -> {
            a.only("--yes", "--loader")
            val m = layout.manifest()
            val loaders = when (val l = a.value("--loader") ?: "fabric") {
                "all" -> m.loaders.keys.toList()
                else -> listOf(l).also { m.loader(l) }
            }
            c.setup(a.has("--yes"), loaders)
        }
        "verify" -> {
            a.only()
            c.verify()
        }
        "version" -> {
            val m = layout.manifest()
            println("Mindcraft Unleashed ${m.modVersion}, Minecraft ${m.minecraft} (${m.loaders.entries.joinToString { "${it.key} ${it.value.version}" }}), HeadlessMc ${m.headlessmc.version}, Java ${m.java}")
        }
        "bot" -> when (a.positional.firstOrNull()) {
            "add" -> {
                a.only("--loader", "--server", "--api-bind", "--api-port", "--memory", "--offline")
                val name = a.positional.getOrNull(1) ?: throw UsageException("bot add <name>")
                c.botAdd(name, a.value("--loader") ?: "fabric", a.value("--server"), a.value("--api-bind") ?: "127.0.0.1",
                    a.value("--api-port")?.let { it.toIntOrNull() ?: throw UsageException("--api-port needs a number") },
                    a.value("--memory") ?: "3G", a.has("--offline"))
            }
            "login" -> {
                a.only()
                c.botLogin(a.positional.getOrNull(1) ?: throw UsageException("bot login <name>"))
            }
            "remove", "rm" -> {
                a.only("--yes")
                c.botRemove(a.positional.getOrNull(1) ?: throw UsageException("bot remove <name>"), a.has("--yes"))
            }
            "list", "ls" -> {
                a.only()
                c.botList()
            }
            else -> throw UsageException("bot add|login|remove|list")
        }
        "andy" -> when (a.positional.firstOrNull()) {
            "login" -> {
                a.only("--url")
                c.andyLogin(a.value("--url") ?: AndyOAuth.DEFAULT_BASE_URL)
            }
            "status" -> {
                a.only("--url", "--json")
                c.andyStatus(a.value("--url") ?: AndyOAuth.DEFAULT_BASE_URL, a.has("--json"))
            }
            "logout" -> {
                a.only("--url")
                c.andyLogout(a.value("--url"))
            }
            else -> throw UsageException("andy login|status|logout")
        }
        "research" -> when (a.positional.firstOrNull()) {
            "add" -> {
                a.only("--loader", "--memory")
                c.researchAdd(a.value("--loader"), a.value("--memory") ?: "2G")
            }
            "deep" -> {
                a.only("--stop")
                val mod = a.positional.getOrNull(1) ?: throw UsageException("research deep <mod> [--stop]")
                c.researchDeep(mod, a.has("--stop"))
            }
            else -> throw UsageException("research add [--loader fabric|neoforge] [--memory 2G] | research deep <mod> [--stop]")
        }
        "start" -> {
            a.only("--all", "--wait", "--timeout")
            val timeout = Duration.ofMinutes(a.value("--timeout")?.toLongOrNull() ?: 15)
            return c.start(a.positional, a.has("--wait"), timeout)
        }
        "stop" -> {
            a.only("--all")
            c.stop(a.positional)
        }
        "restart" -> {
            a.only("--all", "--wait", "--timeout")
            c.stop(a.positional)
            return c.start(a.positional, a.has("--wait"), Duration.ofMinutes(a.value("--timeout")?.toLongOrNull() ?: 15))
        }
        "status" -> {
            a.only("--json")
            c.status(a.has("--json"))
        }
        "logs" -> {
            a.only("-f", "--follow", "-n", "--source")
            val name = a.positional.firstOrNull() ?: throw UsageException("logs <name>")
            c.logs(name, a.value("--source") ?: "client", a.has("-f") || a.has("--follow"), a.value("-n")?.toIntOrNull() ?: 50)
        }
        "server" -> when (a.positional.firstOrNull()) {
            "add" -> {
                a.only("--port", "--offline-mode", "--public")
                c.serverAdd(a.positional.getOrNull(1) ?: "vanilla", a.value("--port")?.toIntOrNull() ?: 25565, a.has("--offline-mode"), a.has("--public"))
            }
            "eula" -> {
                a.only()
                if (a.positional.getOrNull(1) != "accept") throw UsageException("server eula accept")
                c.serverEulaAccept()
            }
            "start" -> {
                a.only()
                c.serverStart()
            }
            "stop" -> {
                a.only()
                c.serverStop()
            }
            "remove" -> {
                a.only("--yes")
                c.serverRemove(a.has("--yes"))
            }
            "update" -> {
                a.only("--yes")
                c.serverUpdate(a.has("--yes"))
            }
            else -> throw UsageException("server add|eula accept|start|stop|remove|update")
        }
        "mods" -> mods(layout, a)
        "update" -> {
            a.only("--yes", "--check", "--version", "--mc")
            if (a.has("--check") || a.positional.firstOrNull() == "check") {
                c.updateCheckGithub(a.value("--version"), a.value("--mc"))
            } else if (a.positional.isNotEmpty()) {
                val source = Path.of(a.positional.first()).absolute()
                relaunchOutsideLib(layout, argv)?.let { return it }
                c.update(source, a.has("--yes"))
            } else {
                relaunchOutsideLib(layout, argv)?.let { return it }
                c.updateFromGithub(a.has("--yes"), a.value("--version"), a.value("--mc"))
            }
        }
        "web", "web-serve" -> {
            a.only("--port", "--host", "--open")
            val port = a.value("--port")?.let { it.toIntOrNull()?.takeIf { p -> p in 0..65535 } ?: throw UsageException("--port needs a port number") } ?: WebServer.DEFAULT_PORT
            return web(layout, a.value("--host") ?: "127.0.0.1", port, a.has("--open"))
        }
        "post-update" -> c.postUpdate()
        "supervise" -> return Supervisor(layout, layout.bot(a.positional.single())).run()
        "supervise-server" -> return ServerSupervisor(layout, a.positional.single()).run()
        else -> throw UsageException("unknown command $cmd")
    }
    return 0
}

private fun web(layout: Layout, host: String, port: Int, open: Boolean): Int {
    val m = layout.manifest()
    if (layout.state().javaHome == null) throw PackageException("run `mindcraft setup` first, then `mindcraft web`")
    val loopback = BotConfig.isLoopback(host)
    val tokenFile = layout.hmc.resolve("web.token")
    val (token, created) = if (loopback) null to false else WebSecurity.token(tokenFile)
    val server = try {
        WebServer(layout, host, port, token).start()
    } catch (e: BindException) {
        throw PackageException("cannot listen on $host:$port (${e.message}); is mindcraft web already running? Choose another port with --port")
    } catch (e: NoClassDefFoundError) {
        throw PackageException("this Java (${System.getProperty("java.home")}) has no jdk.httpserver module; run the CLI with a full JDK or JRE (MINDCRAFT_JAVA)")
    }
    val wildcard = host == "0.0.0.0" || host == "::" || host == "[::]"
    val shown = if (wildcard) runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("127.0.0.1") else if (':' in host && !host.startsWith("[")) "[$host]" else host
    val url = "http://$shown:${server.port}/"
    println("Mindcraft Unleashed ${m.modVersion} web UI: $url")
    if (token != null) {
        if (created) {
            println("Access token (shown once, kept in $tokenFile): $token")
            println("Open ${url}?token=$token to sign in.")
        } else println("Access token: in $tokenFile")
    }
    println("Bots started here keep running when you stop this with Ctrl+C.")
    if (open && !WebServer.openBrowser(if (token != null) "${url}?token=$token" else url)) println("Could not open a browser; open $url yourself.")
    val done = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread({
            server.close()
            done.countDown()
        }, "web-shutdown")
    )
    done.await()
    return 0
}

// update replaces lib/ so copy our own jar out first (needed on windows)
private fun relaunchOutsideLib(layout: Layout, argv: List<String>): Int? {
    val cp = System.getProperty("java.class.path")
    val jar = runCatching { Path.of(cp).absolute().normalize() }.getOrNull() ?: return null
    if (!jar.startsWith(layout.lib)) return null
    val copy = layout.hmc.resolve("update").createDirectories().resolve("mindcraft-cli.jar")
    Files.copy(jar, copy, StandardCopyOption.REPLACE_EXISTING)
    val java = Processes.javaExecutable().toString()
    return ProcessBuilder(listOf(java, "-Dmindcraft.home=${layout.home}", "-cp", copy.toString(), Processes.MAIN) + argv)
        .inheritIO().start().waitFor()
}

// :package-cli:assemblePack calls this to make pack/manifest.json
private fun writeManifest(a: Args): Int {
    val dir = Path.of(a.positional.singleOrNull() ?: throw UsageException("write-manifest <packDir>"))
    fun req(flag: String) = a.value(flag) ?: throw UsageException("write-manifest needs $flag")
    val mc = req("--minecraft")
    val loaders = buildMap {
        put("fabric", Manifest.Loader(req("--fabric-loader"), req("--fabric-loader"), "mods"))
        a.value("--neoforge")?.let { put("neoforge", Manifest.Loader(it, it.removePrefix("$mc."), "neoforge-mods")) }
    }
    val sources = a.all("--source-of").associate { it.substringBefore('=') to it.substringAfter('=') }
    val m = Manifest.build(dir, req("--mod-version"), mc, req("--compat"), loaders, sources)
    writeAtomically(dir.resolve("manifest.json"), PkgJson.encodeToString(Manifest.serializer(), m) + "\n")
    println("manifest.json: ${m.files.size} files")
    return 0
}

private fun mods(layout: Layout, a: Args) {
    val lib = ModLibrary(layout, ::println)
    fun target(required: Boolean): ModTarget? = when {
        a.has("--server") -> ModTarget.Server
        a.value("--bot") != null -> a.value("--bot")!!.also { if (!layout.bot(it).exists()) throw PackageException("no bot named '$it'") }.let { ModTarget.Bot(it) }
        required -> throw UsageException("mods ${a.positional.first()} needs --bot <name> or --server")
        else -> null
    }
    fun key() = a.positional.getOrNull(1) ?: throw UsageException("mods ${a.positional.first()} <loader:modid>")
    when (a.positional.firstOrNull()) {
        "list", null -> {
            a.only("--bot", "--server")
            val t = target(false)
            val all = lib.list()
            val shown = if (t == null) all else lib.loaderOf(t)?.let { lib.selection(it, t, all) }.orEmpty()
            if (shown.isEmpty()) return println(if (t == null) "No mods yet: mindcraft mods add modrinth:<slug> --bot <name>" else "${t.id} has no mods")
            for (m in shown) {
                val users = m.targets.entries.sortedBy { it.key }.joinToString { (k, on) -> if (on) k else "$k (off)" }
                    .ifEmpty { "needed by ${lib.requiredBy(m, all).joinToString().ifEmpty { "nothing" }}" }
                println("${m.key.padEnd(32)} ${m.name} ${m.version} (${m.source}, ${m.side}): $users")
            }
            all.map { it.loader }.distinct().flatMap { lib.missing(it) }.forEach { println("warning: $it") }
        }
        "search" -> {
            a.only("--source", "--loader", "--bot", "--server")
            val q = a.positional.drop(1).joinToString(" ").ifBlank { throw UsageException("mods search <words...>") }
            val source = a.value("--source") ?: "modrinth"
            val loader = a.value("--loader") ?: target(false)?.let(lib::loaderOf) ?: defaultLoader(layout)
            for (h in lib.search(source, q, loader)) println("$source:${h.slug ?: h.project}".padEnd(40) + " ${h.name} - ${h.summary.take(80)}")
        }
        "add" -> {
            a.only("--bot", "--server", "--version", "--loader")
            val t = target(true)!!
            val what = a.positional.getOrNull(1) ?: throw UsageException("mods add <modrinth:<slug>|curseforge:<id>|file.jar> --bot <name>|--server")
            val m = if (what.lowercase().endsWith(".jar")) {
                val p = Path.of(what).absolute()
                if (!Files.isRegularFile(p)) throw PackageException("$p does not exist")
                lib.addJar(p, p.fileName.toString(), a.value("--loader"), t)
            } else {
                val source = what.substringBefore(':').takeIf { ':' in what } ?: "modrinth"
                val loader = lib.loaderOf(t) ?: throw PackageException("the server is not a Fabric or NeoForge server")
                lib.install(source, what.substringAfter(':'), loader, t, a.value("--version"))
            }
            println("${t.id} has ${m.name} ${m.version} (${m.key}); it loads at the next start.")
        }
        "remove" -> {
            a.only("--bot", "--server")
            val t = target(false)
            val gone = if (t == null) lib.remove(key()) else lib.unassign(key(), t)
            println(if (gone.isEmpty()) "Removed ${key()} from ${t?.id}" else "Removed from the package: ${gone.joinToString()}")
        }
        "enable", "disable" -> {
            a.only("--bot", "--server")
            val t = target(true)!!
            lib.assign(key(), t, a.positional.first() == "enable")
            println("${key()}: ${a.positional.first()}d for ${t.id}")
        }
        "update" -> {
            a.only()
            val keys = a.positional.drop(1).ifEmpty { lib.list().filter { it.source != "upload" }.map { it.key } }
            keys.forEach { k -> runCatching { lib.update(k) }.onFailure { println("$k: ${it.message}") } }
        }
        else -> throw UsageException("mods list|search|add|remove|enable|disable|update")
    }
}

fun defaultLoader(layout: Layout): String =
    layout.botNames().mapNotNull { runCatching { layout.bot(it).meta().loader }.getOrNull() }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        ?: layout.state().server?.type?.takeIf { it != "vanilla" } ?: "fabric"
