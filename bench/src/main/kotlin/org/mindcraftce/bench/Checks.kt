package org.mindcraftce.bench

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

data class BotEvent(val id: Long, val timestamp: Long, val type: String, val data: Map<String, String>)

data class Expect(
    val match: Rx? = null,
    val notMatch: Rx? = null,
    val passed: Boolean? = null,
    val count: Double? = null,
    val countAtLeast: Double? = null,
    val countAtMost: Double? = null,
) {
    fun test(output: String, bot: String = ""): CheckResult {
        match?.let { if (!it.regex(bot).containsMatchIn(output)) return CheckResult(false, "no match for /${it.source}/") }
        notMatch?.let { if (it.regex(bot).containsMatchIn(output)) return CheckResult(false, "matched /${it.source}/") }
        val parsed = RconOutput.parse(output)
        passed?.let { want ->
            if (parsed.passed == null) return CheckResult(false, "no pass/fail in output")
            if (parsed.passed != want) return CheckResult(false, if (want) "test failed" else "test passed")
        }
        if (count != null || countAtLeast != null || countAtMost != null) {
            val n = parsed.count ?: return CheckResult(false, "no count in output")
            count?.let { if (n != it) return CheckResult(false, "count ${fmt(n)} != ${fmt(it)}") }
            countAtLeast?.let { if (n < it) return CheckResult(false, "count ${fmt(n)} < ${fmt(it)}") }
            countAtMost?.let { if (n > it) return CheckResult(false, "count ${fmt(n)} > ${fmt(it)}") }
        }
        return CheckResult(true, "ok")
    }
}

data class CheckResult(val ok: Boolean, val detail: String)

interface JudgeContext {
    val bot: String
    fun rcon(command: String): String
    fun events(): List<BotEvent>
    fun status(): JsonObject?
    fun serverLog(): String
}

sealed interface Check {
    val label: String
    fun evaluate(ctx: JudgeContext): CheckResult

    data class Rcon(val command: String, val expect: Expect) : Check {
        override val label get() = "rcon `$command`"
        override fun evaluate(ctx: JudgeContext): CheckResult {
            val output = ctx.rcon(command.withBot(ctx.bot))
            val r = expect.test(output, ctx.bot)
            return r.copy(detail = "${r.detail}: \"${output.trim().take(160)}\"")
        }
    }

    data class Event(
        val type: String,
        val where: Map<String, Rx> = emptyMap(),
        val match: Rx? = null,
        val countAtLeast: Int? = null,
        val countAtMost: Int? = null,
    ) : Check {
        override val label get() = "event $type" + (if (where.isEmpty()) "" else " where $where") + (match?.let { " ~ /${it.source}/" } ?: "")
        override fun evaluate(ctx: JudgeContext): CheckResult {
            val where = where.mapValues { it.value.regex(ctx.bot) }
            val match = match?.regex(ctx.bot)
            val n = ctx.events().count { e ->
                e.type == type &&
                    where.all { (k, re) -> e.data[k]?.let(re::containsMatchIn) == true } &&
                    (match == null || e.data.values.any(match::containsMatchIn))
            }
            val atLeast = countAtLeast ?: if (countAtMost == null) 1 else null
            atLeast?.let { if (n < it) return CheckResult(false, "$n < $it") }
            countAtMost?.let { if (n > it) return CheckResult(false, "$n > $it") }
            return CheckResult(true, "$n event(s)")
        }
    }

