package org.mindcraftce.bench

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path

class ClientSideTest {
    @Test
    fun configPatchOnlyModifiesRunFields() {
        val original = BenchJson.parseToJsonElement("""
            {"server": {"address": "play.example.org", "port": 25565, "reconnectDelaySeconds": 5},
             "llm": {"provider": "openrouter", "model": "a/b", "apiKey": "sk-secret"},
             "taskLlm": null,
             "rpLlm": {"model": "c/d", "apiKey": "env:RP"},
             "api": {"enabled": false, "port": 8081, "authKey": "user-key"},
             "behavior": {"greetOnJoin": true, "rpAgent": true}}
        """).jsonObject
        val c = ConfigPatch.apply(original, 25570, 9001, "tok", "x/y", mapOf("behavior.rpAgent" to "false", "vision.maxDistance" to "32"))
        fun at(path: String) = path.split('.').fold<String, Any?>(c) { o, k -> (o as JsonObject)[k] }
        assertEquals(JsonPrimitive("127.0.0.1"), at("server.address"))
        assertEquals(JsonPrimitive(25570), at("server.port"))
        assertEquals(JsonPrimitive(5), at("server.reconnectDelaySeconds"))
        assertEquals(JsonPrimitive(true), at("server.autoConnect"))
        assertEquals(JsonPrimitive(false), at("server.persistAgentState"))
        val overridden = ConfigPatch.apply(original, 25565, 9001, "tok", null, mapOf("server.persistAgentState" to "true"))
        assertEquals(JsonPrimitive(false), overridden["server"]!!.jsonObject["persistAgentState"])
        assertEquals(JsonPrimitive("x/y"), at("llm.model"))
        assertEquals(JsonPrimitive("sk-secret"), at("llm.apiKey"))
        assertEquals(JsonNull, at("taskLlm"))
        assertEquals(JsonPrimitive("x/y"), at("rpLlm.model"))
        assertEquals(JsonPrimitive("env:RP"), at("rpLlm.apiKey"))
        assertEquals(JsonPrimitive(true), at("api.enabled"))
        assertEquals(JsonPrimitive(9001), at("api.port"))
        assertEquals(JsonPrimitive("tok"), at("api.authKey"))
        assertEquals(JsonPrimitive(false), at("behavior.greetOnJoin"))
        assertEquals(JsonPrimitive(false), at("behavior.rpAgent"))
        assertEquals(JsonPrimitive(32L), at("vision.maxDistance"))
        val keep = ConfigPatch.apply(original, 25570, 9001, "tok", null, emptyMap())
        assertEquals(JsonPrimitive("a/b"), (keep["llm"] as JsonObject)["model"])
    }

    @Test
    fun sseFramesDecodeEvents() {
        val p = SseParser()
        val lines = listOf(
            ": keepalive", "",
            "id: 3", "event: brain",
            """data: {"id":3,"timestamp":1700,"type":"tool_call","data":{"tool_name":"mine","arguments":"{}"}}""", "",
            "data: not json", "",
        )
        val events = lines.mapNotNull(p::feed)
        assertEquals(listOf(BotEvent(3, 1700, "tool_call", mapOf("tool_name" to "mine", "arguments" to "{}"))), events)
    }

