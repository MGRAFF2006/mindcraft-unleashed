package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.Downloads
import org.mindcraftce.headlessmc.Platform
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

// installs binary acp agents from the registry into agents/ and probes their models and auth
object AcpAgents {
    const val REGISTRY = "https://cdn.agentclientprotocol.com/registry/v1/latest/registry.json"

    fun bin(layout: Layout): Path = layout.home.resolve("agents").resolve("bin")

    fun pathDirs(layout: Layout): List<Path> {
        val agents = layout.home.resolve("agents")
        if (!agents.isDirectory()) return emptyList()
        val own = if (Platform.current().windows) agents.listDirectoryEntries().filter { it.isDirectory() && it.fileName.toString() != "bin" } else emptyList()
        return listOf(bin(layout)).filter { it.isDirectory() } + own
    }

    fun withPath(layout: Layout, vars: Map<String, String>): Map<String, String> {
        val dirs = pathDirs(layout)
        if (dirs.isEmpty()) return vars
        val key = vars.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
        val old = vars[key].orEmpty()
        return vars + (key to (dirs.map { it.toString() } + listOfNotNull(old.ifEmpty { null })).joinToString(File.pathSeparator))
    }

    fun registryPlatform(p: Platform = Platform.current()): String {
        val os = if (p.os == "macos") "darwin" else p.os
        val arch = when (p.arch) {
            "arm64" -> "aarch64"
            "x64" -> "x86_64"
            else -> p.arch
        }
        return "$os-$arch"
    }

    data class Build(val version: String, val archive: String, val sha256: String, val cmd: String, val args: List<String>)

