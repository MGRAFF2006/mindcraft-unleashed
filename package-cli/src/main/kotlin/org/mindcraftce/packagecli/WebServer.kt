package org.mindcraftce.packagecli

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.Platform
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import kotlin.io.path.exists
import kotlin.io.path.fileSize

class NeedsConfirmation(message: String) : Exception(message)

private class HttpError(val status: Int, message: String) : Exception(message)

class WebServer(
    private val layout: Layout,
    private val host: String,
    port: Int,
    private val token: String?,
    private val commands: (out: (String) -> Unit) -> Commands = { out -> Commands(layout, out, ask = { throw NeedsConfirmation(it) }) },
    private val jobs: WebJobs = WebJobs(),
    private val modLibrary: (Layout, (String) -> Unit) -> ModLibrary = { l, out -> ModLibrary(l, out) },
    private val releases: GithubReleases = GithubReleases(),
) : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getByName(host), port), 64)
    val port: Int get() = server.address.port
    private val security = WebSecurity(token, if (token == null) WebSecurity.loopbackHosts(host, this.port) else null)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "web").apply { isDaemon = true } }

    fun start(): WebServer {
        server.executor = pool
        server.createContext("/") { ex -> handle(ex) }
        server.start()
        return this
    }

    override fun close() {
        jobs.cancelAll()
        server.stop(0)
        pool.shutdownNow()
    }

    private fun handle(ex: HttpExchange) {
        try {
            ex.responseHeaders.apply {
                add("X-Content-Type-Options", "nosniff")
                add("Referrer-Policy", "no-referrer")
                add("X-Frame-Options", "DENY")
            }
            val headers = ex.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.firstOrNull().orEmpty() }
            val path = ex.requestURI.rawPath
            security.check(WebSecurity.Request(ex.requestMethod, path, headers))?.let { return send(ex, it.status, error(it.message)) }
            if (path.startsWith("/api/")) api(ex, path.removePrefix("/api/").trimEnd('/').split('/').map { URLDecoder.decode(it, Charsets.UTF_8) })
            else static(ex, path)
        } catch (e: HttpError) {
            send(ex, e.status, error(e.message))
        } catch (e: NeedsConfirmation) {
            send(ex, 409, buildJsonObject {
                put("error", e.message)
                put("confirm", true)
            })
        } catch (e: JobConflict) {
            send(ex, 409, error(e.message))
        } catch (e: PackageException) {
            send(ex, 400, error(e.message))
        } catch (e: UsageException) {
            send(ex, 400, error(e.message))
        } catch (e: Exception) {
            runCatching { send(ex, 500, error(e.toString())) }
        } finally {
            ex.close()
        }
    }

    private fun static(ex: HttpExchange, path: String) {
        if (ex.requestMethod != "GET" && ex.requestMethod != "HEAD") throw HttpError(405, "method not allowed")
        val query = query(ex)
        if (path == "/" && token != null && query["token"] != null) {
            if (!security.matches(query["token"]!!)) throw HttpError(401, "wrong token")
            ex.responseHeaders.add("Set-Cookie", security.sessionCookie(query["token"]!!))
            ex.responseHeaders.add("Location", "/")
            ex.sendResponseHeaders(303, -1)
            return
        }
        val (file, type) = when (path) {
            "/", "/index.html" -> "index.html" to "text/html; charset=utf-8"
            "/app.js" -> "app.js" to "text/javascript; charset=utf-8"
            "/app.css" -> "app.css" to "text/css; charset=utf-8"
            "/config.js" -> "config.js" to "text/javascript; charset=utf-8"
            "/mods.js" -> "mods.js" to "text/javascript; charset=utf-8"
            "/deep.js" -> "deep.js" to "text/javascript; charset=utf-8"
            "/favicon.svg" -> "favicon.svg" to "image/svg+xml"
            else -> throw HttpError(404, "not found")
        }
        val bytes = WebServer::class.java.getResourceAsStream("web/$file")?.use { it.readBytes() } ?: throw HttpError(404, "not found")
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Cache-Control", "no-cache")
        ex.responseHeaders.add("Content-Security-Policy",
            "default-src 'self'; script-src 'self'; style-src 'self' https://fonts.googleapis.com; font-src 'self' https://fonts.gstatic.com; img-src 'self' data: https://cdn.modrinth.com https://media.forgecdn.net; media-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
        ex.sendResponseHeaders(200, if (ex.requestMethod == "HEAD") -1 else bytes.size.toLong())
        if (ex.requestMethod != "HEAD") ex.responseBody.use { it.write(bytes) }
    }

    private fun api(ex: HttpExchange, segments: List<String>) {
        val method = ex.requestMethod
        val params = query(ex)
        fun body() = readBody(ex)
        when {
            method == "POST" && segments == listOf("session") -> {
                val supplied = body().str("token") ?: throw HttpError(400, "token missing")
                if (!security.matches(supplied)) throw HttpError(401, "wrong token")
                ex.responseHeaders.add("Set-Cookie", security.sessionCookie(supplied))
                send(ex, 200, ok())
            }
            method == "POST" && segments == listOf("logout") -> {
                ex.responseHeaders.add("Set-Cookie", "${WebSecurity.COOKIE}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0")
                send(ex, 200, ok())
            }
            method == "GET" && segments == listOf("status") -> send(ex, 200, status())
            method == "GET" && segments == listOf("schema") -> send(ex, 200, ConfigSchema.json())
            method == "GET" && segments == listOf("checks") -> send(ex, 200, Checks(layout).all(params["bot"]?.let(::listOf) ?: layout.botNames()))
            method == "GET" && segments == listOf("andy", "auth") -> {
                val baseUrl = params["baseUrl"]?.trim()?.takeIf { it.isNotEmpty() } ?: AndyOAuth.DEFAULT_BASE_URL
                val refresh = params["refresh"] in setOf("1", "true", "yes")
                send(ex, 200, AndyOAuth.statusJson(baseUrl, AndyOAuth.authFile(layout), refreshAccount = refresh))
            }
            method == "POST" && segments == listOf("andy", "login") -> {
                val baseUrl = body().str("baseUrl")?.trim()?.takeIf { it.isNotEmpty() } ?: AndyOAuth.DEFAULT_BASE_URL
                send(ex, 202, submit("andy-login", "Sign in to Mindcraft CE (Andy API)", setOf("andy-login")) { cmds, job ->
                    cmds.andyLogin(
                        baseUrl = baseUrl,
                        onDeviceCode = { url, code -> job.setLogin(url, code) },
                        isCancelled = { job.cancelled },
                    )
                })
            }
            method == "POST" && segments == listOf("andy", "logout") -> {
                val baseUrl = body().str("baseUrl")?.trim()?.takeIf { it.isNotEmpty() }
                AndyOAuth.signOut(baseUrl, AndyOAuth.authFile(layout))
                send(ex, 200, AndyOAuth.statusJson(baseUrl ?: AndyOAuth.DEFAULT_BASE_URL, AndyOAuth.authFile(layout), refreshAccount = false))
            }
            method == "POST" && segments == listOf("setup") -> {
                val manifest = layout.manifest()
                val loaders = (body()["loaders"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content ?: "" }
                    ?: manifest.loaders.keys.toList()
                loaders.firstOrNull { it !in manifest.loaders }?.let {
                    throw UsageException("unknown loader '$it' (${manifest.loaders.keys.joinToString()})")
                }
                send(ex, 202, submit("setup", "Set up Java and Minecraft", setOf("setup", "state")) { cmds, _ ->
                    cmds.setup(yes = true, loaders = loaders)
                })
            }
            method == "POST" && segments == listOf("install") -> {
                val id = body().str("provider") ?: throw HttpError(400, "provider missing")
                val provider = ConfigSchema.provider(id)?.takeIf { it.install.startsWith("npm ") || it.install.startsWith("registry:") }
                    ?: throw UsageException("nothing to install for '$id'")
                send(ex, 202, submit("install", "Install ${provider.label}", setOf("install")) { _, job ->
                    if (provider.install.startsWith("registry:")) {
                        AcpAgents.install(layout, provider.install.removePrefix("registry:"), Checks.firstWord(provider.acpCommand), job::line)
                        job.line("Next: ${provider.auth}.")
                    } else {
                        runNpm(provider, job)
                    }
                })
            }
            method == "GET" && segments == listOf("jobs") -> send(ex, 200, buildJsonObject {
                put("jobs", buildJsonArray { jobs.list().reversed().forEach { add(it.json(Int.MAX_VALUE)) } })
            })
            method == "GET" && segments.size == 2 && segments[0] == "jobs" -> {
                send(ex, 200, job(segments[1]).json(params["since"]?.toIntOrNull() ?: 0))
            }
            method == "POST" && segments.size == 3 && segments[0] == "jobs" && segments[2] == "cancel" -> {
                job(segments[1]).cancel()
                send(ex, 200, ok())
            }

            method == "POST" && segments == listOf("bots") -> {
                val req = body()
                val name = req.str("name") ?: throw HttpError(400, "name missing")
                if (!Layout.NAME.matches(name)) throw UsageException("a bot name is 1-16 letters, digits or _")
                send(ex, 202, submit("add", "Add $name", setOf("bot:$name", "state")) { cmds, _ ->
                    cmds.botAdd(
                        name,
                        req.str("loader") ?: "fabric",
                        req.str("server")?.ifBlank { null },
                        req.str("apiBind")?.ifBlank { null } ?: "127.0.0.1",
                        req.int("apiPort"),
                        req.str("memory")?.ifBlank { null } ?: "3G",
                        offline = req.bool("offline") == true,
                    )
                })
            }
            method == "POST" && segments.size == 2 && segments[0] == "all" && segments[1] in setOf("start", "stop") -> {
                val names = layout.botNames()
                if (names.isEmpty()) throw PackageException("no bots yet")
                val action = segments[1]
                send(ex, 202, submit(action, "${action.replaceFirstChar(Char::uppercase)} all bots", names.map { "bot:$it" }.toSet()) { cmds, _ ->
                    if (action == "start") cmds.start(emptyList(), false, Duration.ofMinutes(15)) else cmds.stop(emptyList())
                })
            }
            segments.size >= 2 && segments[0] == "bots" -> bot(ex, method, segments[1], segments.drop(2), params)

            method == "POST" && segments == listOf("server") -> {
                val req = body()
                val type = req.str("type") ?: "vanilla"
                val port = req.int("port") ?: 25565
                if (port !in 1..65535) throw UsageException("the server port is 1-65535")
                send(ex, 202, submit("server-add", "Install a $type server", setOf("server", "state")) { cmds, _ ->
                    cmds.serverAdd(type, port, offlineMode = req.bool("offlineMode") == true, public = req.bool("public") == true)
                })
            }
            method == "POST" && segments == listOf("server", "eula") -> {
                if (body().bool("accept") != true) throw HttpError(400, "accept the Minecraft EULA (${Commands.EULA_URL}) explicitly")
                send(ex, 200, sync { it.serverEulaAccept() })
            }
            method == "POST" && segments == listOf("server", "mode") -> {
                val offlineMode = body().bool("offlineMode") ?: throw HttpError(400, "offlineMode missing")
                if (jobs.list().any { it.running && "server" in it.keys }) throw JobConflict("the server is busy; wait for its job to finish")
                send(ex, 200, sync { it.serverSetOfflineMode(offlineMode) })
            }
            method == "POST" && segments.size == 2 && segments[0] == "server" && segments[1] in setOf("start", "stop") -> {
                val action = segments[1]
                send(ex, 202, submit("server-$action", "${action.replaceFirstChar(Char::uppercase)} the server", setOf("server")) { cmds, _ ->
                    if (action == "start") cmds.serverStart() else cmds.serverStop()
                })
            }
            method == "GET" && segments == listOf("server", "logs") -> {
                val file = commands {}.serverLogFile(params["source"] ?: "console")
                send(ex, 200, LogTail.read(file, params["offset"]?.toLongOrNull(), params["lines"]?.toIntOrNull() ?: 200))
            }

            method == "POST" && segments == listOf("server", "remove") -> {
                val yes = body().bool("confirm") == true
                if (jobs.list().any { it.running && "server" in it.keys }) throw JobConflict("the server is busy; wait for its job to finish")
                send(ex, 200, sync { it.serverRemove(yes) })
            }
            method == "POST" && segments == listOf("server", "update") -> {
                if (body().bool("confirm") != true) throw NeedsConfirmation("Update the server's loader? Its folder is copied to hmc/backup/ first.")
                send(ex, 202, submit("server-update", "Update the server's loader", setOf("server")) { cmds, _ -> cmds.serverUpdate(yes = true) })
            }
            segments.firstOrNull() == "mods" -> mods(ex, method, segments.drop(1), params)
            segments.firstOrNull() == "knowledge" -> knowledge(ex, method, segments.drop(1))

            method == "GET" && segments == listOf("env") -> send(ex, 200, commands {}.packageEnv())
            method == "POST" && segments == listOf("env") -> {
                val changes = envChanges(body())
                send(ex, 200, sync { it.packageEnvUpdate(changes) })
            }

            method == "GET" && segments == listOf("update", "latest") -> {
                val res = releases.check(layout.manifest(), params["version"]?.ifBlank { null }, params["mc"]?.ifBlank { null })
                send(ex, 200, res.json())
            }
            method == "POST" && segments == listOf("update", "github") -> {
                val req = body()
                val version = req.str("version")?.trim()?.ifEmpty { null }
                val mc = req.str("mc")?.trim()?.ifEmpty { null }
                val safeRef = Regex("""^[A-Za-z0-9._+-]{1,40}$""")
                if (version != null && !safeRef.matches(version)) throw UsageException("invalid version '$version'")
                if (mc != null && !safeRef.matches(mc)) throw UsageException("invalid mc version '$mc'")
                if (req.bool("confirm") != true) {
                    val target = version ?: "the latest GitHub release"
                    throw NeedsConfirmation("Download $target from ${releases.repo} and replace pack/, lib/ and bin/ (old ones go to hmc/backup/)?")
                }
                if (Platform.current().windows) {
                    val flags = buildList {
                        if (version != null) add("--version $version")
                        if (mc != null) add("--mc $mc")
                    }.joinToString(" ").let { if (it.isEmpty()) "" else " $it" }
                    throw PackageException("on Windows, stop mindcraft web and run `mindcraft update$flags` in a terminal (the running UI keeps lib/ open)")
                }
                val title = if (version != null) "Update to $version from GitHub" else "Update from GitHub"
                send(ex, 202, submit("update", title, setOf("*")) { _, job -> runGithubUpdate(version, mc, job) })
            }
            method == "POST" && segments == listOf("update", "check") -> {
                val source = Path.of(body().str("path") ?: throw HttpError(400, "path missing")).toAbsolutePath()
                send(ex, 200, sync { it.updateCheck(source) })
            }
            method == "POST" && segments == listOf("update", "apply") -> {
                val req = body()
                val source = Path.of(req.str("path") ?: throw HttpError(400, "path missing")).toAbsolutePath()
                if (req.bool("confirm") != true) throw NeedsConfirmation("Replace pack/, lib/ and bin/ with $source (the old ones go to hmc/backup/)?")
                if (Platform.current().windows) throw PackageException("on Windows, stop mindcraft web and run `mindcraft update $source` in a terminal (the running UI keeps lib/ open)")
                send(ex, 202, submit("update", "Update from ${source.fileName}", setOf("*")) { _, job -> runUpdate(source, job) })
            }
            else -> throw HttpError(404, "no such API: $method /api/${segments.joinToString("/")}")
        }
    }

    private fun bot(ex: HttpExchange, method: String, name: String, rest: List<String>, params: Map<String, String>) {
        if (!Layout.NAME.matches(name) || !layout.bot(name).exists()) throw HttpError(404, "no bot named '$name'")
        val keys = setOf("bot:$name")
        when {
            method == "GET" && rest == listOf("settings") -> send(ex, 200, commands {}.botSettings(name))
            method == "POST" && rest == listOf("offline") -> {
                val offline = readBody(ex).bool("offline") ?: throw HttpError(400, "offline missing")
                if (jobs.list().any { it.running && "bot:$name" in it.keys }) throw JobConflict("$name is busy; wait for its job to finish")
                send(ex, 200, sync { it.botSetOffline(name, offline) })
            }
            method == "GET" && rest == listOf("config") -> send(ex, 200, configView(name))
            method == "POST" && rest == listOf("config") -> {
                if (jobs.list().any { it.running && "bot:$name" in it.keys }) throw JobConflict("$name is busy; wait for its job to finish")
                val changed = ConfigEdit(layout, layout.bot(name)).apply(readBody(ex))
                val running = SupervisorLock.held(layout.bot(name).lock)
                send(ex, 200, JsonObject(configView(name) + mapOf(
                    "changed" to JsonArray(changed.map(::JsonPrimitive)),
                    "restart" to JsonPrimitive(running && changed.isNotEmpty()),
                )))
            }
            method == "GET" && rest == listOf("models") -> send(
                ex,
                200,
                ConfigEdit(layout, layout.bot(name)).modelsJson(
                    params["role"] ?: "llm",
                    params["provider"],
                    params["baseUrl"],
                    params["authMethod"],
                    refresh = params["refresh"] == "1",
                ),
            )
            method == "GET" && rest == listOf("agent") -> {
                send(ex, 200, ConfigEdit(layout, layout.bot(name)).agentStatus(params["role"] ?: "llm", params["provider"]))
            }
            method == "POST" && rest == listOf("agent", "signin") -> {
                val req = readBody(ex)
                val agent = ConfigEdit(layout, layout.bot(name)).agent(req.str("role") ?: "llm", req.str("provider"))
                send(ex, 202, submit("signin", "Sign in to ${agent.provider.label}", setOf("signin")) { _, job ->
                    signIn(agent, req.str("method"), job)
                })
            }
            method == "GET" && rest == listOf("profile") -> send(ex, 200, ConfigEdit(layout, layout.bot(name)).profile(params["name"] ?: "default"))
            method == "POST" && rest == listOf("profile") -> {
                ConfigEdit(layout, layout.bot(name)).saveProfile(params["name"] ?: "default", readBody(ex))
                send(ex, 200, ok())
            }
            method == "POST" && rest == listOf("settings") -> {
                val req = readBody(ex)
                send(ex, 200, sync {
                    it.botConfigure(
                        name,
                        server = req.str("server"),
                        memory = req.str("memory")?.ifBlank { null },
                        apiPort = req.int("apiPort"),
                        apiBind = req.str("apiBind")?.ifBlank { null },
                        env = envChanges(req),
                    )
                })
            }
            method == "POST" && rest == listOf("remove") -> {
                val yes = readBody(ex).bool("confirm") == true
                if (jobs.list().any { it.running && "bot:$name" in it.keys }) throw JobConflict("$name is busy; wait for its job to finish")
                send(ex, 200, sync { it.botRemove(name, yes) })
            }
            method == "POST" && rest == listOf("start") -> {
                send(ex, 202, submit("start", "Start $name", keys) { cmds, _ -> cmds.start(listOf(name), false, Duration.ofMinutes(15)) })
            }
            method == "POST" && rest == listOf("stop") -> {
                send(ex, 202, submit("stop", "Stop $name", keys) { cmds, _ -> cmds.stop(listOf(name)) })
            }
            method == "POST" && rest == listOf("restart") -> send(ex, 202, submit("restart", "Restart $name", keys) { cmds, _ ->
                cmds.stop(listOf(name))
                cmds.start(listOf(name), false, Duration.ofMinutes(15))
            })
            method == "POST" && rest == listOf("login") -> send(ex, 202, submit("login", "Log in $name", keys + "login") { cmds, job ->
                cmds.botLogin(name) { proc ->
                    job.process = proc
                    if (job.cancelled) job.cancel()
                }
            })
            method == "POST" && rest == listOf("dashboard") -> {
                val api = Launch.api(layout, layout.bot(name))
                if (!api.enabled) throw PackageException("$name has api.enabled false")
                val base = "http://${ModApi.of(api).address}/"
                val url = if (api.authKey.isBlank()) base else "$base?token=${URLEncoder.encode(api.authKey, Charsets.UTF_8)}"
                send(ex, 200, buildJsonObject { put("url", url) })
            }
            rest.firstOrNull() == "training" && rest.size <= 2 && rest.getOrNull(1)?.let { it in TRAINING_ROUTES } != false && method in setOf("GET", "POST") -> {
                if (!SupervisorLock.held(layout.bot(name).lock)) throw HttpError(409, "$name is not running; start it to share its sessions")
                val api = Launch.api(layout, layout.bot(name))
                if (!api.enabled) throw PackageException("$name has api.enabled false")
                val body = if (method == "POST") {
                    ex.requestBody.use { it.readNBytes(MAX_BODY + 1) }.also {
                        if (it.size > MAX_BODY) throw HttpError(413, "request too large")
                    }
                } else {
                    null
                }
                val timeout = if (rest.getOrNull(1) == "share" || rest.getOrNull(1) == "delete") Duration.ofMinutes(15) else Duration.ofSeconds(60)
                val (status, type, bytes) = ModApi.of(api).forward(method, "/api/" + rest.joinToString("/"), body, timeout)
                    ?: throw HttpError(502, "$name's API did not answer")
                ex.responseHeaders.set("Content-Type", type)
                ex.responseHeaders.set("Cache-Control", "no-store")
                if (type.startsWith("application/zip")) {
                    ex.responseHeaders.set("Content-Disposition", "attachment; filename=\"$name-trace.zip\"")
                }
                ex.sendResponseHeaders(status, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            method == "GET" && rest == listOf("logs") -> {
                val file = commands {}.logFile(name, params["source"] ?: "client")
                send(ex, 200, LogTail.read(file, params["offset"]?.toLongOrNull(), params["lines"]?.toIntOrNull() ?: 200))
            }
            else -> throw HttpError(404, "no such API: $method /api/bots/$name/${rest.joinToString("/")}")
        }
    }

    private fun library(out: (String) -> Unit = {}) = modLibrary(layout, out)

    private fun mods(ex: HttpExchange, method: String, rest: List<String>, params: Map<String, String>) {
        fun loader(v: String?) = v?.takeIf { it in setOf("fabric", "neoforge") } ?: throw HttpError(400, "loader is fabric or neoforge")
        fun need(v: String?, what: String) = v?.ifBlank { null } ?: throw HttpError(400, "$what missing")
        fun target(v: String?): ModTarget {
            val id = need(v, "target")
            if (id == ModTarget.SERVER) {
                if (layout.state().server == null) throw HttpError(404, "no local server")
                return ModTarget.Server
            }
            if (!Layout.NAME.matches(id) || !layout.bot(id).exists()) throw HttpError(404, "no bot named '$id'")
            return ModTarget.Bot(id)
        }
        fun checkNotBusy() {
            if (jobs.list().any { it.running && "mods" in it.keys }) {
                throw JobConflict("mods are being changed; wait for that job to finish")
            }
        }
        when {
            method == "GET" && rest.isEmpty() -> send(ex, 200, modsView(params["target"]?.let(::target)))
            method == "GET" && rest == listOf("search") -> {
                val hits = library().search(need(params["source"], "source"), params["q"].orEmpty(), loader(params["loader"]))
                send(ex, 200, buildJsonObject { put("hits", buildJsonArray { hits.forEach { add(it.json()) } }) })
            }
            method == "GET" && rest == listOf("files") -> {
                val files = library().files(need(params["source"], "source"), need(params["project"], "project"), loader(params["loader"]))
                send(ex, 200, buildJsonObject { put("files", buildJsonArray { files.forEach { add(it.json()) } }) })
            }
            method == "GET" && rest == listOf("updates") -> {
                val updates = library().updates()
                send(ex, 200, buildJsonObject {
                    put("updates", buildJsonObject { updates.forEach { (k, f) -> put(k, f.json()) } })
                })
            }
            method == "POST" && rest == listOf("install") -> {
                val req = readBody(ex)
                val modTarget = target(req.str("target"))
                val lib = library()
                val modLoader = lib.loaderOf(modTarget) ?: throw PackageException("the server is not a Fabric or NeoForge server")
                val source = need(req.str("source"), "source")
                val project = need(req.str("project"), "project")
                send(ex, 202, submit("mods", "Add ${req.str("name") ?: project} to ${label(modTarget)}", setOf("mods")) { _, job ->
                    val entry = library(job::line).install(source, project, modLoader, modTarget, req.str("fileId")?.ifBlank { null })
                    job.line("${label(modTarget).replaceFirstChar(Char::uppercase)} has ${entry.name} ${entry.version}. ${restartNote(modTarget)}")
                })
            }
            method == "POST" && rest == listOf("upload") -> {
                checkNotBusy()
                val name = need(params["name"], "name")
                val modTarget = target(params["target"])
                val tmp = Files.createTempFile("mindcraft-upload-", ".jar")
                try {
                    ex.requestBody.use { input ->
                        Files.newOutputStream(tmp).use { output ->
                            val buf = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > MAX_JAR) throw HttpError(413, "jars are at most ${MAX_JAR / 1_048_576} MB")
                                output.write(buf, 0, n)
                            }
                        }
                    }
                    val entry = library().addJar(tmp, name, target = modTarget)
                    send(ex, 200, buildJsonObject {
                        put("ok", true)
                        put("key", entry.key)
                        put("output", buildJsonArray {
                            add(JsonPrimitive("${label(modTarget).replaceFirstChar(Char::uppercase)} has ${entry.name} ${entry.version}. ${restartNote(modTarget)}"))
                        })
                    })
                } finally {
                    tmp.toFile().delete()
                }
            }
            method == "POST" && rest == listOf("update") -> {
                val key = need(readBody(ex).str("key"), "key")
                send(ex, 202, submit("mods", "Update $key", setOf("mods")) { _, job ->
                    library(job::line).update(key)?.let {
                        job.line("Now ${it.name} ${it.version} for everyone that has it. ${restartNote(null)}")
                    }
                })
            }
            method == "POST" && rest == listOf("assign") -> {
                checkNotBusy()
                val req = readBody(ex)
                val modTarget = target(req.str("target"))
                library().assign(need(req.str("key"), "key"), modTarget, req.bool("on") != false)
                send(ex, 200, JsonObject(modsView(modTarget) + mapOf("note" to JsonPrimitive(restartNote(modTarget)))))
            }
            method == "POST" && rest == listOf("unassign") -> {
                checkNotBusy()
                val req = readBody(ex)
                val modTarget = target(req.str("target"))
                val lines = mutableListOf<String>()
                val gone = library { lines += it }.unassign(need(req.str("key"), "key"), modTarget)
                val prefix = if (gone.isNotEmpty()) {
                    val pronoun = if (gone.size == 1) "it" else "them"
                    "Removed ${gone.joinToString()}; nothing else had $pronoun. "
                } else {
                    lines.joinToString(" ") + ". "
                }
                send(ex, 200, JsonObject(modsView(modTarget) + mapOf("note" to JsonPrimitive(prefix + restartNote(modTarget)))))
            }
            method == "POST" && rest == listOf("jar") -> {
                checkNotBusy()
                val req = readBody(ex)
                val modTarget = target(req.str("target"))
                library().setHandJar(modTarget, need(req.str("file"), "file"), req.bool("on") != false)
                send(ex, 200, JsonObject(modsView(modTarget) + mapOf("note" to JsonPrimitive(restartNote(modTarget)))))
            }
            method == "POST" && rest == listOf("disable-problems") -> {
                checkNotBusy()
                val modTarget = target(readBody(ex).str("target"))
                val off = library().disableProblems(modTarget)
                val note = if (off.isEmpty()) {
                    "Nothing to switch off."
                } else {
                    "Switched off for ${label(modTarget)}: ${off.joinToString()}. Start it again when you are ready."
                }
                send(ex, 200, JsonObject(modsView(modTarget) + mapOf("note" to JsonPrimitive(note))))
            }
            method == "GET" && rest == listOf("configs") -> {
                val lib = library()
                send(ex, 200, ModConfigs(layout, lib).files(lib.get(need(params["key"], "key"))))
            }
            method == "GET" && rest == listOf("config") -> {
                val configs = ModConfigs(layout, library())
                val text = configs.read(configs.place(need(params["scope"], "scope"), params["bot"]), need(params["path"], "path"))
                send(ex, 200, buildJsonObject { put("text", text) })
            }
            method == "POST" && rest == listOf("config") -> {
                val req = readBody(ex)
                val configs = ModConfigs(layout, library())
                val place = configs.place(need(req.str("scope"), "scope"), req.str("bot"))
                val path = need(req.str("path"), "path")
                if (req.bool("delete") == true) {
                    configs.delete(place, path)
                } else {
                    configs.write(place, path, req.str("text") ?: throw HttpError(400, "text missing"))
                }
                val note = if (place.scope == "package") {
                    "Saved for every bot and the server; each gets it at its next start."
                } else {
                    "Saved for ${place.label}" + if (running(place)) "; restart it to load the change." else "."
                }
                send(ex, 200, buildJsonObject {
                    put("ok", true)
                    put("note", note)
                })
            }
            else -> throw HttpError(404, "no such API: $method /api/mods/${rest.joinToString("/")}")
        }
    }

    private fun knowledge(ex: HttpExchange, method: String, rest: List<String>) {
        val knowledge = ModKnowledge(layout)
        when {
            method == "GET" && rest.isEmpty() -> send(ex, 200, knowledgeView())
            method == "POST" && rest == listOf("want") -> {
                val req = readBody(ex)
                knowledge.want(req.str("mod")?.ifBlank { null } ?: throw HttpError(400, "mod missing"), req.bool("on") != false)
                send(ex, 200, knowledgeView())
            }
            method == "GET" && rest == listOf("deep") -> {
                val params = query(ex)
                val mod = params["mod"]?.ifBlank { null } ?: throw HttpError(400, "mod missing")
                send(ex, 200, knowledge.deepDetail(mod, params["version"]?.ifBlank { null }))
            }
            method == "POST" && rest == listOf("deep") -> {
                val req = readBody(ex)
                val mod = req.str("mod")?.ifBlank { null } ?: throw HttpError(400, "mod missing")
                if (req.bool("stop") == true) {
                    knowledge.deep(mod, stop = true)
                    send(ex, 200, knowledgeView())
                    return
                }
                send(ex, 202, submit("research", "Deep research of $mod", setOf("bot:${Commands.RESEARCH_BOT}", "research")) { cmds, _ ->
                    cmds.researchDeep(mod, false)
                })
            }
            method == "POST" && rest == listOf("researcher") -> {
                val req = readBody(ex)
                req.str("mod")?.ifBlank { null }?.let { knowledge.want(it) }
                val existing = knowledge.researcher()
                val loader = req.str("loader")?.takeIf { it in setOf("fabric", "neoforge") }
                if (existing["exists"] == JsonPrimitive(true) && loader != null && (existing["loader"] as JsonPrimitive).content != loader) {
                    throw PackageException("the research bot runs ${(existing["loader"] as JsonPrimitive).content}; this mod is for $loader")
                }
                send(ex, 202, submit("research", "Start the research bot", setOf("bot:${Commands.RESEARCH_BOT}", "research")) { cmds, job ->
                    if (existing["exists"] != JsonPrimitive(true)) cmds.researchAdd(loader, "2G")
                    val bot = layout.bot(Commands.RESEARCH_BOT)
                    if (bot.meta().account == null && !bot.meta().offline) {
                        job.line("The research bot needs a Minecraft account: log it in (a playing bot's account works, it plays alone).")
                        return@submit
                    }
                    if (SupervisorLock.held(bot.lock)) {
                        job.line("The research bot is already running; it takes the requested mod next.")
                    } else {
                        cmds.start(listOf(bot.name), false, Duration.ofMinutes(15))
                    }
                })
            }
            else -> throw HttpError(404, "no such API: $method /api/knowledge/${rest.joinToString("/")}")
        }
    }

    private fun knowledgeView(): JsonObject {
        val lib = library()
        val knowledge = ModKnowledge(layout)
        val all = lib.list()
        return buildJsonObject {
            put("researcher", knowledge.researcher())
            put("wanted", buildJsonArray { knowledge.wanted().forEach { add(JsonPrimitive(it)) } })
            put("mods", buildJsonArray {
                all.filter { !it.dependency || it.targets.isNotEmpty() }.forEach { mod ->
                    add(buildJsonObject {
                        put("key", mod.key)
                        put("modId", mod.modId)
                        put("name", mod.name)
                        put("version", mod.version)
                        put("loader", mod.loader)
                        put("icon", mod.icon)
                        put("side", mod.side)
                        put("usedBy", buildJsonArray { mod.targets.filterValues { it }.keys.sorted().forEach { add(JsonPrimitive(it)) } })
                        put("knowledge", knowledge.of(mod.modId, mod.version))
                    })
                }
            })
        }
    }

    private fun label(target: ModTarget) = if (target == ModTarget.Server) "the server" else target.id

    private fun running(place: ModConfigs.Place) = when (place.scope) {
        "bot" -> SupervisorLock.held(layout.bot(place.bot!!).lock)
        "server" -> SupervisorLock.held(layout.server.resolve("run/supervisor.lock"))
        else -> false
    }

    private fun running(target: ModTarget) = when (target) {
        is ModTarget.Bot -> SupervisorLock.held(layout.bot(target.name).lock)
        ModTarget.Server -> SupervisorLock.held(layout.server.resolve("run/supervisor.lock"))
    }

    private fun restartNote(target: ModTarget?): String = when {
        target == null -> "Running bots and the server load it after a restart."
        running(target) -> "Restart ${label(target)} to load it."
        else -> "It loads at ${if (target == ModTarget.Server) "the server's" else "${target.id}'s"} next start."
    }

    private fun modsView(target: ModTarget?): JsonObject {
        val lib = library()
        val state = layout.state()
        val all = lib.list()
        val knowledge = ModKnowledge(layout)
        val targetObj = target?.let { t ->
            buildJsonObject {
                put("id", t.id)
                put("label", if (t == ModTarget.Server) "Local server" else t.id)
                put("loader", lib.loaderOf(t))
                put("running", running(t))
            }
        } ?: JsonObject(emptyMap())

        return JsonObject(lib.json(target) + mapOf(
            "target" to targetObj,
            "knowledge" to buildJsonObject {
                all.filter { target == null || target.id in it.targets }.forEach { mod ->
                    put(mod.key, knowledge.of(mod.modId, mod.version))
                }
            },
            "researcher" to knowledge.researcher(),
            "packIds" to buildJsonArray {
                target?.let(lib::loaderOf)?.let { loader ->
                    lib.packOwn(loader).sorted().forEach { add(JsonPrimitive(it)) }
                }
            },
            "bots" to buildJsonArray {
                layout.botNames().forEach { name ->
                    val meta = runCatching { layout.bot(name).meta() }.getOrNull() ?: return@forEach
                    add(buildJsonObject {
                        put("name", name)
                        put("loader", meta.loader)
                        put("research", meta.research)
                        put("running", SupervisorLock.held(layout.bot(name).lock))
                        put("mods", all.count { it.targets[name] == true })
                    })
                }
            },
            "server" to buildJsonObject {
                state.server?.let { srv ->
                    put("type", srv.type)
                    put("running", SupervisorLock.held(layout.server.resolve("run/supervisor.lock")))
                    put("mods", all.count { it.targets[ModTarget.SERVER] == true })
                }
            },
            "warnings" to buildJsonArray {
                val loaders = target?.let(lib::loaderOf)?.let(::listOf) ?: all.map { it.loader }.distinct()
                loaders.flatMap { lib.missing(it) }.forEach { add(JsonPrimitive(it)) }
            },
        ))
    }

    private fun configView(name: String): JsonObject {
        val bot = layout.bot(name)
        val view = runCatching { ConfigEdit(layout, bot).view() }.getOrElse { e ->
            buildJsonObject { put("error", e.message ?: e.toString()) }
        }
        return JsonObject(view + mapOf(
            "checks" to Checks(layout).all(listOf(name))["bots"]!!.let { (it as JsonObject)[name]!! },
            "running" to JsonPrimitive(SupervisorLock.held(bot.lock)),
        ))
    }

    private fun signIn(agent: ConfigEdit.AgentLaunch, method: String?, job: WebJob) {
        if (agent.provider.id == "claude-code") {
            // claude code's acp adapter doesn't support authenticate, run its cli login directly
            val claude = Checks.which("claude", agent.env.entries.firstOrNull { it.key.equals("PATH", true) }?.value)
                ?: throw PackageException("the claude CLI is not on PATH; install Claude Code (https://claude.com/claude-code) and run `claude auth login`")
            job.line("$ claude auth login   (a browser window opens; finish the sign-in there)")
            val proc = ProcessBuilder(claude.toString(), "auth", "login")
                .redirectErrorStream(true)
                .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
                .also {
                    it.environment().clear()
                    it.environment().putAll(agent.env)
                }
                .start()
            job.process = proc
            proc.inputStream.bufferedReader().forEachLine { job.line(Secrets.scrub(it)) }
            if (proc.waitFor() != 0) throw PackageException("claude auth login failed; run it in a terminal")
        } else {
            val id = method?.ifBlank { null }
                ?: agent.authMethod
                ?: agent.provider.authMethods.firstOrNull { !Regex("api[-_]?key").containsMatchIn(it) }
                ?: throw PackageException("${agent.provider.label} offers no browser sign-in; set an API key instead")
            job.line("Starting ${agent.provider.label} and signing in with '$id'; a browser window opens if it needs you (up to 5 minutes)")
            val result = AcpAgents.probe(agent.command, agent.env, id)
            if (result["ok"] != JsonPrimitive(true)) {
                throw PackageException((result["error"] as? JsonPrimitive)?.content ?: "sign-in failed")
            }
        }
        ConfigEdit.forgetProbes()
        val detail = AcpAgents.signedIn(agent.provider.id, agent.env)?.let {
            if (it) "The CLI confirms it." else "The CLI does not see it yet."
        }.orEmpty()
        job.line("Signed in. $detail")
    }

    private fun runNpm(provider: ConfigSchema.Provider, job: WebJob) {
        val npm = Checks.which(if (Platform.current().windows) "npm.cmd" else "npm", System.getenv("PATH"))
            ?: throw PackageException("npm is not on PATH; install Node.js (https://nodejs.org) first")
        val args = provider.install.split(' ').drop(1)
        job.line("$ npm ${args.joinToString(" ")}")
        val proc = ProcessBuilder(listOf(npm.toString()) + args)
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
            .start()
        job.process = proc
        proc.inputStream.bufferedReader().forEachLine { job.line(Secrets.scrub(it)) }
        val code = proc.waitFor()
        if (code != 0) throw PackageException("npm failed (exit $code); a global install may need permissions, run it in a terminal")
        job.line("Installed. ${provider.auth.replaceFirstChar(Char::uppercase)}.")
    }

    private fun runUpdate(source: Path, job: WebJob) {
        // update runs in its own process so it can replace lib/ while this server runs
        val proc = ProcessBuilder(Processes.selfCommand(layout, "update", source.toString(), "--yes"))
            .directory(layout.home.toFile())
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
            .start()
        job.process = proc
        proc.inputStream.bufferedReader().forEachLine(job::line)
        val code = proc.waitFor()
        if (code != 0) throw PackageException("update failed (exit $code)")
        job.line("Restart mindcraft web to use the new version.")
    }

    private fun runGithubUpdate(version: String?, mc: String?, job: WebJob) {
        val args = mutableListOf("update", "--yes")
        if (version != null) args += listOf("--version", version)
        if (mc != null) args += listOf("--mc", mc)
        val proc = ProcessBuilder(Processes.selfCommand(layout, *args.toTypedArray()))
            .directory(layout.home.toFile())
            .redirectErrorStream(true)
            .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
            .start()
        job.process = proc
        proc.inputStream.bufferedReader().forEachLine(job::line)
        val code = proc.waitFor()
        if (code != 0) throw PackageException("update failed (exit $code)")
        job.line("Restart mindcraft web to use the new version.")
    }

    private fun status(): JsonObject {
        val all = commands {}.statusJson(details = true)
        val state = layout.state()
        val manifest = runCatching { layout.manifest() }.getOrNull()
        val sharedEnv = DotEnv.read(layout.envFile)
        return buildJsonObject {
            put("package", buildJsonObject {
                put("home", layout.home.toString())
                put("modVersion", manifest?.modVersion)
                put("minecraft", manifest?.minecraft)
                put("compat", manifest?.compat)
                put("loaders", buildJsonArray {
                    manifest?.loaders?.forEach { (name, info) ->
                        add(buildJsonObject {
                            put("name", name)
                            put("version", info.version)
                            put("installed", name in state.installed)
                        })
                    }
                })
                put("headlessmc", manifest?.headlessmc?.version)
                put("javaRequired", manifest?.java)
                put("javaHome", state.javaHome)
                put("setup", state.javaHome != null && state.installed.isNotEmpty())
                put("platform", Platform.current().id)
                put("cliJava", Runtime.version().feature())
                val andyCreds = AndyOAuth.load(AndyOAuth.authFile(layout))
                put("andy", buildJsonObject {
                    put("signedIn", andyCreds != null)
                    put("origin", andyCreds?.apiOrigin ?: AndyOAuth.DEFAULT_ORIGIN)
                    put("accountId", andyCreds?.accountId.orEmpty())
                    put("username", andyCreds?.username.orEmpty())
                    put("email", andyCreds?.email.orEmpty())
                    put("tier", andyCreds?.tier.orEmpty())
                })
                put("llmKey", andyCreds != null ||
                    !sharedEnv["ANDY_API_KEY"].isNullOrBlank() || !System.getenv("ANDY_API_KEY").isNullOrBlank() ||
                    !sharedEnv["OPENROUTER_API_KEY"].isNullOrBlank() || !System.getenv("OPENROUTER_API_KEY").isNullOrBlank())
            })
            put("web", buildJsonObject {
                put("host", host)
                put("port", port)
                put("token", token != null)
            })
            put("server", all["server"] ?: JsonObject(emptyMap()))
            put("bots", all["bots"] ?: JsonArray(emptyList()))
            put("jobs", buildJsonArray { jobs.list().filter { it.running }.forEach { add(it.json(Int.MAX_VALUE)) } })
        }
    }

    private fun job(id: String) = jobs.get(id) ?: throw HttpError(404, "no job $id")

    private fun submit(kind: String, title: String, keys: Set<String>, body: (Commands, WebJob) -> Unit): JsonObject {
        val job = jobs.submit(kind, title, keys) { job -> body(commands(job::line), job) }
        return buildJsonObject { put("job", job.id) }
    }

    private fun sync(body: (Commands) -> Unit): JsonObject {
        val lines = mutableListOf<String>()
        body(commands { lines += Secrets.scrub(it) })
        return buildJsonObject {
            put("ok", true)
            put("output", buildJsonArray { lines.forEach { add(JsonPrimitive(it)) } })
        }
    }

    private fun envChanges(b: JsonObject): Map<String, String?> = (b["env"] as? JsonObject)?.mapValues { (_, v) ->
        if (v is JsonNull) null else (v as? JsonPrimitive)?.contentOrNull ?: throw HttpError(400, "env values are strings or null")
    }.orEmpty()

    private fun readBody(ex: HttpExchange): JsonObject {
        val bytes = ex.requestBody.use { it.readNBytes(MAX_BODY + 1) }
        if (bytes.size > MAX_BODY) throw HttpError(413, "request too large")
        if (bytes.isEmpty()) return JsonObject(emptyMap())
        return runCatching { PkgJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject }.getOrElse { throw HttpError(400, "the body is not a JSON object") }
    }

    private fun query(ex: HttpExchange): Map<String, String> = ex.requestURI.rawQuery?.split('&')?.filter { '=' in it }?.associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }.orEmpty()

    private fun send(ex: HttpExchange, status: Int, body: JsonElement) {
        val bytes = PkgJson.encodeToString(JsonElement.serializer(), body).toByteArray()
        ex.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        ex.responseHeaders.set("Cache-Control", "no-store")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun ok() = buildJsonObject { put("ok", true) }

    private fun error(message: String?) = buildJsonObject { put("error", message ?: "error") }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.intOrNull ?: it.content.ifBlank { null }?.let { s -> s.toIntOrNull() ?: throw HttpError(400, "$k is not a number") } }
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

    companion object {
        const val DEFAULT_PORT = 8070
        private const val MAX_BODY = 1024 * 1024
        private const val MAX_JAR = 256L * 1024 * 1024
        private val TRAINING_ROUTES = setOf("capture", "preview", "export", "share", "autoshare", "delete", "label")

        fun openBrowser(url: String): Boolean {
            val platform = Platform.current()
            val cmd = when {
                platform.windows -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
                platform.os == "macos" -> listOf("open", url)
                else -> listOf("xdg-open", url)
            }
            return runCatching {
                ProcessBuilder(cmd)
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                true
            }.getOrDefault(false)
        }
    }
}