    @Test
    fun metricsTallyUsageToolsAndDeaths() {
        val e = listOf(
            BotEvent(1, 1_000, "llm_response", mapOf("prompt_tokens" to "1000", "completion_tokens" to "50", "cached_tokens" to "800", "cost_usd" to "0.001")),
            BotEvent(2, 2_000, "tool_call", mapOf("tool_name" to "mine")),
            BotEvent(3, 2_500, "tool_result", mapOf("tool_name" to "mine", "result" to "Failed: no pickaxe")),
            BotEvent(4, 3_000, "brain_turn_end", mapOf("llm_calls" to "2", "prompt_tokens" to "5000", "completion_tokens" to "20", "cost_usd" to "0.002")),
            BotEvent(5, 3_100, "brain_turn_start", mapOf("reason" to "checkin")),
            BotEvent(6, 3_200, "rp_transform", mapOf("prompt_tokens" to "300", "completion_tokens" to "30")),
            BotEvent(7, 3_300, "decision", mapOf("cost_usd" to "0.0001")),
            BotEvent(8, 3_400, "death", mapOf("cause" to "Zombie")),
            BotEvent(9, 3_500, "tool_call", mapOf("tool_name" to "taskBlocked")),
            BotEvent(10, 3_600, "brain_tool_call", mapOf("tool_name" to "say")),
            BotEvent(11, 3_700, "chat_sent", mapOf("message" to "hi")),
        )
        val m = Metrics.of(e, startMs = 1_500)
        assertEquals(Usage(1, 1000, 50, 800, 0.001), m.task)
        assertEquals(Usage(2, 5000, 20, 0, 0.002), m.brain)
        assertEquals(Usage(1, 300, 30, 0, 0.0, unpricedCalls = 1), m.rp)
        assertEquals(6400L, m.total.tokens)
        assertEquals(0.0031, m.total.costUsd, 1e-12)
        assertEquals(mapOf("mine" to 1, "say" to 1, "taskBlocked" to 1), m.toolCalls)
        assertEquals(mapOf("mine" to 1), m.toolErrors)
        assertEquals(1, m.taskBlocked)
        assertEquals(mapOf("checkin" to 1), m.brainWakes)
        assertEquals(listOf("Zombie"), m.deaths)
        assertEquals(2, m.chatSent)
        assertEquals(500L, m.timeToFirstToolMs)
    }

    @Test
    fun typedToolResultsCountByStatusAndCode() {
        val e = listOf(
            BotEvent(1, 1_000, "tool_result", mapOf("tool_name" to "mine", "result" to "No reachable iron_ore nearby", "status" to "failed", "code" to "not_found")),
            BotEvent(2, 1_100, "tool_result", mapOf("tool_name" to "mine", "result" to "Cannot mine iron_ore", "status" to "failed", "code" to "missing_tool")),
            BotEvent(3, 1_200, "tool_result", mapOf("tool_name" to "obtain", "result" to "obtain x: INCOMPLETE", "status" to "blocked", "code" to "incomplete")),
            BotEvent(4, 1_300, "tool_result", mapOf("tool_name" to "goToBlock", "result" to "Could not find path", "status" to "ok", "code" to "")),
            BotEvent(5, 1_400, "tool_result", mapOf("tool_name" to "mine", "result" to "Mining cancelled (nothing so far)", "status" to "cancelled", "code" to "cancelled")),
            BotEvent(6, 1_500, "action_error", mapOf("action_name" to "smelt", "error" to "Action 'smelt' timed out")),
            BotEvent(7, 1_600, "tool_result", mapOf("tool_name" to "smelt", "result" to "Action 'smelt' timed out", "status" to "failed", "code" to "action_timeout")),
            BotEvent(8, 1_700, "tool_result", mapOf("tool_name" to "craft", "result" to "Failed to craft 'x'")),
        )
        val m = Metrics.of(e, startMs = 0)
        assertEquals(mapOf("craft" to 1, "mine" to 2, "obtain" to 1, "smelt" to 1), m.toolErrors)
        assertEquals(mapOf("mine: missing_tool" to 1, "mine: not_found" to 1, "obtain: incomplete" to 1), m.toolErrorCodes)
        val attempt = AttemptResult(scenario = "s", title = "s", rep = 1, outcome = "fail", detail = "", timeMs = 0, metrics = m)
        val report = Report.markdown(RunResults(runId = "r", target = "smoke", mc = "26.3", client = "prism", model = "m", startedAt = "t",
            totalCostUsd = 0.0, totalTokens = 0, scenarios = emptyList(), attempts = listOf(attempt)), null)
        assertTrue("| mine: not_found | 1 | 1 |" in report, report)
    }

