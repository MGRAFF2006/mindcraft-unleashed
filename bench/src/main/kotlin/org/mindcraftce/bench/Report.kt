package org.mindcraftce.bench

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.Locale

@Serializable
data class CheckLine(val kind: String, val check: String, val ok: Boolean, val detail: String)

@Serializable
data class AttemptResult(
    val scenario: String,
    val title: String,
    val rep: Int,
    val outcome: String,
    val detail: String,
    val timeMs: Long,
    val setupMs: Long = 0,
    val costUsd: Double = 0.0,
    val tokens: Long = 0,
    val metrics: Metrics = Metrics(),
    val sessionTotals: JsonObject? = null,
    val checks: List<CheckLine> = emptyList(),
    val dir: String = "",
    val model: String = "",
)

@Serializable
data class ScenarioSummary(
    val id: String,
    val model: String = "",
    val title: String,
    val runs: Int,
    val passes: Int,
    val passRate: Double,
    val medianTimeMs: Long?,
    val medianCostUsd: Double,
    val medianTokens: Long,
    val deaths: Int,
    val outcomes: Map<String, Int>,
)

@Serializable
data class RunResults(
    val runId: String,
    val target: String,
    val mc: String,
    val client: String,
    val model: String,
    val startedAt: String,
    val finishedAt: String? = null,
    val totalCostUsd: Double,
    val totalTokens: Long,
    val scenarios: List<ScenarioSummary>,
    val attempts: List<AttemptResult>,
    val loader: String = "fabric",
)

@Serializable
data class BaselineEntry(val passRate: Double, val medianTimeMs: Long?, val medianCostUsd: Double)

@Serializable
data class Baseline(val suite: String, val mc: String, val model: String, val runId: String, val acceptedAt: String, val scenarios: Map<String, BaselineEntry>)

object Report {
    fun summarize(attempts: List<AttemptResult>): List<ScenarioSummary> =
        attempts.groupBy { it.model to it.scenario }.map { (key, runs) ->
            val (model, id) = key
            val counted = runs.filter { it.outcome != "skipped" }
            val passes = counted.count { it.outcome == "pass" }
            ScenarioSummary(
                id = id,
                model = model,
                title = runs.first().title,
                runs = counted.size,
                passes = passes,
                passRate = if (counted.isEmpty()) 0.0 else passes.toDouble() / counted.size,
                medianTimeMs = counted.filter { it.outcome == "pass" }.map { it.timeMs }.medianOrNull(),
                medianCostUsd = counted.map { it.costUsd }.median(),
                medianTokens = counted.map { it.tokens }.medianOrNull() ?: 0,
                deaths = counted.sumOf { it.metrics.deaths.size },
                outcomes = runs.groupingBy { it.outcome }.eachCount().toSortedMap(),
            )
        }

    fun baselineOf(results: RunResults, suite: String, now: String) = Baseline(
        suite = suite, mc = results.mc, model = results.model, runId = results.runId, acceptedAt = now,
        scenarios = results.scenarios.associate { it.id to BaselineEntry(it.passRate, it.medianTimeMs, it.medianCostUsd) },
    )

    fun refuseBaseline(results: RunResults, acceptFailures: Boolean): String? {
        val notPassed = results.attempts.count { it.outcome != "pass" }
        if (notPassed == 0 || acceptFailures) return null
        return "$notPassed of ${results.attempts.size} attempt(s) did not pass; pass --accept-failures to record them as the baseline"
    }

    fun markdown(results: RunResults, baseline: Baseline?): String = buildString {
        appendLine("# Bench run ${results.runId}")
        appendLine()
        appendLine("- Target: `${results.target}`, Minecraft ${results.mc}, client `${results.client}`, model `${results.model}`")
        appendLine("- Started ${results.startedAt}" + (results.finishedAt?.let { ", finished $it" } ?: " (in progress)"))
        appendLine("- Total: ${usd(results.totalCostUsd)}, ${tokens(results.totalTokens)} tokens")
        baseline?.let { appendLine("- Baseline: run ${it.runId} (${it.model}, accepted ${it.acceptedAt})") }
        val byModel = results.scenarios.groupBy { it.model }
        for ((model, summaries) in byModel) {
            appendLine()
            if (byModel.size > 1) {
                val passes = summaries.sumOf { it.passes }
                val runs = summaries.sumOf { it.runs }
                val cost = results.attempts.filter { it.model == model }.sumOf { it.costUsd }
                appendLine("## Model `$model`: $passes/$runs passed, ${usd(cost)}")
                appendLine()
            }
            scenarioTable(summaries, baseline)
        }
        loopTable(results.attempts.filter { it.outcome != "skipped" })
        toolErrorTable(results.attempts)
        appendLine()
        appendLine("## Attempts")
        appendLine()
        val multi = byModel.size > 1
        appendLine("| Scenario |" + (if (multi) " Model |" else "") + " # | Outcome | Time | Cost | Tools | Deaths | Detail |")
        appendLine("|---|" + (if (multi) "---|" else "") + "---|---|---|---|---|---|---|")
        for (a in results.attempts) {
            val tools = a.metrics.toolCalls.values.sum()
            appendLine((listOf(a.scenario) + listOfNotNull(a.model.takeIf { multi }) + listOf(
                a.rep.toString(), a.outcome, duration(a.timeMs), usd(a.costUsd), tools.toString(),
                a.metrics.deaths.size.toString(), a.detail.replace("|", "\\|").replace("\n", " ").take(160),
            )).joinToString(" | ", "| ", " |"))
        }
    }