    fun build(registry: String, agentId: String, platform: String): Build {
        val agents = (PkgJson.parseToJsonElement(registry).jsonObject["agents"] as? JsonArray)
            ?: throw PackageException("the ACP registry has no agent list")
        val agent = agents.mapNotNull { it as? JsonObject }.firstOrNull { (it["id"] as? JsonPrimitive)?.content == agentId }
            ?: throw PackageException("the ACP registry has no agent '$agentId'")
        val b = (agent["distribution"] as? JsonObject)?.get("binary") as? JsonObject
            ?: throw PackageException("$agentId has no binary build in the ACP registry")
        val build = b[platform] as? JsonObject ?: throw PackageException("$agentId has no build for $platform (only ${b.keys.joinToString()})")
        fun s(k: String) = (build[k] as? JsonPrimitive)?.content ?: throw PackageException("$agentId $platform: no $k in the registry")
        return Build(
            version = (agent["version"] as? JsonPrimitive)?.content ?: "unknown",
            archive = s("archive"), sha256 = s("sha256").lowercase(), cmd = s("cmd"),
            args = (build["args"] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty(),
        )
    }

    fun install(layout: Layout, agentId: String, launcher: String, log: (String) -> Unit, fetch: (String) -> String = ::get): String {
        log("Reading the ACP registry ($REGISTRY)")
        val b = build(fetch(REGISTRY), agentId, registryPlatform())
        if (!b.archive.startsWith("https://")) throw PackageException("$agentId: the registry's download is not https (${b.archive})")
        log("$agentId ${b.version} for ${registryPlatform()}: ${b.archive}")
        val agents = layout.home.resolve("agents")
        val zip = Downloads.verified(b.archive, b.sha256, agents.resolve("downloads").resolve(b.archive.substringAfterLast('/')), log)
        log("sha256 matches the registry")
        val dir = agents.resolve(agentId)
        val staging = agents.resolve("$agentId.part")
        staging.toFile().deleteRecursively()
        unzip(zip, staging)
        dir.toFile().deleteRecursively()
        Files.move(staging, dir)
        val exe = dir.resolve(b.cmd.removePrefix("./")).normalize()
        if (!exe.startsWith(dir) || !exe.exists()) throw PackageException("$agentId: ${b.cmd} is not in the download")
        // zip entries lose exec bits and the agent runs helper binaries inside its dir
        dir.toFile().walk().filter { it.isFile }.forEach { it.setExecutable(true) }
        dir.resolve("VERSION").writeText(b.version + "\n")
        if (!Platform.current().windows) {
            val bin = bin(layout).createDirectories()
            val script = bin.resolve(launcher)
            val args = (listOf(exe.toString()) + b.args).joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
            script.writeText("#!/bin/sh\n# $agentId ${b.version} from the ACP registry, installed by mindcraft\nexec $args \"\$@\"\n")
            script.toFile().setExecutable(true)
            log("Installed $agentId ${b.version}: $launcher runs $exe")
        } else log("Installed $agentId ${b.version} in $dir (on the bots' PATH)")
        // downloads are a few hundred mb, drop the zip once unpacked
        Files.deleteIfExists(zip)
        return b.version
    }

    private fun unzip(zip: Path, into: Path) {
        into.createDirectories()
        val root = into.toAbsolutePath().normalize()
        ZipInputStream(Files.newInputStream(zip)).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val target = root.resolve(e.name).normalize()
                if (!target.startsWith(root)) throw PackageException("${zip.fileName}: entry ${e.name} points outside its folder")
                if (e.isDirectory) target.createDirectories()
                else {
                    target.parent.createDirectories()
                    Files.copy(z, target, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private fun get(url: String): String {
        val res = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()
            .send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString())
        if (res.statusCode() != 200) throw PackageException("$url answered HTTP ${res.statusCode()}")
        return res.body()
    }

    fun probe(command: List<String>, env: Map<String, String>, authMethod: String?,
              timeoutMs: Long = if (authMethod?.startsWith("oauth") == true || authMethod == "chat-gpt") 300_000 else 60_000): JsonObject {
        val dir = Files.createTempDirectory("mindcraft-acp-probe")
        val proc = ProcessBuilder(command)
            .directory(dir.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .also {
                it.environment().clear()
                it.environment().putAll(env)
            }
            .start()
        val lines = LinkedBlockingQueue<String>()
        Thread({ runCatching { proc.inputStream.bufferedReader().forEachLine(lines::put) } }, "acp-probe-reader").apply {
            isDaemon = true
            start()
        }
        val out = proc.outputStream.bufferedWriter()
        val deadline = System.currentTimeMillis() + timeoutMs
        var nextId = 0

        fun call(method: String, params: JsonObject): JsonObject {
            val id = ++nextId
            val req = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            out.write(req.toString())
            out.newLine()
            out.flush()
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0 || !proc.isAlive && lines.isEmpty()) throw PackageException("the agent did not answer $method" + if (!proc.isAlive) " (it exited with ${proc.exitValue()})" else "")
                val line = lines.poll(left, TimeUnit.MILLISECONDS) ?: continue
                val msg = runCatching { PkgJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val mid = (msg["id"] as? JsonPrimitive)?.content
                if (msg["method"] != null && mid != null) {
                    // reject agent-initiated callbacks (permissions, files) during probe
                    val reply = buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", msg["id"]!!)
                        put(
                            "error",
                            buildJsonObject {
                                put("code", -32601)
                                put("message", "not supported")
                            }
                        )
                    }
                    out.write(reply.toString())
                    out.newLine()
                    out.flush()
                    continue
                }
                if (mid != id.toString()) continue
                (msg["error"] as? JsonObject)?.let { err ->
                    throw AcpError((err["code"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0, (err["message"] as? JsonPrimitive)?.content ?: "error")
                }
                return msg["result"] as? JsonObject ?: JsonObject(emptyMap())
            }
        }

        try {
            val init = call("initialize", buildJsonObject {
                put("protocolVersion", 1)
                put("clientCapabilities", buildJsonObject {
                    put("fs", buildJsonObject {
                        put("readTextFile", false)
                        put("writeTextFile", false)
                    })
                    put("terminal", false)
                })
                put("clientInfo", buildJsonObject {
                    put("name", "mindcraft")
                    put("version", "probe")
                })
            })
            val methods = (init["authMethods"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val info = (init["agentInfo"] as? JsonObject)
            val newSession = buildJsonObject {
                put("cwd", dir.toString())
                put("mcpServers", JsonArray(emptyList()))
            }
            val session = try {
                call("session/new", newSession)
            } catch (e: AcpError) {
                val ids = methods.mapNotNull { (it["id"] as? JsonPrimitive)?.content }
                val method = authMethod?.ifBlank { null } ?: ids.firstOrNull { Regex("api[-_]?key").containsMatchIn(it) && env.keys.any { k -> k.endsWith("API_KEY") && env[k]!!.isNotBlank() } }
                if (e.code != -32000 || method == null || method !in ids) {
                    return buildJsonObject {
                        put("ok", false)
                        put("error", if (e.code == -32000) "the agent needs a sign-in first" else e.message)
                        put("signIn", e.code == -32000)
                        putMethods(methods)
                        info?.let { put("agent", it) }
                    }
                }
                call("authenticate", buildJsonObject { put("methodId", method) })
                call("session/new", newSession)
            }
            val sid = (session["sessionId"] as? JsonPrimitive)?.content
            var options = (session["configOptions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun option(category: String) = options.firstOrNull { (it["category"] as? JsonPrimitive)?.content == category }
            fun values(o: JsonObject?) = (o?.get("options") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("value") as? JsonPrimitive }.map { it.content }
            val legacy = (session["models"] as? JsonObject)
            val legacyIds = (legacy?.get("availableModels") as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("modelId") as? JsonPrimitive)?.content }
            val modelOption = option("model")
            val models = if (modelOption != null) {
                (modelOption["options"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            } else {
                legacyIds.map { it.substringBefore('[') }.distinct().map {
                    buildJsonObject {
                        put("value", it)
                        put("name", it)
                    }
                }
            }
            val current = (modelOption?.get("currentValue") as? JsonPrimitive)?.content ?: (legacy?.get("currentModelId") as? JsonPrimitive)?.content?.substringBefore('[')
            // effort options can depend on the model (like codex) so probe each model
            val perModel = LinkedHashMap<String, List<String>>()
            fun legacyEfforts(m: String) = legacyIds.filter { it.substringBefore('[') == m }.mapNotNull { Regex("""\[(\w+)]$""").find(it)?.groupValues?.get(1) }
            current?.let { perModel[it] = values(option("thought_level")).ifEmpty { legacyEfforts(it) } }
            for (m in models.mapNotNull { (it["value"] as? JsonPrimitive)?.content }) {
                if (m in perModel) continue
                if (modelOption != null && sid != null) {
                    val req = buildJsonObject {
                        put("sessionId", sid)
                        put("configId", modelOption["id"]!!)
                        put("value", m)
                    }
                    val answer = runCatching { call("session/set_config_option", req) }.getOrNull()
                    (answer?.get("configOptions") as? JsonArray)?.let { u -> options = u.mapNotNull { it as? JsonObject } }
                    perModel[m] = values(option("thought_level")).ifEmpty { legacyEfforts(m) }
                } else perModel[m] = legacyEfforts(m)
            }
            return buildJsonObject {
                put("ok", true)
                put("signedIn", true)
                info?.let { put("agent", it) }
                putMethods(methods)
                put("models", buildJsonArray {
                    models.forEach { o ->
                        addJsonObject {
                            put("value", o["value"]!!)
                            put("name", o["name"] ?: o["value"]!!)
                            o["description"]?.takeIf { it !is JsonNull }?.let { put("description", it) }
                        }
                    }
                })
                current?.let { put("currentModel", it) }
                put("modelEfforts", buildJsonObject { perModel.forEach { (m, e) -> put(m, JsonArray(e.filter { it != "default" }.map(::JsonPrimitive))) } })
                put("efforts", JsonArray(perModel.values.flatten().filter { it != "default" }.distinct().map(::JsonPrimitive)))
            }
        } finally {
            runCatching { out.close() }
            proc.destroy()
            if (!proc.waitFor(3, TimeUnit.SECONDS)) proc.destroyForcibly()
            dir.toFile().deleteRecursively()
        }
    }

    fun signedIn(providerId: String, env: Map<String, String>): Boolean? {
        val path = env.entries.firstOrNull { it.key.equals("PATH", true) }?.value
        fun run(vararg cmd: String): Pair<Int, String>? {
            val exe = Checks.which(cmd[0], path) ?: return null
            return runCatching {
                val p = ProcessBuilder(listOf(exe.toString()) + cmd.drop(1))
                    .redirectErrorStream(true)
                    .redirectInput(ProcessBuilder.Redirect.from(Hmc.nullFile()))
                    .also {
                        it.environment().clear()
                        it.environment().putAll(env)
                    }
                    .start()
                val out = p.inputStream.bufferedReader().readText()
                if (!p.waitFor(20, TimeUnit.SECONDS)) {
                    p.destroyForcibly()
                    return null
                }
                p.exitValue() to out
            }.getOrNull()
        }
        return when (providerId) {
            "claude-code" -> run("claude", "auth", "status", "--json")?.let { (_, out) ->
                runCatching { ((PkgJson.parseToJsonElement(out.substring(out.indexOf('{'))) as JsonObject)["loggedIn"] as JsonPrimitive).content.toBoolean() }.getOrNull()
            }
            "codex" -> run("codex", "login", "status")?.let { (code, out) -> code == 0 && "logged in" in out.lowercase() }
            else -> null
        }
    }

    private fun JsonObjectBuilder.putMethods(methods: List<JsonObject>) = put("authMethods", buildJsonArray {
        methods.forEach { m ->
            addJsonObject {
                put("id", m["id"]!!)
                put("name", m["name"] ?: m["id"]!!)
                m["description"]?.let { put("description", it) }
            }
        }
    })

    class AcpError(val code: Int, message: String) : Exception(message)

    fun tokenize(commandLine: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var quoted = false
        for (c in commandLine.trim()) when {
            c == '"' -> quoted = !quoted
            c.isWhitespace() && !quoted -> {
                if (cur.isNotEmpty()) {
                    out += cur.toString()
                    cur.clear()
                }
            }
            else -> cur.append(c)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
