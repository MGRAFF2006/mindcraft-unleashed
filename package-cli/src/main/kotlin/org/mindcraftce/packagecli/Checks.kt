package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.packagecli.BotConfig.at
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

class Checks(
    private val layout: Layout,
    private val probeHttp: (String) -> Boolean = ::httpAnswers,
    private val probeTcp: (String, Int) -> Boolean = ::tcpAnswers,
    private val nodeVersion: (Path) -> Int? = ::nodeMajor,
    private val signedIn: (String, Map<String, String>) -> Boolean? = AcpAgents::signedIn,
) {
    enum class Level { OK, INFO, WARN, ERROR }

    // web ui action hints: setup, login, install:<provider>, config:<path> or server
    data class Check(val id: String, val level: Level, val title: String, val detail: String = "", val fix: String? = null, val action: String? = null)

    fun all(names: List<String> = layout.botNames()): JsonObject = JsonObject(mapOf(
        "package" to toJson(packageChecks()),
        "bots" to JsonObject(names.associateWith { name -> toJson(runCatching { bot(layout.bot(name)) }.getOrElse {
            listOf(Check("bot", Level.ERROR, "Could not check $name", it.message ?: it.toString()))
        }) }),
    ))

    fun packageChecks(): List<Check> = buildList {
        val st = layout.state()
        val m = runCatching { layout.manifest() }.getOrNull()
        if (m == null) {
            add(Check("manifest", Level.ERROR, "The package is incomplete", "pack/manifest.json is missing or broken; unpack the package again"))
            return@buildList
        }
        val launcher = layout.launcher()
        add(if (launcher.exists()) Check("hmc", Level.OK, "HeadlessMc ${m.headlessmc.version}", launcher.toString())
            else Check("hmc", Level.ERROR, "HeadlessMc launcher missing", "$launcher is gone; unpack the package again"))
        val java = st.javaHome?.let(Path::of)
        add(when {
            java == null -> Check("java", Level.ERROR, "Java ${m.java} not set up", "the game needs Java ${m.java}", "Run setup (downloads Java ${m.java} if needed)", "setup")
            !javaBin(java).exists() -> Check("java", Level.ERROR, "Java ${m.java} is gone", "$java has no java binary any more", "Run setup again", "setup")
            else -> Check("java", Level.OK, "Java ${m.java}", java.toString())
        })
        val missing = m.loaders.keys - st.installed.keys
        add(when {
            st.installed.isEmpty() -> Check("loaders", Level.ERROR, "Minecraft ${m.minecraft} not installed", "no loader installed yet", "Run setup", "setup")
            missing.isNotEmpty() -> Check("loaders", Level.INFO, "Minecraft ${m.minecraft}: ${st.installed.keys.joinToString()}",
                "${missing.joinToString()} not installed (only needed for bots on that loader)", null, "setup")
            else -> Check("loaders", Level.OK, "Minecraft ${m.minecraft}: ${st.installed.keys.joinToString()}")
        })
        val path = System.getenv("PATH")
        val node = which("node", path)
        val nodeMajor = node?.let(nodeVersion)
        add(when {
            node == null -> Check("node", Level.INFO, "Node.js not found", "only needed for ACP agent CLIs (Claude Code, Codex, Gemini CLI)", "https://nodejs.org")
            else -> Check("node", Level.OK, "Node.js" + (nodeMajor?.let { " $it" } ?: ""), node.toString())
        })
        for (p in ConfigSchema.PROVIDERS.filter { it.kind == "acp" && it.acpCommand.isNotEmpty() }) {
            val cmd = firstWord(p.acpCommand)
            val at = which(cmd, path)
            add(when {
                at == null -> Check("cli:${p.id}", Level.INFO, "${p.label}: $cmd not installed", "only needed by bots using ${p.id}", installHint(p), "install:${p.id}")
                nodeMajor != null && nodeMajor < p.nodeMin ->
                    Check("cli:${p.id}", Level.WARN, "${p.label}: needs Node.js ${p.nodeMin}+", "found $cmd, but Node.js is $nodeMajor", "https://nodejs.org")
                else -> Check("cli:${p.id}", Level.OK, "${p.label}: $cmd", at.toString())
            })
        }
    }

    fun bot(bot: BotDir): List<Check> = buildList {
        val meta = bot.meta()
        val st = layout.state()
        val config = try {
            Launch.readConfig(bot)
        } catch (e: PackageException) {
            add(Check("config", Level.ERROR, "config/mindcraft.json is broken", e.message ?: "", "Fix it in the advanced editor", "config:raw"))
            return@buildList
        }
        val vars = Launch.variables(layout, bot)
        fun str(path: String, cfg: JsonObject = config): String? =
            (cfg.at(path) as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, vars::get) }
        fun flag(path: String, default: Boolean) = str(path)?.toBooleanStrictOrNull() ?: default

        add(if (meta.loader in st.installed) Check("loader", Level.OK, "${meta.loader} installed")
            else Check("loader", Level.ERROR, "${meta.loader} is not installed", "the bot runs on ${meta.loader}", "Run setup", "setup"))
        add(when {
            meta.account != null -> Check("account", Level.OK, "Logged in as ${meta.account}")
            meta.offline -> Check("account", Level.INFO, "Offline account", "only joins servers in offline mode")
            else -> Check("account", Level.ERROR, "Not logged in", "every bot needs a Microsoft account that owns Minecraft", "Log in", "login")
        })

        val host = str("server.address") ?: "localhost"
        val port = str("server.port")?.toIntOrNull() ?: 25565
        if (flag("server.autoConnect", true)) {
            add(if (probeTcp(host, port)) Check("server", Level.OK, "Server $host:$port answers")
                else Check("server", Level.WARN, "Nothing answers at $host:$port",
                    "the bot keeps retrying; a LAN world gets a new port each time it is opened", "Check the server address", "config:server.address"))
        }

        val api = BotConfig.api(config, vars::get)
        BotConfig.bindProblem(api)?.let { add(Check("api", Level.ERROR, "Unsafe API setting", it, "Set an auth key or bind 127.0.0.1", "config:api.bindAddress")) }

        val roles = buildList {
            add("llm" to "Brain")
            if (config["taskLlm"] is JsonObject) add("taskLlm" to "Task")
            if (config["rpLlm"] is JsonObject) add("rpLlm" to "Chat")
            if (flag("modelSelection.enabled", false)) {
                (config.at("modelSelection.models") as? JsonArray)?.forEachIndexed { i, mEl ->
                    val mo = mEl as? JsonObject ?: return@forEachIndexed
                    if ((mo["enabled"] as? JsonPrimitive)?.content == "false") return@forEachIndexed
                    add("modelSelection.models.$i.llm" to "Roster ${(mo["id"] as? JsonPrimitive)?.content ?: i}")
                }
            }
        }
        for ((path, label) in roles) {
            val ep = endpointAt(config, path) ?: continue
            addAll(endpoint(path, label, ep, vars, api.enabled))
        }

        if (flag("decisions.enabled", false)) {
            val provider = str("decisions.provider") ?: "openrouter"
            val keyEnv = ConfigSchema.DECISION_PROVIDERS.firstOrNull { it.id == provider }?.keyEnv
            val key = str("decisions.apiKey").orEmpty().ifEmpty { keyEnv?.let(vars::get).orEmpty() }
            if (provider == "andy") {
                val url = str("decisions.url").orEmpty().ifEmpty { AndyOAuth.DEFAULT_BASE_URL }
                val oauth = AndyOAuth.loadForOrigin(url, AndyOAuth.authFile(layout, vars))
                add(when {
                    key.isNotEmpty() -> Check("decisions", Level.OK, "Decisions: andy key set")
                    oauth != null -> Check("decisions", Level.OK, "Decisions: Andy API signed in${oauth.username.takeIf { it.isNotBlank() }?.let { " as $it" } ?: ""}")
                    else -> Check("decisions", Level.WARN, "Decisions: Andy API not signed in",
                        "works anonymously with lower limits; sign in with Mindcraft CE or set ANDY_API_KEY",
                        "Sign in with Mindcraft CE", "andy-login")
                })
            } else {
                add(if (key.isNotEmpty()) Check("decisions", Level.OK, "Decisions: $provider key set")
                    else Check("decisions", Level.ERROR, "Decisions: no API key", "set decisions.apiKey or $keyEnv", "Set the decisions key", "config:decisions.apiKey"))
            }
        }

        runCatching { ModLibrary(layout).problems(ModTarget.Bot(bot.name)) }.getOrNull()?.let { p ->
            if (p.isNotEmpty()) add(Check("mods", Level.ERROR, "${p.size} mod${if (p.size == 1) "" else "s"} cannot load; it will not start",
                p.values.joinToString("; "), "Switch them off or remove them", "mods:${bot.name}"))
        }

        if (flag("voice.enabled", false)) {
            val mods = bot.mods.takeIf { it.isDirectory() }?.listDirectoryEntries("*.jar")?.map { it.name.lowercase() }.orEmpty()
            add(if (mods.any { it.startsWith("voicechat") || it.startsWith("plasmovoice") || it.startsWith("plasmo-voice") }) Check("voice:mod", Level.OK, "Voice-chat mod installed")
                else Check("voice:mod", Level.WARN, "No voice-chat mod", "put Simple Voice Chat or Plasmo Voice (the same as the server) in ${bot.mods}"))
            for ((k, what) in listOf("stt" to "hear players", "tts" to "talk")) {
                if (k == "stt" && str("voice.listen") == "off") continue
                val model = str("voice.$k.model").orEmpty()
                add(if (model.isNotEmpty()) Check("voice:$k", Level.OK, "Voice ${k.uppercase()}: $model", str("voice.$k.baseUrl") ?: "")
                    else Check("voice:$k", Level.WARN, "Voice ${k.uppercase()}: no model", "the bot cannot $what", "Set a model", "config:voice.$k.model"))
            }
        }

        val unsafe = listOfNotNull("HTTP requests".takeIf { flag("unsafe.http.enabled", false) },
            "web search".takeIf { flag("unsafe.webSearch.enabled", false) }, "its workspace folder".takeIf { flag("unsafe.workspace.enabled", false) })
        if (unsafe.isNotEmpty()) add(Check("unsafe", Level.WARN, "Unsafe on: ${unsafe.joinToString()}", "the bot acts beyond the game on its own; " +
            "what it reads on the web can try to steer it", null, "config:unsafe.http.enabled"))
        if (flag("unsafe.webSearch.enabled", false)) when (str("unsafe.webSearch.provider") ?: "searxng") {
            "searxng" -> if (str("unsafe.webSearch.url").isNullOrBlank()) add(Check("unsafe:search", Level.ERROR, "Web search: no SearXNG URL", "", "Set the URL", "config:unsafe.webSearch.url"))
            "brave" -> if (str("unsafe.webSearch.apiKey").isNullOrBlank()) add(Check("unsafe:search", Level.ERROR, "Web search: no Brave API key", "", "Add the key", "config:unsafe.webSearch.apiKey"))
        }
        if (str("vision.llmAttach").let { it != null && it != "off" } && !flag("llm.supportsVision", false)) {
            add(Check("vision", Level.WARN, "Frames are never sent", "vision.llmAttach needs an endpoint with supportsVision on", null, "config:llm.supportsVision"))
        }
        val budget = config.at("llm.budget") as? JsonObject
        if ((budget == null || budget.isEmpty()) && ConfigSchema.provider(str("llm.provider") ?: "")?.let { !it.local } == true) {
            add(Check("budget", Level.INFO, "No spending limit", "a cloud model bills every call; a daily limit pauses the bot instead", "Set a daily limit", "config:llm.budget.usdPerDay"))
        }
    }

    private fun endpointAt(config: JsonObject, path: String): JsonObject? =
        path.split('.').fold<String, Any?>(config) { o, k ->
            when (o) {
                is JsonObject -> o[k]
                is JsonArray -> k.toIntOrNull()?.let(o::getOrNull)
                else -> null
            }
        } as? JsonObject

    private fun endpoint(path: String, label: String, ep: JsonObject, vars: Map<String, String>, apiEnabled: Boolean): List<Check> = buildList {
        fun s(k: String) = (ep[k] as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, vars::get) }
        val id = s("provider") ?: "ollama"
        val p = ConfigSchema.provider(id)
        val baseUrl = s("baseUrl").orEmpty().ifEmpty { p?.baseUrl.orEmpty() }.trimEnd('/')
        // roster models are edited as one list
        fun act(field: String) = if (path.startsWith("modelSelection")) "config:modelSelection.models" else "config:$path.$field"
        when (p?.kind ?: "openai") {
            "acp" -> {
                val command = s("acpCommand").orEmpty().ifEmpty { p?.acpCommand.orEmpty() }
                if (command.isEmpty()) {
                    add(Check("$path:acp", Level.ERROR, "$label: no agent command", "a custom ACP agent needs acpCommand", "Set the command", act("acpCommand")))
                } else {
                    val at = which(firstWord(command), vars["PATH"])
                    val node = if (p != null && p.nodeMin > 0 && at != null) which("node", vars["PATH"])?.let(nodeVersion) else null
                    add(if (at != null && node != null && node < p!!.nodeMin)
                        Check("$path:acp", Level.ERROR, "$label: ${p.label} needs Node.js ${p.nodeMin}+", "Node.js on PATH is $node", "https://nodejs.org")
                    else if (at != null) Check("$path:acp", Level.OK, "$label: ${p?.label ?: id}", "$command -> $at")
                        else Check("$path:acp", Level.ERROR, "$label: ${firstWord(command)} not found", "the bot spawns `$command`; it is not on PATH",
                            p?.let(::installHint) ?: "Install the agent CLI or set its full path", p?.install?.takeIf { it.isNotEmpty() }?.let { "install:${p.id}" }))
                    if (at != null && p != null && path in setOf("llm", "taskLlm", "rpLlm")) add(when (signedIn(p.id, vars)) {
                        true -> Check("$path:auth", Level.OK, "$label: ${p.label} signed in")
                        false -> if (s("apiKey").isNullOrEmpty()) Check("$path:auth", Level.ERROR, "$label: ${p.label} not signed in", p.auth, "Sign in", "signin:$path")
                            else Check("$path:auth", Level.OK, "$label: ${p.label} uses the API key")
                        null -> Check("$path:auth", Level.INFO, "$label: ${p.label} sign-in", p.auth, null, "signin:$path")
                    }) else if (p?.auth?.isNotEmpty() == true) add(Check("$path:auth", Level.INFO, "$label: agent sign-in", p.auth))
                }
                // template's openrouter key left on an agent gets passed as its key and breaks sign-in
                val keyRef = (ep["apiKey"] as? JsonPrimitive)?.content?.let { Regex("^env:([A-Za-z_][A-Za-z0-9_]*)").find(it)?.groupValues?.get(1) }
                val foreign = keyRef?.takeIf { r -> r != p?.keyEnv && ConfigSchema.PROVIDERS.any { it.keyEnv == r } }?.let { "comes from $it, another provider's key" }
                    ?: s("apiKey")?.let { foreignKey(p?.id, it) }?.let { "looks like $it's" }
                if (foreign != null) add(Check("$path:foreignkey", Level.ERROR, "$label: the API key $foreign",
                    "${p?.label ?: id} cannot use it, and passing it on breaks its own sign-in", "Remove the key", act("apiKey")))
                val expose = s("acpExposeTools")?.toBooleanStrictOrNull() ?: false
                val native = s("nativeToolCalls")?.toBooleanStrictOrNull() ?: true
                if (expose && !apiEnabled) add(Check("$path:mcp", Level.ERROR, "$label: tools need the API", "acpExposeTools rides the dashboard API; turn it on", null, "config:api.enabled"))
                if (expose && !native) add(Check("$path:mcp", Level.WARN, "$label: tools need native tool calls", "with acpExposeTools, set nativeToolCalls on", null, act("nativeToolCalls")))
                if (!expose && native) add(Check("$path:native", Level.WARN, "$label: native tool calls on", "an ACP agent returns text; set nativeToolCalls off (or give it the bot's tools)", null, act("nativeToolCalls")))
            }
            "replay" -> if (s("replay").isNullOrEmpty()) add(Check("$path:replay", Level.ERROR, "$label: no transcript to replay", "set llm.replay"))
            else -> {
                if (s("model").isNullOrEmpty()) add(Check("$path:model", Level.ERROR, "$label: no model", "", "Pick a model", act("model")))
                if (p == null && baseUrl.isEmpty()) add(Check("$path:url", Level.ERROR, "$label: unknown provider '$id'", "set a base URL for a custom OpenAI-compatible endpoint", null, act("baseUrl")))
                if (p?.local == true || (p == null && baseUrl.isNotEmpty())) {
                    add(if (probeHttp("$baseUrl/models")) Check("$path:up", Level.OK, "$label: ${p?.label ?: id} answers", baseUrl)
                        else Check("$path:up", Level.WARN, "$label: ${p?.label ?: id} not answering", "nothing at $baseUrl; start it before the bot",
                            p?.install?.ifEmpty { null }))
                } else if (p?.id == "andy") {
                    val key = s("apiKey").orEmpty().ifEmpty { vars["ANDY_API_KEY"].orEmpty() }
                    val oauth = AndyOAuth.loadForOrigin(baseUrl, AndyOAuth.authFile(layout, vars))
                    val model = s("model").orEmpty()
                    add(when {
                        key.isNotEmpty() -> Check("$path:key", Level.OK, "$label: Andy API, key set", model)
                        oauth != null -> Check("$path:auth", Level.OK,
                            "$label: Andy API signed in${oauth.username.takeIf { it.isNotBlank() }?.let { " as $it" } ?: ""}",
                            listOfNotNull(model.takeIf { it.isNotEmpty() }, oauth.tier.takeIf { it.isNotBlank() }?.let { "tier: $it" }).joinToString(" · "))
                        else -> Check("$path:auth", Level.WARN, "$label: Andy API not signed in",
                            "works anonymously with lower limits; sign in with Mindcraft CE for account limits, or set ANDY_API_KEY",
                            "Sign in with Mindcraft CE", "andy-login")
                    })
                } else {
                    val key = s("apiKey").orEmpty()
                    add(if (key.isNotEmpty()) Check("$path:key", Level.OK, "$label: ${p?.label ?: id}, key set", s("model").orEmpty())
                        else Check("$path:key", Level.ERROR, "$label: no ${p?.label ?: id} API key", p?.keyEnv?.let { "set $it, or the key here" } ?: "",
                            "Add the API key", act("apiKey")))
                }
            }
        }
    }

    private fun toJson(list: List<Check>) = buildJsonArray {
        for (c in list) addJsonObject {
            put("id", c.id)
            put("level", c.level.name.lowercase())
            put("title", Secrets.scrub(c.title))
            if (c.detail.isNotEmpty()) put("detail", Secrets.scrub(c.detail))
            c.fix?.let { put("fix", it) }
            c.action?.let { put("action", it) }
        }
    }

    companion object {
        private val http by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofMillis(1500)).build() }

        fun httpAnswers(url: String): Boolean = runCatching {
            http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(2000)).GET().build(), HttpResponse.BodyHandlers.discarding())
            true
        }.getOrDefault(false)

        fun tcpAnswers(host: String, port: Int): Boolean = runCatching {
            Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
            true
        }.getOrDefault(false)

        fun nodeMajor(node: Path): Int? = runCatching {
            val p = ProcessBuilder(node.toString(), "--version").redirectErrorStream(true).start()
            if (!p.waitFor(5, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                return null
            }
            Regex("""v?(\d+)""").find(p.inputStream.bufferedReader().readText())?.groupValues?.get(1)?.toInt()
        }.getOrNull()

        // mirrors AcpClient.foreignKey
        fun foreignKey(providerId: String?, key: String): String? {
            val owner = when {
                key.startsWith("andy_") -> "Andy API"
                key.startsWith("sk-or-") -> "OpenRouter"
                key.startsWith("sk-ant-") -> "Anthropic"
                key.startsWith("AIza") -> "Google"
                key.startsWith("sk-") -> "OpenAI"
                else -> return null
            }
            val own = when (providerId) {
                "claude-code" -> "Anthropic"
                "codex" -> "OpenAI"
                "antigravity" -> "Google"
                else -> return null
            }
            return owner.takeIf { it != own }
        }

        fun installHint(p: ConfigSchema.Provider): String? = when {
            p.install.startsWith("registry:") -> "Install downloads Google's build from the ACP registry (checked against its sha256) into agents/"
            else -> p.install.ifEmpty { null }
        }

        fun firstWord(command: String): String {
            val t = command.trim()
            if (t.startsWith('"')) return t.drop(1).substringBefore('"')
            return t.substringBefore(' ')
        }

        fun which(cmd: String, path: String?): Path? {
            if (cmd.isEmpty()) return null
            val exts = if (Platform.current().windows) listOf("") + (System.getenv("PATHEXT") ?: ".EXE;.CMD;.BAT").split(';').map { it.lowercase() } else listOf("")
            if ('/' in cmd || '\\' in cmd) return Path.of(cmd).takeIf { it.isRegularFile() && Files.isExecutable(it) }
            for (dir in path.orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }) {
                for (ext in exts) {
                    val f = runCatching { Path.of(dir, cmd + ext) }.getOrNull() ?: continue
                    if (f.isRegularFile() && Files.isExecutable(f)) return f
                }
            }
            return null
        }

        private fun javaBin(home: Path) = home.resolve("bin").resolve(if (Platform.current().windows) "java.exe" else "java")
    }
}
