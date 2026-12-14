package org.mindcraftce.mindcraftUnleashed.core.persistence

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage

class LoopUsageTest {
    @Test
    fun callLineShowsCachedTokens() {
        val d = Usage(4481, 70, cachedTokens = 4100, costUsd = 0.00012, latencyMs = 820, timeToFirstTokenMs = 210).eventFields()
        assertEquals("↑4481 (cached 4100) ↓70 \$0.000120 820ms (first token 210ms)", UsageFormat.line(d))
        assertEquals("↑10 (cached 0, wrote 8) ↓2 no price", UsageFormat.line(Usage(10, 2, cacheWriteTokens = 8).eventFields()))
    }

    @Test
    fun summaryReportsCacheHitRate() {
        val loop = LoopUsage()
        for (ms in listOf(100L, 200L, 300L, 400L, 1000L)) {
            loop.record(Usage(1000, 10, cachedTokens = 800, costUsd = 0.001, latencyMs = ms).eventFields())
        }
        assertEquals("5 llm calls ↑5000 (cached 4000, 80.0% hit) ↓50 tokens, \$0.00500, latency p50 300ms p95 1000ms", loop.summary())
        val json = loop.toJson()
        assertEquals(300L, json["latency_p50_ms"]!!.jsonPrimitive.long)
        assertEquals(5L, json["priced_calls"]!!.jsonPrimitive.long)
    }

    @Test
    fun testBrainWakesRecordSeveralCalls() {
        val loop = LoopUsage()
        val wake = (Usage(3000, 40, cachedTokens = 1500, latencyMs = 500) + Usage(3000, 20, latencyMs = 1500)).eventFields() +
            mapOf("latencies_ms" to "500,1500")
        loop.record(wake, calls = 2)
        loop.record(mapOf("prompt_tokens" to "0", "latencies_ms" to ""), calls = 0)
        assertEquals("2 llm calls ↑6000 (cached 1500, 25.0% hit) ↓60 tokens, no price, latency p50 500ms p95 1500ms", loop.summary())
        assertEquals(JsonNull, loop.toJson()["cost_usd"])
    }

    @Test
    fun emptyLoopHasNoHitRate() {
        assertEquals("0 llm calls ↑0 (cached 0) ↓0 tokens, no price", LoopUsage().summary())
    }
}