object LogTail {
    private const val MAX_READ = 1 shl 20

    fun read(file: Path, offset: Long?, lines: Int): JsonObject {
        if (!file.exists()) {
            return buildJsonObject {
                put("file", file.toString())
                put("exists", false)
                put("offset", 0)
                put("lines", JsonArray(emptyList()))
            }
        }
        val size = file.fileSize()
        val reset = offset != null && offset > size
        val from = if (offset == null || reset) maxOf(0L, size - 256 * 1024) else offset
        val start = minOf(from, size)
        val len = minOf(size - start, MAX_READ.toLong()).toInt()
        val buf = ByteBuffer.allocate(len)
        Files.newByteChannel(file).use { ch ->
            ch.position(start)
            while (buf.hasRemaining() && ch.read(buf) > 0) {}
        }
        var bytes = buf.array().copyOf(buf.position())
        val skipPartialHead = (offset == null || reset) && start > 0
        if (skipPartialHead) {
            bytes.indexOfFirst { it == '\n'.code.toByte() }.takeIf { it >= 0 }?.let {
                bytes = bytes.copyOfRange(it + 1, bytes.size)
            }
        }
        val lastNl = bytes.indexOfLast { it == '\n'.code.toByte() || it == '\r'.code.toByte() }
        val complete = if (lastNl < 0) ByteArray(0) else bytes.copyOfRange(0, lastNl + 1)
        val consumed = start + (len - bytes.size) + complete.size
        var out = complete.toString(Charsets.UTF_8)
            .split('\n')
            .let { if (it.last().isEmpty()) it.dropLast(1) else it }
            .map { Secrets.scrub(plain(it)) }
        if (offset == null || reset) out = out.takeLast(lines.coerceIn(1, 5000))
        return buildJsonObject {
            put("file", file.toString())
            put("exists", true)
            put("reset", reset)
            put("offset", consumed)
            put("lines", buildJsonArray { out.forEach { add(JsonPrimitive(it)) } })
        }
    }
}
