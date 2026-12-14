package org.mindcraftce.bench

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.YamlTaggedNode
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

data class Scenario(
    val id: String,
    val suite: String,
    val title: String,
    val mc: List<String>,
    val world: WorldSpec,
    val setup: List<SetupStep>,
    val task: TaskSpec?,
    val timeout: Duration,
    val success: List<Check>,
    val failure: List<Check>,
    val hold: Hold? = null,
    val budget: Budget,
    val repeat: Int,
    val config: Map<String, Any?>,
    val packs: Map<String, String> = emptyMap(),
) {
    fun appliesTo(version: String): Boolean = mc.isEmpty() || mc.any { version == it || version.startsWith("$it.") }
}

data class WorldSpec(
    val seed: String? = null,
    val type: String = "normal",
    val difficulty: String = "peaceful",
    val gamerules: Map<String, String> = emptyMap(),
    val time: String? = null,
    val weather: String? = null,
) {
    val levelType: String get() = when (type) {
        "flat", "superflat" -> "minecraft:flat"
        "normal", "default" -> "minecraft:normal"
        "large_biomes", "amplified" -> "minecraft:$type"
        else -> type
    }
}

sealed interface SetupStep {
    data class Command(val command: String, val expect: Expect? = null) : SetupStep
    data class Wait(val duration: Duration) : SetupStep
}

data class TaskSpec(val steps: List<TaskStep>)

sealed interface TaskStep {
    data class Chat(val sender: String, val message: String) : TaskStep
    data class Goal(val goal: String) : TaskStep
    data class Wait(val duration: Duration) : TaskStep
    data class Command(val command: String, val expect: Expect? = null) : TaskStep
    data class WaitFor(val check: Check, val timeout: Duration? = null) : TaskStep
}

data class Hold(val duration: Duration, val grace: Duration = Duration.ZERO, val checks: List<Check>)

data class Budget(val usd: Double? = null, val tokens: Long? = null)

class ScenarioException(message: String) : Exception(message)

object Scenarios {
    private val yaml = Yaml.default

    fun resolve(target: String, root: Path): List<Scenario> {
        val asPath = Path.of(target)
        val dir = when {
            Files.isRegularFile(asPath) -> return listOf(load(asPath))
            // prefer a suite name over a repo dir with the same name (like build)
            !target.contains('/') && root.resolve(target).isDirectory() -> root.resolve(target)
            asPath.isDirectory() -> asPath
            else -> throw ScenarioException("No suite or scenario file '$target' (suites live in $root)")
        }
        val files = dir.listDirectoryEntries().filter { it.extension in setOf("yaml", "yml") }.sortedBy { it.name }
        if (files.isEmpty()) throw ScenarioException("Suite '$target' has no scenarios in $dir")
        val scenarios = files.map(::load)
        scenarios.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let {
            throw ScenarioException("Duplicate scenario id '$it' in $dir")
        }
        return scenarios
    }

    fun load(file: Path): Scenario = try {
        parse(file.readText(), defaultId = file.fileName.toString().substringBeforeLast('.'), defaultSuite = file.parent?.name ?: "")
    } catch (e: ScenarioException) {
        throw ScenarioException("${file}: ${e.message}")
    }