    @Test
    fun cliParsing() {
        val o = Cli.parse(listOf("run", "smoke", "--mc", "26.2", "--model", "a/b", "--repeat", "2", "--accept", "--accept-eula", "--budget-usd", "0.5", "--only", "sleep, combat-zombie"))
        assertEquals(Options(target = "smoke", mc = "26.2", models = listOf("a/b"), repeat = 2, accept = true, acceptEula = true, budgetUsd = 0.5,
            only = setOf("sleep", "combat-zombie")), o)
        assertEquals(listOf("a/b", "c/d"), Cli.parse(listOf("smoke", "--model", "a/b, c/d,a/b")).models)
        val ci = Cli.parse(listOf("smoke", "--client", "headlessmc", "--parallel", "3", "--loader", "neoforge", "--restart-client", "--record-llm"))
        assertEquals(3, ci.parallel)
        assertEquals("neoforge", ci.loader)
        assertTrue(ci.restartClient && ci.recordLlm)
        assertEquals(Path.of("t.jsonl"), Cli.parse(listOf("smoke", "--fake-llm", "t.jsonl")).fakeLlm)
        assertTrue(Cli.parse(listOf("smoke", "--accept", "--accept-failures")).acceptFailures)
        assertEquals(Path.of("m"), Cli.parse(listOf("modded", "--client", "headlessmc", "--loader", "neoforge", "--mods", "m")).mods)
        assertThrows<UsageException> { Cli.parse(listOf("modded", "--client", "headlessmc", "--mods", "m")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--parallel", "2")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--loader", "forge")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--accept", "--model", "a,b")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--accept-failures")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--fake-llm", "t.jsonl", "--record-llm")) }
        assertEquals("smoke", Cli.parse(listOf("smoke")).target)
        assertEquals(Path.of("x.yaml").toString(), Cli.parse(listOf("x.yaml", "--client", "headlessmc")).target)
        assertEquals("list", Cli.parse(listOf("list")).command)
        assertNull(Cli.parse(listOf("smoke")).budgetUsd)
        assertThrows<UsageException> { Cli.parse(listOf("run")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--client", "steam")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--repeat", "0")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "--frobnicate")) }
        assertThrows<UsageException> { Cli.parse(listOf("smoke", "core")) }
        assertTrue(Cli.usage.contains("--accept-eula"))
    }

    @Test
    fun headlessMcLaunchSpec() {
        assertEquals(listOf("hmc", "launch", "--headless", "--offline", "neoforge", "26.2"), HeadlessMcClient.launchCommand("hmc", "neoforge", "26.2"))
        val env = HeadlessMcClient.environment(Path.of("/run/client-2"), Path.of("/cache"), "bot2")
        assertEquals("/run/client-2", env["HMC_FILES_GAME"])
        assertEquals("bot2", env["HMC_OFFLINE_USERNAME"])
        assertEquals(listOf(":neoforge:copyToMods", "-Pmc=26.2", "-PneoModsDir=/m"), Gradle.deployArgs("neoforge", "26.2", Path.of("/m")))
        assertEquals(listOf(":fabric:copyToMods", "-Pmc=26.3", "-PmodsDir=/m"), Gradle.deployArgs("fabric", "26.3", Path.of("/m")))
        val client = HeadlessMcClient(2, "26.3", "fabric", Path.of("/run"), Path.of("/pack"), null, "openrouter", "KEY", null) {}
        assertEquals(Path.of("/run/client-2"), client.gameDir)
        val config = client.config(25566, mapOf("llm.provider" to "replay", "llm.replay" to "/t.jsonl"))
        val llm = config["llm"] as JsonObject
        assertEquals(JsonPrimitive("env:KEY"), llm["apiKey"])
        assertEquals(JsonPrimitive("replay"), llm["provider"])
        assertEquals(JsonPrimitive(25566), (config["server"] as JsonObject)["port"])
    }

    @Test
    fun sessionTotalsDelta() {
        val before = BenchJson.parseToJsonElement("""{"file":"s.log","totals":{"task":{"calls":3,"cost_usd":0.001,"latency_p50_ms":800},"cost_usd":0.002,"task_turns":2}}""").jsonObject
        val after = BenchJson.parseToJsonElement("""{"file":"s.log","totals":{"task":{"calls":5,"cost_usd":0.004,"latency_p50_ms":900},"cost_usd":0.005,"task_turns":4,"brain_wakes":1}}""").jsonObject
        val d = SessionTotals.delta(after, before)!!
        val totals = d["totals"] as JsonObject
        assertEquals(JsonPrimitive("s.log"), d["file"])
        assertEquals(JsonPrimitive(2L), (totals["task"] as JsonObject)["calls"])
        assertEquals(0.003, (totals["task"] as JsonObject)["cost_usd"].toString().toDouble(), 1e-12)
        assertEquals(null, (totals["task"] as JsonObject)["latency_p50_ms"])
        assertEquals(JsonPrimitive(1L), totals["brain_wakes"])
    }
}
