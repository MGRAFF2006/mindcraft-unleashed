package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.packagecli.BotConfig.at
import org.mindcraftce.packagecli.BotConfig.set
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

class ConfigEdit(private val layout: Layout, private val bot: BotDir) {
    private val wholeRef = Regex("^env:([A-Za-z_][A-Za-z0-9_]*)(?::-(.*))?$", RegexOption.DOT_MATCHES_ALL)

    fun view(): JsonObject {
        val config = Launch.readConfig(bot)
        val vars = Launch.variables(layout, bot)
        val botEnv = DotEnv.read(bot.env)
        val pkgEnv = DotEnv.read(layout.envFile)
        return buildJsonObject {
            put("raw", Secrets.maskConfig(config))
            putJsonObject("fields") {
                for (f in ConfigSchema.FIELDS.values) {
                    val inherited = ConfigSchema.CONTAINERS.firstOrNull { f.path.startsWith("$it.") && config[it] == null }
                    val raw = config.at(if (inherited != null) "llm" + f.path.removePrefix(inherited) else f.path)
                    putJsonObject(f.path) {
                        val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
                        val effective: JsonElement? = when {
                            raw == null || raw is JsonNull -> null
                            text != null && EnvRefs.isReference(text) -> {
                                put("source", "env")
                                val m = wholeRef.matchEntire(text)
                                put("ref", if (f.type == ConfigSchema.Type.SECRET) (m?.let { "env:" + it.groupValues[1] } ?: "reference") else text)
                                m?.let {
                                    val name = it.groupValues[1]
                                    put("env", name)
                                    put("from", when {
                                        !botEnv[name].isNullOrEmpty() -> "bot"
                                        !pkgEnv[name].isNullOrEmpty() -> "package"
                                        !System.getenv(name).isNullOrEmpty() -> "system"
                                        else -> "default"
                                    })
                                }
                                EnvRefs.resolve(text, vars::get)?.let { typed(f, it) }
                            }
                            else -> {
                                put("source", "config")
                                raw
                            }
                        }
                        if (effective == null && raw == null) put("source", "default")
                        if (inherited != null) put("inherited", true)
                        val value = effective ?: f.default
                        if (f.type == ConfigSchema.Type.SECRET) put("set", (value as? JsonPrimitive)?.content?.isNotEmpty() == true)
                        else put("value", value)
                    }
                }
            }
            putJsonObject("inherit") { for (c in ConfigSchema.CONTAINERS) put(c, config[c] == null) }
            put("profile", profileName(config))
            putJsonArray("profiles") { profiles().forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun typed(f: ConfigSchema.Field, s: String): JsonElement = when (f.type) {
        ConfigSchema.Type.BOOL -> s.toBooleanStrictOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(s)
        ConfigSchema.Type.INT -> s.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(s)
        ConfigSchema.Type.NUMBER -> s.toDoubleOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(s)
        else -> JsonPrimitive(s)
    }

    fun apply(body: JsonObject): List<String> {
        val old = Launch.readConfig(bot)
        var config = old
        val botEnv = LinkedHashMap<String, String?>()
        val pkgEnv = LinkedHashMap<String, String?>()
        val out = mutableListOf<String>()
        (body["raw"] as? JsonObject)?.let { raw ->
            config = restoreMasked(raw, old) as JsonObject
            out += "config/mindcraft.json replaced"
        }
        (body["set"] as? JsonObject)?.forEach { (path, value) ->
            if (path in ConfigSchema.CONTAINERS) {
                when {
                    value is JsonNull -> config = config.remove(path)
                    value is JsonPrimitive && value.content == "true" -> config = ensureEndpoint(config, "$path.provider")
                    value is JsonObject -> {
                        value.forEach { (k, v) -> fieldProblem("$path.$k", v)?.let { throw UsageException(it) } }
                        config = config.set(path, value)
                    }
                    else -> throw UsageException("$path is an endpoint object, true for a copy of the Brain's, or null to use the Brain's")
                }
                out += path
                return@forEach
            }
            val f = ConfigSchema.FIELDS[path] ?: throw UsageException("unknown setting '$path'")
            if (f.type == ConfigSchema.Type.SECRET) throw UsageException("$path is a secret; send it under secrets")
            ConfigSchema.problem(f, value)?.let { throw UsageException(it) }
            config = ensureEndpoint(config, path)
            val ref = (config.at(path) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(wholeRef::matchEntire)
            val newRef = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(EnvRefs::isReference) == true
            // only update a referenced env var if nothing else uses it, write blanks to json so env:NAME:-default doesn't fall back
            val blankOverDefault = ref?.groups?.get(2) != null && (value as? JsonPrimitive)?.content == ""
            if (ref != null && !newRef && !blankOverDefault && uses(config, ref.groupValues[1]) == 1) {
                botEnv[ref.groupValues[1]] = if (value is JsonNull) null else (value as? JsonPrimitive)?.content ?: value.toString()
            } else config = if (value is JsonNull) config.remove(path) else config.set(path, value)
            out += path
        }
        // detach drops the env reference but keeps the variable
        (body["detach"] as? JsonArray)?.forEach { el ->
            val path = (el as? JsonPrimitive)?.content ?: throw UsageException("detach takes setting paths")
            if (ConfigSchema.FIELDS[path]?.type != ConfigSchema.Type.SECRET) throw UsageException("$path is not a secret setting")
            config = config.remove(path)
            out += path
        }
        val scope = (body["secretScope"] as? JsonPrimitive)?.content ?: "bot"
        if (scope != "bot" && scope != "package") throw UsageException("secretScope is bot or package")
        (body["secrets"] as? JsonObject)?.forEach { (path, value) ->
            val f = ConfigSchema.FIELDS[path]
            if (f?.type != ConfigSchema.Type.SECRET) throw UsageException("$path is not a secret setting")
            val v = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            if (value !is JsonNull && v.isNullOrEmpty()) throw UsageException("$path: send the new value as text, or null to clear it")
            if (v != null && (v.length > 4096 || v.any { it < ' ' })) throw UsageException("$path: not a single line")
            config = ensureEndpoint(config, path)
            val ref = (config.at(path) as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(wholeRef::matchEntire)
                ?.takeIf { v == null || uses(config, it.groupValues[1]) == 1 }
            val name = ref?.groupValues?.get(1) ?: if (v == null) null else secretVar(config, path)
            if (name == null) config = config.remove(path)
            else {
                if (ref == null) config = config.set(path, JsonPrimitive("env:$name"))
                if (v == null) {
                    botEnv[name] = null
                    if (scope == "package") pkgEnv[name] = null
                } else if (scope == "package") {
                    pkgEnv[name] = v
                    botEnv[name] = null
                } else {
                    botEnv[name] = v
                }
            }
            out += path
        }
        for (f in ConfigSchema.FIELDS.values) config.at(f.path)?.let { fieldProblem(f.path, it)?.let { p -> throw UsageException(p) } }

        val vars = Launch.variables(layout, bot).toMutableMap()
        for (m in listOf(pkgEnv, botEnv)) m.forEach { (k, v) -> if (v == null) vars.remove(k) else vars[k] = v }
        val api = BotConfig.api(config, vars::get)
        BotConfig.bindProblem(api)?.let { throw PackageException("${bot.name}: $it") }
        val others = layout.botNames().filter { it != bot.name }.mapNotNull { runCatching { Launch.api(layout, layout.bot(it)).port }.getOrNull() }
        if (api.enabled && api.port in others) throw PackageException("API port ${api.port} is used by another bot")

        if (config != old) writeAtomically(bot.config, PkgJson.encodeToString(JsonObject.serializer(), config))
        if (botEnv.isNotEmpty()) DotEnv.update(bot.env, botEnv)
        if (pkgEnv.isNotEmpty()) DotEnv.update(layout.envFile, pkgEnv, header = "Variables for all bots, read by their config/mindcraft.json (env:NAME). Owner-only (600).")
        return out
    }

    private fun uses(e: JsonElement, name: String): Int = when (e) {
        is JsonObject -> e.values.sumOf { uses(it, name) }
        is JsonArray -> e.sumOf { uses(it, name) }
        is JsonPrimitive -> if (e.isString && wholeRef.matchEntire(e.content)?.groupValues?.get(1) == name) 1 else 0
    }

    private fun fieldProblem(path: String, v: JsonElement): String? = ConfigSchema.FIELDS[path]?.let { ConfigSchema.problem(it, v) }

    // snapshot the brain endpoint when editing an inherited role so later brain edits don't bleed over
    private fun ensureEndpoint(config: JsonObject, path: String): JsonObject {
        val root = path.substringBefore('.')
        if (root !in ConfigSchema.CONTAINERS || config[root] != null) return config
        val vars = Launch.variables(layout, bot)
        val brain = ((config["llm"] as? JsonObject).orEmpty() - setOf("budget", "record", "replay", "pricing")).mapValues { (k, v) ->
            val text = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
            val f = ConfigSchema.FIELDS["llm.$k"]
            if (text == null || !EnvRefs.isReference(text) || f == null || f.type == ConfigSchema.Type.SECRET) v
            else EnvRefs.resolve(text, vars::get)?.let { typed(f, it) } ?: f.default
        }
        return config.set(root, JsonObject(brain))
    }

    fun modelsJson(role: String, provider: String?, baseUrl: String?, authMethod: String?, refresh: Boolean = false): JsonObject {
        if (role !in setOf("llm", "taskLlm", "rpLlm")) throw UsageException("role is llm, taskLlm or rpLlm")
        val config = Launch.readConfig(bot)
        val vars = Launch.variables(layout, bot)
        val ep = (config[role] ?: config["llm"]) as? JsonObject ?: JsonObject(emptyMap())
        fun s(k: String) = (ep[k] as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, vars::get) }
        val id = provider ?: s("provider") ?: ""
        val p = ConfigSchema.provider(id)
        if (p?.kind != "acp") return buildJsonObject {
            put("kind", "list")
            putJsonArray("models") { models(role, provider, baseUrl).forEach { add(JsonPrimitive(it)) } }
        }
        val a = agent(role, provider)
        val key = (a.command + listOfNotNull(authMethod ?: a.authMethod, a.env[a.provider.keyEnv]?.hashCode()?.toString())).joinToString("\u0000")
        if (!refresh) probeCache[key]?.takeIf { System.currentTimeMillis() - it.first < PROBE_TTL_MS }?.let { return it.second }
        val probe = AcpAgents.probe(a.command, a.env, authMethod ?: a.authMethod)
        val out = JsonObject(probe + mapOf("kind" to JsonPrimitive("acp"),
            "modelIds" to JsonArray((probe["models"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("value") })))
        if (probe["ok"] == JsonPrimitive(true)) probeCache[key] = System.currentTimeMillis() to out
        return out
    }

    class AgentLaunch(val provider: ConfigSchema.Provider, val command: List<String>, val env: Map<String, String>, val authMethod: String?)

    fun agent(role: String, provider: String?): AgentLaunch {
        if (role !in setOf("llm", "taskLlm", "rpLlm")) throw UsageException("role is llm, taskLlm or rpLlm")
        val config = Launch.readConfig(bot)
        val vars = Launch.variables(layout, bot)
        val ep = (config[role] ?: config["llm"]) as? JsonObject ?: JsonObject(emptyMap())
        fun s(k: String) = (ep[k] as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, vars::get) }
        val p = ConfigSchema.provider(provider ?: s("provider") ?: "")?.takeIf { it.kind == "acp" } ?: throw UsageException("${provider ?: s("provider")} is not an ACP agent")
        val same = provider == null || ConfigSchema.provider(s("provider") ?: "")?.id == p.id
        val commandLine = (if (same) s("acpCommand") else null)?.ifBlank { null } ?: p.acpCommand
        if (commandLine.isBlank()) throw UsageException("set the agent command first")
        val words = AcpAgents.tokenize(commandLine)
        val exe = Checks.which(words.first(), vars.entries.firstOrNull { it.key.equals("PATH", true) }?.value)
            ?: throw PackageException("${words.first()} is not installed" + (p.install.takeIf { it.isNotEmpty() }?.let { "; install it first" } ?: ""))
        val env = HashMap(vars)
        if (same) ((ep["acpEnv"] as? JsonObject).orEmpty()).forEach { (k, v) -> (v as? JsonPrimitive)?.content?.let { env[k] = EnvRefs.resolve(it, vars::get) ?: "" } }
        val key = if (same) s("apiKey").orEmpty() else ""
        if (key.isNotEmpty() && p.keyEnv.isNotEmpty() && p.keyEnv !in env) env[p.keyEnv] = key
        return AgentLaunch(p, listOf(exe.toString()) + words.drop(1), env, if (same) s("acpAuthMethod")?.ifBlank { null } else null)
    }

    fun agentStatus(role: String, provider: String?): JsonObject {
        val a = try {
            agent(role, provider)
        } catch (e: PackageException) {
            val p = ConfigSchema.provider(provider ?: "")
            return buildJsonObject {
                put("installed", false)
                put("error", e.message)
                p?.let {
                    put("provider", it.id)
                    put("install", it.install)
                    put("auth", it.auth)
                }
            }
        }
        return buildJsonObject {
            put("provider", a.provider.id)
            put("installed", true)
            put("path", a.command.first())
            put("signedIn", AcpAgents.signedIn(a.provider.id, a.env)?.let(::JsonPrimitive) ?: JsonNull)
            put("auth", a.provider.auth)
            putJsonArray("authMethods") { a.provider.authMethods.forEach { add(JsonPrimitive(it)) } }
        }
    }

    fun models(role: String, provider: String?, baseUrl: String?): List<String> {
        if (role !in setOf("llm", "taskLlm", "rpLlm")) throw UsageException("role is llm, taskLlm or rpLlm")
        val config = Launch.readConfig(bot)
        val vars = Launch.variables(layout, bot)
        val ep = (config[role] ?: config["llm"]) as? JsonObject ?: JsonObject(emptyMap())
        fun s(k: String) = (ep[k] as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, vars::get) }
        val p = ConfigSchema.provider(provider ?: s("provider") ?: "")
        if (p != null && p.kind != "openai") return emptyList()
        val url = (baseUrl?.ifBlank { null } ?: s("baseUrl")?.ifBlank { null } ?: p?.baseUrl ?: return emptyList()).trimEnd('/')
        if (!url.startsWith("http://") && !url.startsWith("https://")) return emptyList()
        val isAndy = p?.id == "andy"
        var key = s("apiKey").orEmpty().ifEmpty { p?.keyEnv?.let(vars::get).orEmpty() }
        var usedOAuth = false
        val authFile = AndyOAuth.authFile(layout, vars)
        if (key.isEmpty() && isAndy) {
            key = AndyOAuth.validAccessToken(url, authFile).orEmpty()
            usedOAuth = key.isNotEmpty()
        }
        val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
        fun send(token: String): HttpResponse<String> {
            val req = HttpRequest.newBuilder(URI.create("$url/models")).timeout(Duration.ofSeconds(6)).GET()
            if (token.isNotEmpty()) req.header("Authorization", "Bearer $token")
            if (isAndy) req.header("X-Title", AndyOAuth.CLIENT_TITLE)
            return runCatching { http.send(req.build(), HttpResponse.BodyHandlers.ofString()) }
                .getOrElse { throw PackageException("$url did not answer: ${it.message}") }
        }
        var res = send(key)
        if (res.statusCode() == 401 && usedOAuth) {
            val refreshed = AndyOAuth.validAccessToken(url, authFile, forceRefresh = true, failedToken = key)
            if (!refreshed.isNullOrEmpty()) res = send(refreshed)
        }
        if (res.statusCode() !in 200..299) throw PackageException("$url/models answered ${res.statusCode()}")
        val data = runCatching { (PkgJson.parseToJsonElement(res.body()) as JsonObject)["data"] as JsonArray }.getOrNull() ?: return emptyList()
        return data.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content }.distinct().sorted().take(2000)
    }

    private fun secretVar(config: JsonObject, path: String): String {
        val root = path.substringBeforeLast('.')
        val provider = (config.at("$root.provider") as? JsonPrimitive)?.content?.let { p ->
            EnvRefs.resolve(p, Launch.variables(layout, bot)::get)
        }
        return when {
            path == "api.authKey" -> "MINDCRAFT_API_KEY"
            path == "decisions.apiKey" -> ConfigSchema.DECISION_PROVIDERS.firstOrNull { it.id == (provider ?: "openrouter") }?.keyEnv ?: "DECISIONS_API_KEY"
            path.startsWith("voice.") -> root.replace('.', '_').uppercase() + "_API_KEY"
            path == "unsafe.webSearch.apiKey" -> "WEB_SEARCH_API_KEY"
            else -> provider?.let { ConfigSchema.provider(it)?.keyEnv }?.takeIf { it.isNotEmpty() && uses(config, it) == 0 }
                ?: (root.replace('.', '_').uppercase() + "_API_KEY")
        }
    }

    // puts back literal secrets the ui received masked as "***"
    private fun restoreMasked(new: JsonElement, old: JsonElement?): JsonElement = when (new) {
        is JsonObject -> JsonObject(new.mapValues { (k, v) -> restoreMasked(v, (old as? JsonObject)?.get(k)) })
        is JsonArray -> JsonArray(new.mapIndexed { i, v -> restoreMasked(v, (old as? JsonArray)?.getOrNull(i)) })
        is JsonPrimitive -> if (new.isString && new.content == "***" && old is JsonPrimitive && old.isString) old else new
    }

    private fun profileName(config: JsonObject) =
        (config["profile"] as? JsonPrimitive)?.content?.let { EnvRefs.resolve(it, Launch.variables(layout, bot)::get) }?.ifBlank { null } ?: "default"

    fun profiles(): List<String> = listOf(bot.profiles, layout.defaults.resolve("profiles"))
        .filter { it.isDirectory() }
        .flatMap { d -> d.listDirectoryEntries("*.json").map { it.nameWithoutExtension } }
        .distinct().sorted()

    fun profile(name: String): JsonObject {
        checkProfileName(name)
        val file = listOf(bot.profiles, layout.defaults.resolve("profiles")).map { it.resolve("$name.json") }.firstOrNull { it.exists() }
            ?: return buildJsonObject {
                put("name", name)
                put("missing", true)
            }
        val p = runCatching { PkgJson.parseToJsonElement(file.readText()) as JsonObject }.getOrElse { throw PackageException("${file.name}: ${it.message}") }
        return JsonObject(p + ("file" to JsonPrimitive(file.toString())))
    }

    fun saveProfile(name: String, body: JsonObject) {
        checkProfileName(name)
        body.keys.firstOrNull { it !in PROFILE_KEYS }?.let { throw UsageException("profile: unknown field '$it'") }
        for (k in listOf("name", "personality", "systemPromptPrefix", "modelOverride")) {
            body[k]?.let { if (it !is JsonNull && (it !is JsonPrimitive || !it.isString)) throw UsageException("profile.$k must be text") }
        }
        body["chattiness"]?.let { if ((it as? JsonPrimitive)?.content !in setOf("quiet", "normal", "chatty")) throw UsageException("profile.chattiness is quiet, normal or chatty") }
        body["examples"]?.let { e -> if (e !is JsonArray || e.any { it !is JsonPrimitive || !it.isString }) throw UsageException("profile.examples must be a list of lines") }
        body["temperatureOverride"]?.let { t ->
            if (t !is JsonNull && (t as? JsonPrimitive)?.doubleOrNull?.takeIf { it in 0.0..2.0 } == null) throw UsageException("profile.temperatureOverride is 0..2")
        }
        val clean = JsonObject(body.filterValues { it !is JsonNull })
        writeAtomically(bot.profiles.resolve("$name.json"), PkgJson.encodeToString(JsonObject.serializer(), clean))
    }

    private fun checkProfileName(name: String) {
        if (!Regex("[A-Za-z0-9_-]{1,40}").matches(name)) throw UsageException("a profile name is 1-40 letters, digits, - or _")
    }

    companion object {
        private val probeCache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()
        private const val PROBE_TTL_MS = 15 * 60_000L

        fun forgetProbes() = probeCache.clear()

        private val PROFILE_KEYS = setOf("name", "personality", "systemPromptPrefix", "examples", "modelOverride", "temperatureOverride", "chattiness")

        fun JsonObject.remove(path: String): JsonObject {
            val key = path.substringBefore('.')
            if ('.' !in path) return JsonObject(this - key)
            val child = this[key] as? JsonObject ?: return this
            return JsonObject(this + (key to child.remove(path.substringAfter('.'))))
        }
    }
}
