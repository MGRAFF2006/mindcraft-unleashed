package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class FakeHmc(private val layout: Layout) : Hmc(layout) {
    val calls = mutableListOf<List<String>>()
    var account: String? = null
    val offline = mutableListOf<String>()
    var loginLines = listOf("To login visit https://www.microsoft.com/link?otc=ABCD2345")
    var loginGate: CountDownLatch? = null

    override fun run(env: Map<String, String>, vararg args: String, echo: Boolean, timeout: Duration, input: String?): Output {
        synchronized(calls) { calls += args.toList() }
        val a = args.toList()
        return when {
            a == listOf("account", "list") -> Output(0, "name   uuid   type   provider\n" + (account?.let { "$it   1234   msa    default\n" } ?: "-      -      -      -\n"))
            a == listOf("account", "-p", "offline", "list") -> Output(0, "name             uuid   type     provider\n" + offline.joinToString("") { it.padEnd(17) + "1234   legacy   offline\n" })
            a == listOf("account", "-p", "offline", "login") -> {
                val user = input!!.lineSequence().first()
                offline += user
                Output(0, "Logged in to account $user successfully!")
            }
            a.take(2) == listOf("server", "add") -> {
                layout.server.createDirectories()
                a.lastOrNull()?.let { layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.$it").createDirectories() }
                layout.server.resolve("run.sh").writeText(a.joinToString(" "))
                Output(0, "")
            }
            a.take(2) == listOf("server", "remove") -> {
                layout.server.toFile().deleteRecursively()
                Output(0, "")
            }
            a.take(3) == listOf("server", "eula", "accept") -> {
                layout.server.resolve("eula.txt").writeText("eula=true\n")
                Output(0, "")
            }
            else -> Output(0, "")
        }
    }

    override fun stream(env: Map<String, String>, vararg args: String, onStart: (Process) -> Unit, onLine: (String) -> Unit): Int {
        synchronized(calls) { calls += args.toList() }
        loginLines.forEach(onLine)
        loginGate?.await(10, TimeUnit.SECONDS)
        account = "Steve"
        onLine("Logged in.")
        return 0
    }
}

class FakeSpawn(private val layout: Layout) {
    val started = mutableListOf<String>()

    fun spawn(cmd: List<String>, dir: Path, output: Path) {
        val name = cmd.last()
        started += name
        val server = cmd[cmd.size - 2] == "supervise-server"
        val lockFile = if (server) layout.server.resolve("run/supervisor.lock") else layout.bot(name).lock
        val stop = if (server) layout.server.resolve("run/stop") else layout.bot(name).stopRequest
        val ready = CountDownLatch(1)
        Thread {
            SupervisorLock.acquire(lockFile)!!.use {
                if (server) {
                    layout.server.resolve("logs").createDirectories()
                    Files.writeString(layout.server.resolve("logs/console.log"), "[12:00:00] [Server thread/INFO]: Done (1.2s)! For help, type \"help\"\n")
                } else {
                    writeAtomically(layout.bot(name).stateFile, PkgJson.encodeToString(RunState.serializer(), RunState("running", restarts = 0)))
                }
                ready.countDown()
                while (!stop.exists()) Thread.sleep(50)
                if (!server) {
                    writeAtomically(layout.bot(name).stateFile, PkgJson.encodeToString(RunState.serializer(), RunState("stopped", reason = "stopped on request")))
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        ready.await(5, TimeUnit.SECONDS)
    }
}

class WebTest {
    @TempDir lateinit var tmp: Path
    private val servers = mutableListOf<WebServer>()
    private val http = HttpClient.newHttpClient()

    @AfterEach
    fun close() = servers.forEach { it.close() }

    private fun fixture(): Layout {
        val layout = Layout(tmp.resolve("pkg"))
        val pack = layout.pack
        pack.resolve("mods").createDirectories()
        pack.resolve("defaults/profiles").createDirectories()
        pack.resolve("mods/mindcraft-unleashed-fabric-1.0.jar").writeText("mod")
        Files.copy(Path.of(System.getProperty("repo.root"), "package-cli/src/package/defaults/mindcraft.json"), pack.resolve("defaults/mindcraft.json"))
        pack.resolve("defaults/profiles/default.json").writeText("{}")
        pack.resolve("defaults/options.txt").writeText("pauseOnLostFocus:false\n")
        val m = Manifest.build(pack, "1.0", "26.3", "26.3", mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods")))
        writeAtomically(layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(), m))
        layout.saveState(PackageState(javaHome = tmp.toString(), installed = mapOf("fabric" to "fabric 26.3 0.19.5")))
        return layout
    }

    private class Env(val layout: Layout, val hmc: FakeHmc, val spawn: FakeSpawn) {
        fun commands(out: (String) -> Unit, ask: (String) -> Boolean = { throw NeedsConfirmation(it) }) =
            Commands(layout, out, ask, hmc, spawn::spawn)
    }

    private fun env(layout: Layout = fixture()) = Env(layout, FakeHmc(layout), FakeSpawn(layout))

    private fun web(e: Env, token: String? = null): String {
        val s = WebServer(e.layout, "127.0.0.1", 0, token, commands = { e.commands(it) }).start()
        servers += s
        return "http://127.0.0.1:${s.port}"
    }

    private fun call(base: String, method: String, path: String, body: String? = "{}", headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val b = HttpRequest.newBuilder(URI.create(base + path))
        if (method == "GET") b.GET() else {
            b.method(method, HttpRequest.BodyPublishers.ofString(body ?: ""))
            if ("Content-Type" !in headers) b.header("Content-Type", "application/json")
        }
        headers.forEach { (k, v) -> b.header(k, v) }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun json(r: HttpResponse<String>) = PkgJson.parseToJsonElement(r.body()).jsonObject

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun awaitJob(base: String, id: String): JsonObject {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (System.nanoTime() < deadline) {
            val j = json(call(base, "GET", "/api/jobs/$id"))
            if (j.s("state") != "running") return j
            Thread.sleep(50)
        }
        throw AssertionError("job $id did not finish")
    }

    private fun job(base: String, path: String, body: String = "{}"): JsonObject {
        val r = call(base, "POST", path, body)
        assertEquals(202, r.statusCode(), r.body())
        return awaitJob(base, json(r).s("job")!!)
    }

    @Test
    fun createsOfflineAccountOnce() {
        val e = env()
        val bot = e.layout.bot("ci1")
        e.hmc.ensureOfflineAccount(bot)
        e.hmc.ensureOfflineAccount(bot)
        assertEquals(listOf("ci1"), e.hmc.offline)
        assertEquals(1, e.hmc.calls.count { it == listOf("account", "-p", "offline", "login") })
    }

    @Test
    fun botCliAddListAndRemoveOutput() {
        val e = env()
        val out = mutableListOf<String>()
        val c = e.commands(out::add, ask = { false })
        c.botAdd("bob", "fabric", "play.example.org:25570", "127.0.0.1", 18_081, "3G", offline = false)
        val bot = e.layout.bot("bob")
        assertEquals(listOf(
            "Added bob (fabric, API 127.0.0.1:18081, game dir ${bot.dir})",
            "  server: play.example.org:25570",
            "  Andy API: run `mindcraft andy login` to sign in with Mindcraft CE (or set ANDY_API_KEY in ${e.layout.envFile})",
            "Next: mindcraft bot login bob",
        ).filter {
            !it.contains("Andy API:") || (System.getenv("ANDY_API_KEY").isNullOrBlank() && System.getenv("OPENROUTER_API_KEY").isNullOrBlank())
        }, out)
        assertTrue(e.hmc.calls.any { it.take(2) == listOf("profile", "add") })

        out.clear()
        c.botList()
        assertEquals(listOf("BOT  LOADER  API              ACCOUNT          MEMORY\nbob  fabric  127.0.0.1:18081  (not logged in)  3G"), out)

        out.clear()
        c.botRemove("bob", yes = false)
        assertTrue(bot.exists())
        assertTrue(out.isEmpty())
        assertThrows<NeedsConfirmation> { e.commands({}).botRemove("bob", yes = false) }
        c.botRemove("bob", yes = true)
        assertEquals(listOf("Removed bob"), out)
        assertFalse(bot.dir.exists())

        out.clear()
        c.status(json = false)
        assertEquals(listOf("No bots yet: mindcraft bot add <name>"), out)
    }

    @Test
    fun botApiLifecycleMasksSecrets() {
        val e = env()
        DotEnv.update(e.layout.envFile, mapOf("OPENROUTER_API_KEY" to "sk-or-v1-supersecretvalue123456"))
        val base = web(e)
        val added = job(base, "/api/bots", """{"name":"bob","server":"localhost:25575","memory":"2G"}""")
        assertEquals("done", added.s("state"), added.toString())
        val bot = e.layout.bot("bob")
        assertTrue(bot.exists())
        assertEquals("localhost", DotEnv.read(bot.env)["MC_SERVER_HOST"])
        val apiKey = DotEnv.read(bot.env)["MINDCRAFT_API_KEY"]!!

        val noAccount = job(base, "/api/bots/bob/start")
        assertEquals("failed", noAccount.s("state"))
        assertTrue(noAccount.s("error")!!.contains("no Minecraft account yet"))
        bot.saveMeta(bot.meta().copy(account = "Bob"))
        assertEquals("done", job(base, "/api/bots/bob/start").s("state"))
        assertEquals(listOf("bob"), e.spawn.started)

        val status = call(base, "GET", "/api/status")
        assertEquals(200, status.statusCode())
        val b = (json(status)["bots"] as JsonArray).single().jsonObject
        assertEquals("running", b.s("state"))
        assertEquals("Bob", b.s("account"))
        assertEquals(true, json(status)["package"]!!.jsonObject["llmKey"]!!.jsonPrimitive.content.toBoolean())

        val settings = call(base, "GET", "/api/bots/bob/settings").body()
        for (body in listOf(status.body(), settings, call(base, "GET", "/api/env").body())) {
            assertFalse(body.contains(apiKey), "bot API key leaked")
            assertFalse(body.contains("supersecretvalue"), "LLM key leaked")
        }
        assertTrue(settings.contains("\"MINDCRAFT_API_KEY\""))

        val remove = call(base, "POST", "/api/bots/bob/remove", """{"confirm":true}""")
        assertEquals(400, remove.statusCode())
        assertEquals("done", job(base, "/api/bots/bob/stop").s("state"))
        assertFalse(SupervisorLock.held(bot.lock))
        val unconfirmed = call(base, "POST", "/api/bots/bob/remove", "{}")
        assertEquals(409, unconfirmed.statusCode())
        assertEquals(true, json(unconfirmed)["confirm"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(bot.exists())
        assertEquals(200, call(base, "POST", "/api/bots/bob/remove", """{"confirm":true}""").statusCode())
        assertFalse(bot.exists())
        assertEquals(404, call(base, "GET", "/api/bots/bob/settings").statusCode())
    }

    @Test
    fun loginExposesDeviceCodeAndSerializesRuns() {
        val e = env()
        val c = e.commands({})
        c.botAdd("bob", "fabric", null, "127.0.0.1", 18_091, "3G", false)
        c.botAdd("amy", "fabric", null, "127.0.0.1", 18_092, "3G", false)
        e.hmc.loginGate = CountDownLatch(1)
        val base = web(e)
        val r = call(base, "POST", "/api/bots/bob/login")
        assertEquals(202, r.statusCode())
        val id = json(r).s("job")!!
        var j = json(call(base, "GET", "/api/jobs/$id"))
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (j.s("loginCode") == null && System.nanoTime() < deadline) {
            Thread.sleep(50)
            j = json(call(base, "GET", "/api/jobs/$id"))
        }
        assertEquals("ABCD2345", j.s("loginCode"))
        assertEquals("https://www.microsoft.com/link?otc=ABCD2345", j.s("loginUrl"))
        assertEquals(409, call(base, "POST", "/api/bots/amy/login").statusCode())
        e.hmc.loginGate!!.countDown()
        val done = awaitJob(base, id)
        assertEquals("done", done.s("state"), done.toString())
        assertTrue((done["lines"] as JsonArray).any { it.jsonPrimitive.content == "bob plays as Steve." })
        assertEquals("Steve", e.layout.bot("bob").meta().account)
    }

    @Test
    fun timedOutReloginPreservesExistingAccount() {
        val e = env()
        val c = e.commands({})
        c.botAdd("bob", "fabric", null, "127.0.0.1", 18_091, "3G", false)
        e.layout.bot("bob").let { it.saveMeta(it.meta().copy(account = "Steve")) }
        e.hmc.loginLines = listOf("To login visit https://www.microsoft.com/link?otc=ABCD2345", "HTTP connect timed out")
        val base = web(e)
        val done = awaitJob(base, json(call(base, "POST", "/api/bots/bob/login")).s("job")!!)
        assertEquals("failed", done.s("state"), done.toString())
        assertTrue(done.toString().contains("HTTP connect timed out"))
        assertEquals("Steve", e.layout.bot("bob").meta().account)
    }

    @Test
    fun localServerLifecycleAndExplicitEula() {
        val e = env()
        val base = web(e)
        assertEquals("done", job(base, "/api/server", """{"type":"vanilla","port":25575}""").s("state"))
        assertTrue(e.layout.server.resolve("server.properties").readText().contains("server-ip=127.0.0.1"))
        assertEquals("failed", job(base, "/api/server/start").s("state"))
        assertEquals(400, call(base, "POST", "/api/server/eula", "{}").statusCode())
        assertEquals(200, call(base, "POST", "/api/server/eula", """{"accept":true}""").statusCode())
        val started = job(base, "/api/server/start")
        assertEquals("done", started.s("state"), started.toString())
        val sv = json(call(base, "GET", "/api/status"))["server"]!!.jsonObject
        assertEquals("running", sv.s("state"))
        assertEquals("127.0.0.1:25575", sv.s("address"))
        val log = json(call(base, "GET", "/api/server/logs?source=console"))
        assertTrue((log["lines"] as JsonArray).single().jsonPrimitive.content.contains("Done ("))
        assertEquals("done", job(base, "/api/server/stop").s("state"))
        assertEquals("stopped", json(call(base, "GET", "/api/status"))["server"]!!.jsonObject.s("state"))
    }

    @Test
    fun modApiUploadAssignServerSyncAndKnowledge() {
        val e = env()
        val m = e.layout.manifest()
        writeAtomically(e.layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(),
            m.copy(loaders = m.loaders + ("neoforge" to Manifest.Loader("26.3.0.88", "0.88", "neoforge-mods")))))
        e.layout.bot("neo").saveMeta(BotMeta("neo", "neoforge"))
        val base = web(e)
        fun upload(name: String, bytes: ByteArray, target: String, type: String = "application/java-archive") = http.send(
            HttpRequest.newBuilder(URI.create("$base/api/mods/upload?name=$name&target=${URLEncoder.encode(target, Charsets.UTF_8)}"))
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertEquals(415, upload("a.jar", Jars.neoforge("create"), "neo", "text/plain").statusCode())
        assertEquals(400, upload("a.jar", "plain".toByteArray(), "neo").statusCode())
        assertEquals(404, upload("a.jar", Jars.neoforge("create"), "nobody").statusCode())
        val r = upload("create.jar", Jars.neoforge("create"), "neo")
        assertEquals(200, r.statusCode(), r.body())
        assertEquals("neoforge:create", json(r).s("key"))

        val view = json(call(base, "GET", "/api/mods?target=neo"))
        val mod = (view["mods"] as JsonArray).single().jsonObject
        assertEquals("true", mod["on"].toString())
        assertEquals("neoforge", view["target"]!!.jsonObject.s("loader"))
        assertEquals(1, (json(call(base, "GET", "/api/mods"))["bots"] as JsonArray).map { it.jsonObject }.first { it.s("name") == "neo" }["mods"].toString().toInt())
        val off = json(call(base, "POST", "/api/mods/assign", """{"key":"neoforge:create","target":"neo","on":false}"""))
        assertEquals("false", (off["mods"] as JsonArray).single().jsonObject["on"].toString())

        assertEquals("done", job(base, "/api/server", """{"type":"neoforge","port":25576}""").s("state"))
        assertTrue(e.hmc.calls.any { it.take(3) == listOf("server", "add", "-n") && "neoforge" in it }, e.hmc.calls.toString())
        assertEquals(200, call(base, "POST", "/api/mods/assign", """{"key":"neoforge:create","target":"@server","on":true}""").statusCode())
        assertEquals(200, call(base, "POST", "/api/server/eula", """{"accept":true}""").statusCode())
        assertEquals("done", job(base, "/api/server/start").s("state"))
        assertTrue(e.layout.server.resolve("mods/create.jar").exists())
        assertEquals("done", job(base, "/api/server/stop").s("state"))

        assertEquals(409, call(base, "POST", "/api/server/remove", "{}").statusCode())
        assertEquals(200, call(base, "POST", "/api/server/remove", """{"confirm":true}""").statusCode())
        assertNull(e.layout.state().server)
        assertTrue(Files.list(e.layout.hmc.resolve("backup")).use { s -> s.anyMatch { it.fileName.toString().startsWith("server-") } })

        val gone = json(call(base, "POST", "/api/mods/unassign", """{"key":"neoforge:create","target":"neo"}"""))
        assertTrue(gone.s("note")!!.contains("Removed"), gone.toString())
        assertTrue((json(call(base, "GET", "/api/mods"))["mods"] as JsonArray).isEmpty())

        val k = json(call(base, "GET", "/api/knowledge"))
        assertEquals("false", k["researcher"]!!.jsonObject["exists"].toString())
        assertEquals(200, call(base, "POST", "/api/knowledge/want", """{"mod":"create"}""").statusCode())
        assertEquals("[\"create\"]", json(call(base, "GET", "/api/knowledge"))["wanted"].toString())
    }

    @Test
    fun serverLoaderUpdatePreservesWorldAndMods() {
        val e = env()
        val m = e.layout.manifest()
        writeAtomically(e.layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(),
            m.copy(loaders = m.loaders + ("neoforge" to Manifest.Loader("26.3.0.101", "0.101", "neoforge-mods")))))
        val c = e.commands({})
        c.serverAdd("neoforge", 25565, offlineMode = false, public = false)
        e.layout.saveState(e.layout.state().copy(server = e.layout.state().server!!.copy(version = null)))
        e.layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.101").toFile().deleteRecursively()
        e.layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.88").createDirectories()
        e.layout.server.resolve("world").createDirectories()
        e.layout.server.resolve("world/level.dat").writeText("my world")
        e.layout.server.resolve("mods").createDirectories()
        e.layout.server.resolve("mods/by-hand.jar").writeText("jar")
        e.layout.server.resolve("server.properties").writeText("motd=mine\n")
        val base = web(e)
        assertEquals("26.3.0.88", json(call(base, "GET", "/api/status"))["server"]!!.jsonObject.s("version"))
        assertEquals(409, call(base, "POST", "/api/server/update", "{}").statusCode())
        val done = job(base, "/api/server/update", """{"confirm":true}""")
        assertEquals("done", done.s("state"), done.toString())
        assertEquals("my world", e.layout.server.resolve("world/level.dat").readText())
        assertEquals("jar", e.layout.server.resolve("mods/by-hand.jar").readText())
        assertEquals("motd=mine\n", e.layout.server.resolve("server.properties").readText())
        assertTrue(e.layout.server.resolve("run.sh").readText().endsWith("0.101"))
        assertFalse(e.layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.88").exists())
        assertEquals("26.3.0.101", e.layout.state().server!!.version)
        assertTrue(Files.list(e.layout.hmc.resolve("backup")).use { s -> s.anyMatch { Files.exists(it.resolve("world/level.dat")) } })
    }

    @Test
    fun settingsEditsUpdateFilesAndKeepSecretsWriteOnly() {
        val e = env()
        e.commands({}).botAdd("bob", "fabric", null, "127.0.0.1", 18_101, "3G", false)
        val base = web(e)
        val r = call(base, "POST", "/api/bots/bob/settings",
            """{"server":"mc.example.org:25570","memory":"4G","apiPort":18102,"env":{"LLM_MODEL":"openai/gpt-4.1-mini","OPENAI_API_KEY":"sk-proj-abcdefghijklmnopqrstuvwxyz"}}""")
        assertEquals(200, r.statusCode(), r.body())
        val bot = e.layout.bot("bob")
        val env = DotEnv.read(bot.env)
        assertEquals("mc.example.org", env["MC_SERVER_HOST"])
        assertEquals("25570", env["MC_SERVER_PORT"])
        assertEquals("openai/gpt-4.1-mini", env["LLM_MODEL"])
        assertEquals("4G", bot.meta().memory)
        assertEquals(18_102, Launch.api(e.layout, bot).port)
        assertTrue(e.hmc.calls.any { it.take(4) == listOf("profile", "edit", "bob", "vm-args") && it.last().contains("-Xmx4G") })
        val s = call(base, "GET", "/api/bots/bob/settings").body()
        assertFalse(s.contains("abcdefghijklmnop"))
        assertTrue(s.contains("openai/gpt-4.1-mini"))

        assertEquals(400, call(base, "POST", "/api/bots/bob/settings", """{"apiBind":"0.0.0.0","env":{"MINDCRAFT_API_KEY":null}}""").statusCode())
        assertEquals(400, call(base, "POST", "/api/bots/bob/settings", """{"memory":"lots"}""").statusCode())
        assertEquals(200, call(base, "POST", "/api/bots/bob/settings", """{"server":"","env":{"LLM_MODEL":null}}""").statusCode())
        assertNull(DotEnv.read(bot.env)["MC_SERVER_HOST"])
        assertNull(DotEnv.read(bot.env)["LLM_MODEL"])
        assertNotNull(DotEnv.read(bot.env)["MINDCRAFT_API_KEY"])
    }

    @Test
    fun rejectsCrossOriginAndWrongHostRequests() {
        val sec = WebSecurity(null, WebSecurity.loopbackHosts("127.0.0.1", 8070))
        fun req(method: String, vararg h: Pair<String, String>) = WebSecurity.Request(method, "/api/bots", mapOf("host" to "127.0.0.1:8070") + h)
        assertNull(sec.check(req("GET")))
        assertNull(sec.check(req("POST", "content-type" to "application/json")))
        assertNull(sec.check(req("POST", "content-type" to "application/json; charset=utf-8", "origin" to "http://127.0.0.1:8070", "sec-fetch-site" to "same-origin")))
        assertEquals(415, sec.check(req("POST", "content-type" to "text/plain"))?.status)
        assertEquals(415, sec.check(req("POST"))?.status)
        assertEquals(403, sec.check(req("POST", "content-type" to "application/json", "origin" to "https://evil.example"))?.status)
        assertEquals(403, sec.check(req("POST", "content-type" to "application/json", "sec-fetch-site" to "cross-site"))?.status)
        assertEquals(403, sec.check(WebSecurity.Request("GET", "/api/status", mapOf("host" to "evil.example:8070")))?.status)
        assertNull(sec.check(WebSecurity.Request("GET", "/", mapOf("host" to "localhost:8070"))))

        val e = env()
        val base = web(e)
        assertEquals(403, call(base, "POST", "/api/server/eula", """{"accept":true}""", mapOf("Origin" to "http://evil.example")).statusCode())
        assertEquals(415, call(base, "POST", "/api/server/eula", """{"accept":true}""", mapOf("Content-Type" to "text/plain")).statusCode())
        val page = call(base, "GET", "/")
        assertEquals(200, page.statusCode())
        assertTrue(page.headers().firstValue("Content-Security-Policy").get().contains("script-src 'self'"))
        assertTrue(page.body().contains("/app.js"))
        assertEquals(200, call(base, "GET", "/app.js").statusCode())
        assertTrue(call(base, "GET", "/api/status").headers().firstValue("Access-Control-Allow-Origin").isEmpty)
    }

    @Test
    fun requiresTokenWhenBoundBeyondLoopback() {
        val e = env()
        val (token, created) = WebSecurity.token(e.layout.hmc.resolve("web.token"))
        assertTrue(created)
        assertEquals(token to false, WebSecurity.token(e.layout.hmc.resolve("web.token")))
        if (DotEnv.isPrivate(e.layout.hmc.resolve("web.token")) != null) assertEquals(true, DotEnv.isPrivate(e.layout.hmc.resolve("web.token")))
        val base = web(e, token)
        assertEquals(401, call(base, "GET", "/api/status").statusCode())
        assertEquals(200, call(base, "GET", "/").statusCode())
        assertEquals(200, call(base, "GET", "/api/status", headers = mapOf("Authorization" to "Bearer $token")).statusCode())
        assertEquals(401, call(base, "GET", "/api/status", headers = mapOf("Authorization" to "Bearer wrong")).statusCode())
        assertEquals(401, call(base, "POST", "/api/session", """{"token":"wrong"}""").statusCode())
        val signin = call(base, "POST", "/api/session", """{"token":"$token"}""")
        val cookie = signin.headers().firstValue("Set-Cookie").get()
        assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"))
        assertEquals(200, call(base, "GET", "/api/status", headers = mapOf("Cookie" to cookie.substringBefore(';'))).statusCode())
        val redirect = call(base, "GET", "/?token=$token")
        assertEquals(303, redirect.statusCode())
        assertTrue(redirect.headers().firstValue("Set-Cookie").isPresent)
    }

    @Test
    fun tailsAndFollowsLogsByOffset() {
        val f = tmp.resolve("latest.log")
        Files.writeString(f, (1..10).joinToString("") { "line $it\n" })
        val first = LogTail.read(f, null, 3)
        assertEquals(listOf("line 8", "line 9", "line 10"), (first["lines"] as JsonArray).map { it.jsonPrimitive.content })
        val offset = first["offset"]!!.jsonPrimitive.content.toLong()
        assertEquals(Files.size(f), offset)
        Files.writeString(f, "line 11\npart", StandardOpenOption.APPEND)
        val next = LogTail.read(f, offset, 3)
        assertEquals(listOf("line 11"), (next["lines"] as JsonArray).map { it.jsonPrimitive.content })
        val off2 = next["offset"]!!.jsonPrimitive.content.toLong()
        Files.writeString(f, "ial with --accessToken eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc\n", StandardOpenOption.APPEND)
        val line = (LogTail.read(f, off2, 3)["lines"] as JsonArray).single().jsonPrimitive.content
        assertEquals("partial with --accessToken ***", line)
        val off3 = Files.size(f)
        Files.writeString(f, "Downloading 1%\r\u001b[33mDownloading 2%\u001b[0m\r", StandardOpenOption.APPEND)
        assertEquals(listOf("Downloading 2%"), (LogTail.read(f, off3, 3)["lines"] as JsonArray).map { it.jsonPrimitive.content })
        Files.writeString(f, "new\n")
        val reset = LogTail.read(f, Files.size(f) + 100, 5)
        assertEquals(true, reset["reset"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(false, LogTail.read(tmp.resolve("missing.log"), null, 5)["exists"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun masksSecretsInConfigsAndEnvViews() {
        val config = PkgJson.parseToJsonElement("""{"llm":{"apiKey":"sk-or-literal","model":"m"},"api":{"authKey":"env:MINDCRAFT_API_KEY"},"rpLlm":{"apiKey":""}}""")
        val masked = Secrets.maskConfig(config).jsonObject
        assertEquals("***", masked["llm"]!!.jsonObject.s("apiKey"))
        assertEquals("m", masked["llm"]!!.jsonObject.s("model"))
        assertEquals("env:MINDCRAFT_API_KEY", masked["api"]!!.jsonObject.s("authKey"))
        val view = Secrets.envView(mapOf("OPENROUTER_API_KEY" to "sk", "MC_SERVER_HOST" to "h")).map { it.jsonObject }
        assertEquals(null, view[0].s("value"))
        assertEquals("h", view[1].s("value"))
        assertEquals("Authorization: Bearer ***", Secrets.scrub("Authorization: Bearer abcdefgh12345678"))
        assertEquals("key sk-***", Secrets.scrub("key sk-or-v1-0123456789abcdef0123"))
    }

    @Test
    fun offlineBotAndOfflineServerCreationWorkDirectlyAndScaleVmArgs() {
        val e = env()
        val sNoCi = WebServer(e.layout, "127.0.0.1", 0, null, commands = { out ->
            Commands(e.layout, out, ask = { throw NeedsConfirmation(it) }, hmc = e.hmc, spawn = e.spawn::spawn, ci = false)
        }).start()
        servers += sNoCi
        val base = "http://127.0.0.1:${sNoCi.port}"

        val created = job(base, "/api/bots", """{"name":"off1","offline":true,"server":"127.0.0.1:45123","memory":"768M"}""")
        assertEquals("done", created.s("state"), created.toString())
        assertTrue(e.layout.bot("off1").meta().offline)
        assertEquals(listOf("off1"), e.hmc.offline)
        assertEquals("done", job(base, "/api/bots/off1/start").s("state"))
        assertEquals(listOf("off1"), e.spawn.started)

        val srv = job(base, "/api/server", """{"type":"vanilla","port":25566,"offlineMode":true}""")
        assertEquals("done", srv.s("state"), srv.toString())
        val props = e.layout.server.resolve("server.properties").readText()
        assertTrue(props.contains("online-mode=false"), props)
        assertTrue(props.contains("enforce-secure-profile=false"), props)
        val srvStatus = json(call(base, "GET", "/api/status"))["server"]!!.jsonObject
        assertEquals(false, srvStatus["onlineMode"]!!.jsonPrimitive.content.toBoolean())

        // Toggle server back to online and then offline via POST /api/server/mode
        assertEquals(200, call(base, "POST", "/api/server/mode", """{"offlineMode":false}""").statusCode())
        assertEquals(true, json(call(base, "GET", "/api/status"))["server"]!!.jsonObject["onlineMode"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(200, call(base, "POST", "/api/server/mode", """{"offlineMode":true}""").statusCode())
        assertEquals(false, json(call(base, "GET", "/api/status"))["server"]!!.jsonObject["onlineMode"]!!.jsonPrimitive.content.toBoolean())

        // Convert an online bot to offline via POST /api/bots/<name>/offline
        assertEquals("done", job(base, "/api/bots", """{"name":"on1","memory":"768M"}""").s("state"))
        assertFalse(e.layout.bot("on1").meta().offline)
        assertEquals(200, call(base, "POST", "/api/bots/on1/offline", """{"offline":true}""").statusCode())
        assertTrue(e.layout.bot("on1").meta().offline)
        assertTrue("on1" in e.hmc.offline)

        assertTrue(Launch.vmArgs("768M").contains("-Xms256M -Xmx768M"))
        assertTrue(Launch.vmArgs("2048M").contains("-Xms512M -Xmx2048M"))
        assertTrue(Launch.vmArgs("200M").contains("-Xms200M -Xmx200M"))
        if (Files.isDirectory(Path.of("/proc"))) {
            val rss = Processes.treeRssMb(ProcessHandle.current().pid())
            assertNotNull(rss)
            assertTrue(rss!! > 0.0)
        }
    }
}
