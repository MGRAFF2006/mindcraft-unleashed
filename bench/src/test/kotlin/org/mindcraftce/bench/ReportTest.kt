package org.mindcraftce.bench

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class ReportTest {
    private fun attempt(id: String, rep: Int, outcome: String, timeMs: Long, cost: Double, deaths: Int = 0) = AttemptResult(
        scenario = id, title = "$id title", rep = rep, outcome = outcome, detail = "d|$rep", timeMs = timeMs,
        costUsd = cost, tokens = (cost * 1e6).toLong(), metrics = Metrics(deaths = List(deaths) { "Zombie" }),
    )

    private val attempts = listOf(
        attempt("iron", 1, "pass", 300_000, 0.10),
        attempt("iron", 2, "timeout", 900_000, 0.30, deaths = 1),
        attempt("iron", 3, "pass", 100_000, 0.20),
        attempt("sign", 1, "fail", 20_000, 0.01),
        attempt("sign", 2, "skipped", 0, 0.0),
    )

    @Test
    fun summarizeUsesPassingTimesAndIgnoresSkipped() {
        val (iron, sign) = Report.summarize(attempts)
        assertEquals(3, iron.runs)
        assertEquals(2, iron.passes)
        assertEquals(2.0 / 3, iron.passRate, 1e-9)
        assertEquals(200_000L, iron.medianTimeMs)
        assertEquals(0.20, iron.medianCostUsd, 1e-9)
        assertEquals(1, iron.deaths)
        assertEquals(mapOf("pass" to 2, "timeout" to 1), iron.outcomes)
        assertEquals(1, sign.runs)
        assertNull(sign.medianTimeMs)
        assertEquals(mapOf("fail" to 1, "skipped" to 1), sign.outcomes)
    }

    private fun results() = RunResults(
        runId = "r2", target = "smoke", mc = "26.3", client = "prism", model = "m", startedAt = "t0", finishedAt = "t1",
        totalCostUsd = 0.61, totalTokens = 610_000, scenarios = Report.summarize(attempts), attempts = attempts,
    )

    @Test
    fun markdownRendersScenarioRowsAndEscapesDetails() {
        val md = Report.markdown(results(), null)
        assertTrue(md.contains("| iron | 2/3 | 3m20s | 200.0k | \$0.2000 | 1 | pass x2 timeout x1 |"), md)
        assertTrue(md.contains("| sign | 0/1 | - | 10.0k | \$0.0100 | 0 | fail x1 skipped x1 |"), md)
        assertTrue(md.contains("d\\|1"), md)
        assertTrue(md.contains("Total: \$0.6100, 610.0k tokens"), md)
    }

    @Test
    fun baselineDiffAndSerializationRoundTrip() {
        val before = Baseline("smoke", "26.3", "m", "r1", "t", mapOf(
            "iron" to BaselineEntry(passRate = 1.0, medianTimeMs = 100_000, medianCostUsd = 0.10),
        ))
        val md = Report.markdown(results(), before)
        assertTrue(md.contains("| pass -33 pp, cost +100%, time +100% |"), md)
        assertTrue(md.contains("| new |"), md)
        val accepted = Report.baselineOf(results(), "smoke", "now")
        val decoded = BenchJson.decodeFromString(Baseline.serializer(), BenchJson.encodeToString(Baseline.serializer(), accepted))
        assertEquals(accepted, decoded)
        assertEquals(BaselineEntry(0.0, null, 0.01), decoded.scenarios["sign"])
    }

    @Test
    fun formatsIndependentOfLocale() = listOf("en-US", "de-DE", "tr-TR", "ar-SA").forEach { tag ->
        val saved = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag(tag))
        try {
            assertEquals("45s", Report.duration(45_400))
            assertEquals("15m00s", Report.duration(900_000))
            assertEquals("1.25M", Report.tokens(1_250_000))
            assertEquals("999", Report.tokens(999))
            assertEquals("\$0.0012", Report.usd(0.00123))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun refuseBaselineOnFailedAttempts() {
        assertTrue(Report.refuseBaseline(results(), acceptFailures = false)!!.contains("3 of 5"))
        assertNull(Report.refuseBaseline(results(), acceptFailures = true))
        val clean = results().copy(attempts = attempts.filter { it.outcome == "pass" })
        assertNull(Report.refuseBaseline(clean, acceptFailures = false))
    }

    @Test
    fun loopTableShowsCacheHitsAndPercentiles() {
        fun event(type: String, vararg data: Pair<String, String>) = BotEvent(1, 0, type, mapOf(*data))
        val events = listOf(
            event("llm_response", "prompt_tokens" to "4000", "cached_tokens" to "3000", "cache_write_tokens" to "1000", "latency_ms" to "1000", "cost_usd" to "0.001"),
            event("llm_response", "prompt_tokens" to "4000", "cached_tokens" to "4000", "latency_ms" to "3000", "cost_usd" to "0.001"),
            event("brain_turn_end", "llm_calls" to "2", "latencies_ms" to "500,700", "prompt_tokens" to "6000", "cached_tokens" to "6000", "cost_usd" to "0.002"),
            event("brain_gated", "brain_call" to "false"),
        )
        val m = Metrics.of(events, 0)
        val one = attempt("iron", 1, "pass", 1_000, 0.004).copy(metrics = m)
        val md = Report.markdown(results().copy(attempts = listOf(one), scenarios = Report.summarize(listOf(one))), null)
        assertTrue(md.contains("| Task | 2 | 2.0 | 4.0k | 87.5% | 1.0k | 1000ms | 3000ms | \$0.0020 |"), md)
        assertTrue(md.contains("| Brain | 2 | 2.0 | 3.0k | 100.0% | 0 | 500ms | 700ms | \$0.0020 |"), md)
        assertTrue(md.contains("Cost per passed attempt: \$0.0040, routine Brain wakes passed by the decision gate: 1"), md)
    }

    @Test
    fun multipleModelsGetSeparateTables() {
        val both = attempts.map { it.copy(model = "a") } + attempts.take(2).map { it.copy(model = "b") }
        val r = results().copy(model = "a, b", scenarios = Report.summarize(both), attempts = both)
        assertEquals(listOf("a" to "iron", "a" to "sign", "b" to "iron"), r.scenarios.map { it.model to it.id })
        val md = Report.markdown(r, null)
        assertTrue(md.contains("## Model `a`: 2/4 passed"), md)
        assertTrue(md.contains("## Model `b`: 1/2 passed"), md)
        assertTrue(md.contains("| iron | b | 2 | timeout |"), md)
    }
}
