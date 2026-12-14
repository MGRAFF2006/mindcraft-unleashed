package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Path
import kotlin.io.path.readText

// matches the mod's env:/file: syntax for fields the cli reads
object EnvRefs {
    private const val NAME = "[A-Za-z_][A-Za-z0-9_]*"
    private val WHOLE = Regex("^env:($NAME)(?::-(.*))?$", RegexOption.DOT_MATCHES_ALL)
    private val INTERPOLATED = Regex("\\$\\{env:($NAME)(?::-([^}]*))?}")

    val readFileOrNull: (String) -> String? = { runCatching { Path.of(it).readText() }.getOrNull() }

    fun isReference(s: String): Boolean =
        WHOLE.matches(s) || (s.startsWith("file:") && s.length > 5) || INTERPOLATED.containsMatchIn(s) ||
            (s.startsWith("\\") && isReference(s.substring(1)))

    fun resolve(raw: String, env: (String) -> String?, readFile: (String) -> String? = readFileOrNull): String? {
        if (raw.startsWith("\\") && isReference(raw.substring(1))) return raw.substring(1)
        WHOLE.matchEntire(raw)?.let { m ->
            return env(m.groupValues[1])?.takeIf { it.isNotEmpty() } ?: m.groups[2]?.value
        }
        if (raw.startsWith("file:") && raw.length > 5) return readFile(raw.substring(5))?.trim()
        if (!INTERPOLATED.containsMatchIn(raw)) return raw
        var unset = false
        val out = INTERPOLATED.replace(raw) { m ->
            val resolved = env(m.groupValues[1])?.takeIf { it.isNotEmpty() } ?: m.groups[2]?.value
            if (resolved == null) {
                unset = true
                ""
            } else {
                resolved
            }
        }
        return if (unset) null else out
    }
}

object BotConfig {
    fun research(config: JsonObject): JsonObject {
        var c = config
            .set("server.autoConnect", JsonPrimitive(false))
            .set("server.agentWithoutAutoConnect", JsonPrimitive(true))
            .set("research.enabled", JsonPrimitive(true))
            .set("behavior.brainEnabled", JsonPrimitive(false))
        val host = (config.at("packDev.host") as? JsonPrimitive)?.contentOrNull
        if (host == null || host == "off") c = c.set("packDev.host", JsonPrimitive("research"))
        return c
    }

    data class Api(val enabled: Boolean, val port: Int, val bind: String, val authKey: String)

    fun render(template: JsonObject, apiPort: Int, apiBind: String): JsonObject {
        var c = template.set("version", JsonPrimitive(ConfigMigrations.CURRENT))
        c = c.set("api.enabled", JsonPrimitive(true))
        c = c.set("api.port", JsonPrimitive(apiPort))
        c = c.set("api.bindAddress", JsonPrimitive(apiBind))
        return c
    }

    fun api(config: JsonObject, env: (String) -> String?): Api {
        fun str(path: String): String? = (config.at(path) as? JsonPrimitive)?.let { p ->
            val raw = p.contentOrNull ?: return@let null
            if (p.isString) EnvRefs.resolve(raw, env) else raw
        }
        val port = str("api.port")?.let { it.toIntOrNull() ?: throw PackageException("api.port '$it' is not a number") } ?: 8081
        return Api(
            enabled = str("api.enabled")?.toBooleanStrictOrNull() ?: false,
            port = port,
            bind = str("api.bindAddress") ?: "127.0.0.1",
            authKey = str("api.authKey").orEmpty(),
        )
    }

    // refuse non-loopback binds without an auth key (the mod only warns)
    fun bindProblem(api: Api): String? =
        if (!isLoopback(api.bind) && api.authKey.isBlank()) "the API binds ${api.bind} without api.authKey; set MINDCRAFT_API_KEY in the bot's .env or bind 127.0.0.1"
        else null

    fun isLoopback(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]")
        if (h.equals("localhost", ignoreCase = true)) return true
        val literal = h.matches(Regex("[0-9.]+")) || h.contains(':')
        if (!literal) return false
        return runCatching { InetAddress.getByName(h).isLoopbackAddress }.getOrDefault(false)
    }

    fun JsonElement.at(path: String): JsonElement? =
        path.split('.').fold<String, JsonElement?>(this) { o, k -> (o as? JsonObject)?.get(k) }

    fun JsonObject.set(path: String, value: JsonElement): JsonObject {
        val key = path.substringBefore('.')
        if ('.' !in path) return JsonObject(this + (key to value))
        val child = this[key] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(this + (key to child.set(path.substringAfter('.'), value)))
    }
}

object ConfigMigrations {
    const val CURRENT = 1

    data class Result(val config: JsonObject, val from: Int, val to: Int) {
        val changed get() = from != to
    }

    private val steps: Map<Int, (JsonObject) -> JsonObject> = mapOf(
        0 to { c -> c },
    )

    fun versionOf(config: JsonObject): Int =
        (config["version"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0

    fun migrate(config: JsonObject, target: Int = CURRENT): Result {
        val from = versionOf(config)
        if (from > target) throw PackageException("mindcraft.json is version $from, newer than this package understands ($target)")
        var c = config
        for (v in from until target) {
            val step = steps[v] ?: throw PackageException("no migration from mindcraft.json version $v")
            c = with(BotConfig) { step(c).set("version", JsonPrimitive(v + 1)) }
        }
        return Result(c, from, target)
    }
}

object Ports {
    const val FIRST = 8081

    fun next(taken: Set<Int>, isFree: (Int) -> Boolean = ::isFree, first: Int = FIRST): Int {
        var p = first
        while (p <= 65535) {
            if (p !in taken && isFree(p)) return p
            p++
        }
        throw PackageException("no free API port from $first")
    }

    fun isFree(port: Int): Boolean =
        runCatching { ServerSocket(port, 1, InetAddress.getLoopbackAddress()).use { } }.isSuccess
}