    fun parse(text: String, defaultId: String = "scenario", defaultSuite: String = ""): Scenario {
        val root = try { plain(yaml.parseToYamlNode(text)) } catch (e: Exception) {
            if (e is ScenarioException) throw e
            throw ScenarioException("invalid YAML: ${e.message}")
        }
        val map = root.asMap("scenario")
        map.only("scenario", "id", "suite", "title", "mc", "world", "setup", "task", "timeout", "success", "failure", "hold", "budget", "repeat", "config", "packs")
        val success = map["success"]?.asList("success")?.mapIndexed { i, c -> Checks.parse(c, "success[$i]") }.orEmpty()
        if (success.isEmpty()) throw ScenarioException("'success' needs at least one check")
        return Scenario(
            id = map.string("id") ?: defaultId,
            suite = map.string("suite") ?: defaultSuite,
            title = map.string("title") ?: "",
            mc = when (val mc = map["mc"]) {
                null -> emptyList()
                is List<*> -> mc.map { it.toString() }
                else -> listOf(mc.toString())
            },
            world = map["world"]?.let { parseWorld(it.asMap("world")) } ?: WorldSpec(),
            setup = map["setup"]?.asList("setup")?.mapIndexed { i, s -> parseSetup(s, "setup[$i]") }.orEmpty(),
            task = map["task"]?.let(::parseTask),
            timeout = map.string("timeout")?.let { parseDuration(it, "timeout") } ?: Duration.ofMinutes(5),
            success = success,
            failure = map["failure"]?.asList("failure")?.mapIndexed { i, c -> Checks.parse(c, "failure[$i]") }.orEmpty(),
            hold = map["hold"]?.let { parseHold(it.asMap("hold")) },
            budget = map["budget"]?.asMap("budget")?.let { b ->
                b.only("budget", "usd", "tokens")
                Budget(b.double("usd", "budget"), b.double("tokens", "budget")?.toLong())
            } ?: Budget(),
            repeat = map.double("repeat", "repeat")?.toInt()?.coerceAtLeast(1) ?: 1,
            config = map["config"]?.asMap("config").orEmpty(),
            packs = map["packs"]?.asMap("packs")?.mapValues { (path, content) ->
                if (path.startsWith("/") || path.split('/').any { it == ".." || it.isEmpty() })
                    throw ScenarioException("packs: '$path' must be a relative path inside mindcraft/mods")
                content?.toString() ?: throw ScenarioException("packs.$path: needs the file content")
            }.orEmpty(),
        )
    }

    private fun parseWorld(map: Map<String, Any?>): WorldSpec {
        map.only("world", "seed", "type", "difficulty", "gamerules", "time", "weather")
        return WorldSpec(
            seed = map.string("seed"),
            type = map.string("type") ?: "normal",
            difficulty = map.string("difficulty") ?: "peaceful",
            gamerules = map["gamerules"]?.asMap("world.gamerules")?.mapValues { it.value.toString() }.orEmpty(),
            time = map.string("time"),
            weather = map.string("weather"),
        )
    }

    private fun parseSetup(node: Any?, at: String): SetupStep = when (node) {
        is String -> SetupStep.Command(node)
        is Map<*, *> -> {
            @Suppress("UNCHECKED_CAST") val map = node as Map<String, Any?>
            when {
                "wait" in map -> {
                    map.only(at, "wait")
                    SetupStep.Wait(parseDuration(map.string("wait")!!, "$at.wait"))
                }
                "rcon" in map -> {
                    map.only(at, "rcon", "expect")
                    SetupStep.Command(map.string("rcon")!!, map["expect"]?.let { Checks.parseExpect(it.asMap("$at.expect"), "$at.expect") })
                }
                else -> throw ScenarioException("$at: expected a command string, {rcon: ...} or {wait: ...}")
            }
        }
        else -> throw ScenarioException("$at: expected a command string, {rcon: ...} or {wait: ...}")
    }

    private fun parseTask(node: Any?): TaskSpec = when (node) {
        is List<*> -> {
            if (node.isEmpty()) throw ScenarioException("task: the step list is empty")
            TaskSpec(node.mapIndexed { i, step -> parseTaskStep(step.asMap("task[$i]"), "task[$i]") })
        }
        else -> {
            val map = node.asMap("task")
            map.only("task", "chat", "goal")
            val steps = listOfNotNull(map["chat"]?.let { parseChat(it, "task.chat") }, map.string("goal")?.let(TaskStep::Goal))
            if (steps.isEmpty()) throw ScenarioException("task needs 'chat' or 'goal'")
            TaskSpec(steps)
        }
    }

