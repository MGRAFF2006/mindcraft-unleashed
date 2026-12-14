package org.mindcraftce.bench

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChecksTest {
    private class FakeContext(
        val outputs: Map<String, String> = emptyMap(),
        val evs: List<BotEvent> = emptyList(),
        val stat: JsonObject? = null,
        val log: String = "",
    ) : JudgeContext {
        val sent = mutableListOf<String>()
        override val bot = "Bot.1"
        override fun rcon(command: String) = outputs[command].also { sent += command } ?: "Unknown or incomplete command"
        override fun events() = evs
        override fun status() = stat
        override fun serverLog() = log
    }

    private fun ev(type: String, vararg data: Pair<String, String>) = BotEvent(0, 0, type, mapOf(*data))
    private fun parse(yaml: String): Check = Scenarios.parse("success:\n  - $yaml").success[0]

    @Test
    fun rconChecksSubstituteBot() {
        val ctx = FakeContext(mapOf("clear Bot.1 minecraft:iron_ingot 0" to "Found 2 matching item(s) on player Bot.1"))
        val c = parse("{ rcon: \"clear {bot} minecraft:iron_ingot 0\", expect: { countAtLeast: 3 } }")
        val r = c.evaluate(ctx)
        assertFalse(r.ok)
        assertTrue(r.detail.startsWith("count 2 < 3"), r.detail)
        assertEquals(listOf("clear Bot.1 minecraft:iron_ingot 0"), ctx.sent)
        assertTrue(parse("{ rcon: \"clear {bot} minecraft:iron_ingot 0\", expect: { countAtLeast: 2, match: \"on player {bot}$\" } }").evaluate(ctx).ok)
    }

    @Test
    fun expectMatching() {
        assertTrue(Expect(passed = true).test("Test passed. Count: 1").ok)
        assertFalse(Expect(passed = true).test("Test failed").ok)
        assertFalse(Expect(passed = false).test("There are 1 of a max").ok)
        assertTrue(Expect(count = 0.0).test("No items were found on player X").ok)
        assertFalse(Expect(countAtMost = 0.0).test("Found 1 matching item on player X").ok)
        assertFalse(Expect(countAtLeast = 1.0).test("Can't get value of x for Steve; none is set").ok)
        assertTrue(Expect(notMatch = Rx("Unknown")).test("Test passed").ok)
        assertTrue(Expect(match = Rx("online: .*{bot}")).test("players online: Bot.1", "Bot.1").ok)
        assertFalse(Expect(match = Rx("online: .*{bot}")).test("players online: BotX1", "Bot.1").ok)
    }

    @Test
    fun eventCheckCounts() {
        val ctx = FakeContext(evs = listOf(
            ev("tool_call", "tool_name" to "newAction"),
            ev("tool_call", "tool_name" to "newActionHelper"),
            ev("death", "cause" to "Zombie"),
            ev("error", "message" to "Task LLM request failed: 500"),
            ev("error", "message" to "Brain LLM request failed: 429"),
        ))
        assertTrue(parse("{ event: tool_call, where: { tool_name: \"^newAction$\" } }").evaluate(ctx).ok)
        assertFalse(parse("{ event: tool_call, where: { tool_name: \"^newAction$\" }, countAtLeast: 2 }").evaluate(ctx).ok)
        assertTrue(parse("{ event: death }").evaluate(ctx).ok)
        assertFalse(parse("{ event: death, countAtLeast: 2 }").evaluate(ctx).ok)
        assertTrue(parse("{ event: error, match: \"LLM request failed\", countAtLeast: 2 }").evaluate(ctx).ok)
        assertFalse(parse("{ event: chat_sent }").evaluate(ctx).ok)
        assertTrue(parse("{ event: chat_sent, countAtMost: 0 }").evaluate(ctx).ok)
    }

    @Test
    fun statusChecks() {
        val status = BenchJson.parseToJsonElement("""{"health": 18.5, "connected": true, "position": {"x": 1.5, "y": -60.0, "z": 3.2}, "dimension": "overworld"}""").jsonObject
        val ctx = FakeContext(stat = status)
        assertTrue(parse("{ status: health, atLeast: 10 }").evaluate(ctx).ok)
        assertFalse(parse("{ status: health, atMost: 10 }").evaluate(ctx).ok)
        assertTrue(parse("{ status: connected, equals: \"true\" }").evaluate(ctx).ok)
        assertTrue(parse("{ status: dimension, match: \"^over\" }").evaluate(ctx).ok)
        assertTrue(parse("{ status: position, within: { min: [0, -61, 0], max: [5, -59, 5] } }").evaluate(ctx).ok)
        assertFalse(parse("{ status: position, within: { min: [2, -61, 0], max: [5, -59, 5] } }").evaluate(ctx).ok)
        assertFalse(parse("{ status: food, atLeast: 1 }").evaluate(ctx).ok)
        assertFalse(parse("{ status: health, atLeast: 1 }").evaluate(FakeContext()).ok)
    }

    @Test
    fun logChecksQuoteBotName() {
        val ctx = FakeContext(log = "[12:00:01] [Server thread/INFO]: [Not Secure] <Bot.1> The password is PURPLE-42\n")
        assertTrue(parse("{ log: \"(?i)<{bot}> .*purple.?42\" }").evaluate(ctx).ok)
        assertFalse(parse("{ log: \"<{bot}> .*purple\" }").evaluate(ctx).ok)
        assertFalse(parse("{ log: \"PURPLE\", countAtLeast: 2 }").evaluate(ctx).ok)
        assertFalse(parse("{ log: \"<{bot}>\" }").evaluate(FakeContext(log = "<BotX1> hi")).ok)
    }

    @Test
    fun judgeEvaluatesFailuresFirst() {
        val success = listOf(Check.Event("chat_sent"), Check.Event("tool_call"))
        val failure = listOf(Check.Event("death"))
        assertNull(judge(success, failure, FakeContext(evs = listOf(ev("chat_sent")))).first)
        assertTrue(judge(success, failure, FakeContext(evs = listOf(ev("chat_sent"), ev("tool_call")))).first is Verdict.Pass)
        val failed = judge(success, failure, FakeContext(evs = listOf(ev("chat_sent"), ev("tool_call"), ev("death")))).first
        assertTrue(failed is Verdict.Fail && failed.detail.startsWith("event death"), failed.toString())
    }

    @Test
    fun throwingCheckDoesNotHold() {
        val ctx = object : JudgeContext {
            override val bot = "b"
            override fun rcon(command: String): String = throw RconException("closed")
            override fun events() = emptyList<BotEvent>()
            override fun status() = null
            override fun serverLog() = ""
        }
        val (verdict, results) = judge(listOf(Check.Rcon("list", Expect())), emptyList(), ctx)
        assertNull(verdict)
        assertEquals("error: closed", results.single().second.detail)
    }

    @Test
    fun blockRegionChecksEachBlock() {
        val c = parse("{ block: minecraft:stone, from: [0, -60, 0], to: [1, -60, 0] }")
        val placed = FakeContext(mapOf(
            "execute if block 0 -60 0 minecraft:stone" to "Test passed",
            "execute if block 1 -60 0 minecraft:stone" to "Test failed",
        ))
        val r = c.evaluate(placed)
        assertFalse(r.ok)
        assertEquals("1/2 placed, first missing at [1, -60, 0]", r.detail)
        val done = FakeContext(mapOf(
            "execute if block 0 -60 0 minecraft:stone" to "Test passed",
            "execute if block 1 -60 0 minecraft:stone" to "Test passed",
        ))
        assertEquals(CheckResult(true, "2/2 placed"), c.evaluate(done))
    }
}