    data class Status(
        val field: String,
        val equals: String? = null,
        val match: Rx? = null,
        val atLeast: Double? = null,
        val atMost: Double? = null,
        val within: Box? = null,
    ) : Check {
        override val label get() = "status $field"
        override fun evaluate(ctx: JudgeContext): CheckResult {
            val status = ctx.status() ?: return CheckResult(false, "no status")
            val value = status[field] ?: return CheckResult(false, "no '$field' in status")
            within?.let { box ->
                val pos = value as? JsonObject ?: return CheckResult(false, "'$field' is not a position")
                val p = listOf("x", "y", "z").map { (pos[it] as? JsonPrimitive)?.doubleOrNull ?: return CheckResult(false, "bad position") }
                return if (box.contains(p)) CheckResult(true, "at $p") else CheckResult(false, "at $p, outside $box")
            }
            val text = (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
            equals?.let { if (text != it.withBot(ctx.bot)) return CheckResult(false, "'$text' != '$it'") }
            match?.let { if (!it.regex(ctx.bot).containsMatchIn(text)) return CheckResult(false, "'$text' !~ /${it.source}/") }
            if (atLeast != null || atMost != null) {
                val n = text.toDoubleOrNull() ?: return CheckResult(false, "'$text' is not a number")
                atLeast?.let { if (n < it) return CheckResult(false, "${fmt(n)} < ${fmt(it)}") }
                atMost?.let { if (n > it) return CheckResult(false, "${fmt(n)} > ${fmt(it)}") }
            }
            return CheckResult(true, text)
        }
    }

    data class Log(val match: Rx, val countAtLeast: Int = 1) : Check {
        override val label get() = "log /${match.source}/"
        override fun evaluate(ctx: JudgeContext): CheckResult {
            val n = match.regex(ctx.bot).findAll(ctx.serverLog()).count()
            return CheckResult(n >= countAtLeast, "$n match(es)")
        }
    }

    data class Blocks(val id: String, val from: List<Int>, val to: List<Int>) : Check {
        override val label get() = "blocks $id ${from}..${to}"
        val positions: List<List<Int>> get() {
            val (x0, y0, z0) = from.zip(to).map { (a, b) -> minOf(a, b) }
            val (x1, y1, z1) = from.zip(to).map { (a, b) -> maxOf(a, b) }
            return (y0..y1).flatMap { y -> (x0..x1).flatMap { x -> (z0..z1).map { z -> listOf(x, y, z) } } }
        }
        override fun evaluate(ctx: JudgeContext): CheckResult {
            val all = positions
            val missing = all.filter { p -> RconOutput.parse(ctx.rcon("execute if block ${p.joinToString(" ")} $id")).passed != true }
            return if (missing.isEmpty()) CheckResult(true, "${all.size}/${all.size} placed")
            else CheckResult(false, "${all.size - missing.size}/${all.size} placed, first missing at ${missing.first()}")
        }
    }

    data class Box(val min: List<Double>, val max: List<Double>) {
        fun contains(p: List<Double>) = p.indices.all { p[it] >= min[it] && p[it] <= max[it] }
        override fun toString() = "$min..$max"
    }
}

object Checks {
    fun parse(node: Any?, at: String): Check {
        val map = node.asMap(at)
        return when {
            "rcon" in map -> {
                map.only(at, "rcon", "expect")
                Check.Rcon(map.string("rcon")!!, map["expect"]?.let { parseExpect(it.asMap("$at.expect"), "$at.expect") } ?: Expect())
            }
            "block" in map -> {
                map.only(at, "block", "at", "from", "to")
                fun corner(k: String) = map[k]?.asList("$at.$k")?.map {
                    it.toString().toIntOrNull() ?: throw ScenarioException("$at.$k: block coordinates are integers")
                }?.takeIf { it.size == 3 } ?: throw ScenarioException("$at.$k: expected [x, y, z]")
                when {
                    "at" in map -> Check.Rcon("execute if block ${corner("at").joinToString(" ")} ${map.string("block")}", Expect(passed = true))
                    "from" in map && "to" in map -> Check.Blocks(map.string("block")!!, corner("from"), corner("to"))
                    else -> throw ScenarioException("$at: 'block' needs 'at: [x, y, z]' or 'from' and 'to'")
                }
            }
            "event" in map -> {
                map.only(at, "event", "where", "match", "countAtLeast", "countAtMost")
                Check.Event(
                    type = map.string("event")!!,
                    where = map["where"]?.asMap("$at.where")?.mapValues { regex(it.value.toString(), "$at.where.${it.key}") }.orEmpty(),
                    match = map.string("match")?.let { regex(it, "$at.match") },
                    countAtLeast = map.double("countAtLeast", at)?.toInt(),
                    countAtMost = map.double("countAtMost", at)?.toInt(),
                )
            }
            "status" in map -> {
                map.only(at, "status", "equals", "match", "atLeast", "atMost", "within")
                Check.Status(
                    field = map.string("status")!!,
                    equals = map.string("equals"),
                    match = map.string("match")?.let { regex(it, "$at.match") },
                    atLeast = map.double("atLeast", at),
                    atMost = map.double("atMost", at),
                    within = map["within"]?.asMap("$at.within")?.let { box ->
                        box.only("$at.within", "min", "max")
                        fun corner(k: String) = box[k]?.asList("$at.within.$k")?.map {
                            it.toString().toDoubleOrNull() ?: throw ScenarioException("$at.within.$k: not a number")
                        }?.takeIf { it.size == 3 } ?: throw ScenarioException("$at.within.$k: expected [x, y, z]")
                        Check.Box(corner("min"), corner("max"))
                    },
                )
            }
            "log" in map -> {
                map.only(at, "log", "countAtLeast")
                Check.Log(regex(map.string("log")!!, "$at.log"), map.double("countAtLeast", at)?.toInt() ?: 1)
            }
            else -> throw ScenarioException("$at: a check needs one of rcon, block, event, status, log")
        }
    }