    private fun parseTaskStep(map: Map<String, Any?>, at: String): TaskStep = when {
        "chat" in map -> {
            map.only(at, "chat")
            parseChat(map["chat"], "$at.chat")
        }
        "goal" in map -> {
            map.only(at, "goal")
            TaskStep.Goal(map.string("goal")!!)
        }
        "wait" in map -> {
            map.only(at, "wait")
            TaskStep.Wait(parseDuration(map.string("wait")!!, "$at.wait"))
        }
        "rcon" in map -> {
            map.only(at, "rcon", "expect")
            TaskStep.Command(map.string("rcon")!!, map["expect"]?.let { Checks.parseExpect(it.asMap("$at.expect"), "$at.expect") })
        }
        "waitFor" in map -> {
            map.only(at, "waitFor", "timeout")
            TaskStep.WaitFor(Checks.parse(map["waitFor"], "$at.waitFor"), map.string("timeout")?.let { parseDuration(it, "$at.timeout") })
        }
        else -> throw ScenarioException("$at: expected one of chat, goal, wait, rcon, waitFor")
    }

    private fun parseChat(node: Any?, at: String): TaskStep.Chat = when (node) {
        is String -> TaskStep.Chat("Tester", node)
        else -> node.asMap(at).let { c ->
            c.only(at, "sender", "message")
            TaskStep.Chat(c.string("sender") ?: "Tester", c.string("message") ?: throw ScenarioException("$at needs 'message'"))
        }
    }

    private fun parseHold(map: Map<String, Any?>): Hold {
        map.only("hold", "for", "grace", "checks")
        val checks = map["checks"]?.asList("hold.checks")?.mapIndexed { i, c -> Checks.parse(c, "hold.checks[$i]") }.orEmpty()
        if (checks.isEmpty()) throw ScenarioException("hold needs at least one check")
        return Hold(
            duration = parseDuration(map.string("for") ?: throw ScenarioException("hold needs 'for' (a duration)"), "hold.for"),
            grace = map.string("grace")?.let { parseDuration(it, "hold.grace") } ?: Duration.ZERO,
            checks = checks,
        )
    }

    private fun plain(node: YamlNode): Any? = when (node) {
        is YamlMap -> node.entries.entries.associate { (k, v) -> k.content to plain(v) }
        is YamlList -> node.items.map(::plain)
        is YamlScalar -> node.content
        is YamlNull -> null
        is YamlTaggedNode -> plain(node.innerNode)
    }
}

fun parseDuration(text: String, at: String = "duration"): Duration {
    val m = Regex("""^\s*(\d+(?:\.\d+)?)\s*(ms|s|m|h)?\s*$""").find(text)
        ?: throw ScenarioException("$at: '$text' is not a duration (like 90s, 15m, 1h)")
    val n = m.groupValues[1].toDouble()
    val ms = when (m.groupValues[2]) {
        "ms" -> n
        "", "s" -> n * 1_000
        "m" -> n * 60_000
        else -> n * 3_600_000
    }
    return Duration.ofMillis(ms.toLong())
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asMap(at: String): Map<String, Any?> =
    this as? Map<String, Any?> ?: throw ScenarioException("$at: expected a mapping")

internal fun Any?.asList(at: String): List<Any?> = this as? List<Any?> ?: throw ScenarioException("$at: expected a list")

internal fun Map<String, Any?>.string(key: String): String? = when (val v = this[key]) {
    null -> null
    is String -> v
    else -> throw ScenarioException("'$key' must be a scalar")
}

internal fun Map<String, Any?>.double(key: String, at: String): Double? = string(key)?.let {
    it.toDoubleOrNull() ?: throw ScenarioException("$at.$key: '$it' is not a number")
}

internal fun Map<String, Any?>.only(at: String, vararg keys: String) {
    val unknown = this.keys - keys.toSet()
    if (unknown.isNotEmpty()) throw ScenarioException("$at: unknown key(s) ${unknown.joinToString()}; expected ${keys.joinToString()}")
}