    private fun StringBuilder.toolErrorTable(attempts: List<AttemptResult>) {
        val byCode = attempts.flatMap { it.metrics.toolErrorCodes.entries }
            .groupingBy { it.key }.fold(0) { sum, e -> sum + e.value }
        if (byCode.isEmpty()) return
        appendLine()
        appendLine("## Tool errors by code")
        appendLine()
        appendLine("| Tool: code | Count | Attempts |")
        appendLine("|---|---|---|")
        for ((key, count) in byCode.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })) {
            appendLine("| $key | $count | ${attempts.count { key in it.metrics.toolErrorCodes }} |")
        }
    }

    private fun StringBuilder.loopTable(attempts: List<AttemptResult>) {
        if (attempts.isEmpty()) return
        val passes = attempts.count { it.outcome == "pass" }
        val cost = attempts.sumOf { it.costUsd }
        appendLine()
        appendLine("## LLM calls by loop")
        appendLine()
        appendLine("Cost per passed attempt: " + (if (passes > 0) usd(cost / passes) else "-") +
            ", routine Brain wakes passed by the decision gate: ${attempts.sumOf { it.metrics.gatedWakes }}")
        appendLine()
        appendLine("| Loop | Calls | Calls/attempt | Input/call | Cache hit | Cache writes | p50 | p95 | Cost |")
        appendLine("|---|---|---|---|---|---|---|---|---|")
        val loops = listOf<Pair<String, (Metrics) -> Usage>>(
            "Task" to { it.task }, "Brain" to { it.brain }, "Summary" to { it.summary }, "RP" to { it.rp }, "Decisions" to { it.decisions },
        )
        for ((name, of) in loops) {
            val u = attempts.map { of(it.metrics) }.fold(Usage(), Usage::plus)
            if (u.calls == 0) continue
            appendLine(listOf(
                name, u.calls.toString(), "%.1f".format(Locale.ROOT, u.calls.toDouble() / attempts.size),
                if (u.promptTokens > 0) tokens(u.promptTokens / u.calls) else "-",
                u.cacheHitPct?.let { "%.1f%%".format(Locale.ROOT, it) } ?: "-",
                if (u.promptTokens > 0) tokens(u.cacheWriteTokens) else "-",
                u.latencyPercentile(50)?.let { "${it}ms" } ?: "-", u.latencyPercentile(95)?.let { "${it}ms" } ?: "-",
                usd(u.costUsd),
            ).joinToString(" | ", "| ", " |"))
        }
    }

    private fun StringBuilder.scenarioTable(summaries: List<ScenarioSummary>, baseline: Baseline?) {
        appendLine("| Scenario | Pass | Median time | Median tokens | Median cost | Deaths | Outcomes |" + if (baseline != null) " vs baseline |" else "")
        appendLine("|---|---|---|---|---|---|---|" + if (baseline != null) "---|" else "")
        for (s in summaries) {
            val row = listOf(
                s.id,
                "${s.passes}/${s.runs}",
                s.medianTimeMs?.let(::duration) ?: "-",
                tokens(s.medianTokens),
                usd(s.medianCostUsd),
                s.deaths.toString(),
                s.outcomes.entries.joinToString(" ") { "${it.key} x${it.value}" },
            ) + listOfNotNull(baseline?.let { diff(s, it.scenarios[s.id]) })
            appendLine(row.joinToString(" | ", "| ", " |"))
        }
    }

    private fun diff(s: ScenarioSummary, b: BaselineEntry?): String {
        if (b == null) return "new"
        val pass = ((s.passRate - b.passRate) * 100).toInt()
        val parts = mutableListOf(if (pass == 0) "pass =" else "pass ${if (pass > 0) "+" else ""}$pass pp")
        if (b.medianCostUsd > 0) parts += "cost ${pct(s.medianCostUsd, b.medianCostUsd)}"
        if (s.medianTimeMs != null && b.medianTimeMs != null && b.medianTimeMs > 0) parts += "time ${pct(s.medianTimeMs.toDouble(), b.medianTimeMs.toDouble())}"
        return parts.joinToString(", ")
    }

    private fun pct(now: Double, before: Double): String {
        val p = ((now - before) / before * 100).toInt()
        return if (p >= 0) "+$p%" else "$p%"
    }

    fun usd(v: Double) = "$" + "%.4f".format(Locale.ROOT, v)
    fun tokens(n: Long) = when {
        n >= 1_000_000 -> "%.2fM".format(Locale.ROOT, n / 1e6)
        n >= 1_000 -> "%.1fk".format(Locale.ROOT, n / 1e3)
        else -> n.toString()
    }
    fun duration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 60) "${s / 60}m${"%02d".format(Locale.ROOT, s % 60)}s" else "${s}s"
    }
}

internal fun List<Long>.medianOrNull(): Long? = if (isEmpty()) null else sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
internal fun List<Double>.median(): Double = if (isEmpty()) 0.0 else sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