    fun parseExpect(map: Map<String, Any?>, at: String): Expect {
        map.only(at, "match", "notMatch", "passed", "count", "countAtLeast", "countAtMost")
        return Expect(
            match = map.string("match")?.let { regex(it, "$at.match") },
            notMatch = map.string("notMatch")?.let { regex(it, "$at.notMatch") },
            passed = map.string("passed")?.let { it.toBooleanStrictOrNull() ?: throw ScenarioException("$at.passed: true or false") },
            count = map.double("count", at),
            countAtLeast = map.double("countAtLeast", at),
            countAtMost = map.double("countAtMost", at),
        )
    }

    private fun regex(pattern: String, at: String): Rx = try {
        Rx(pattern)
    } catch (e: Exception) {
        throw ScenarioException("$at: bad regex: ${e.message}")
    }
}

sealed interface Verdict {
    val detail: String
    data class Pass(override val detail: String) : Verdict
    data class Fail(override val detail: String) : Verdict
}

// failure checks first, null verdict means keep waiting
fun judge(success: List<Check>, failure: List<Check>, ctx: JudgeContext): Pair<Verdict?, List<Pair<Check, CheckResult>>> {
    val results = mutableListOf<Pair<Check, CheckResult>>()
    for (check in failure) {
        val r = safely(check, ctx)
        results += check to r
        if (r.ok) return Verdict.Fail("${check.label}: ${r.detail}") to results
    }
    var allOk = true
    for (check in success) {
        val r = safely(check, ctx)
        results += check to r
        if (!r.ok) {
            allOk = false
            break
        }
    }
    return (if (allOk) Verdict.Pass(success.joinToString("; ") { it.label }) else null) to results
}

private fun safely(check: Check, ctx: JudgeContext): CheckResult = try {
    check.evaluate(ctx)
} catch (e: Exception) {
    CheckResult(false, "error: ${e.message}")
}

internal fun String.withBot(bot: String) = replace("{bot}", bot)

// {bot} gets expanded at match time, compiled in init so bad patterns fail at parse time
class Rx(val source: String) {
    init { regex("bot") }
    fun regex(bot: String): Regex = Regex(source.replace("{bot}", Regex.escape(bot)))
    override fun equals(other: Any?) = other is Rx && other.source == source
    override fun hashCode() = source.hashCode()
    override fun toString() = "/$source/"
}

internal fun fmt(n: Double): String = if (n == Math.floor(n) && !n.isInfinite()) n.toLong().toString() else n.toString()
