package org.mindcraftce.bench

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Path
import java.time.Duration

class ScenarioTest {
    private val full = """
        id: iron
        suite: core
        title: Iron
        mc: [26.1, 26.3]
        world:
          seed: 4242
          type: flat
          difficulty: easy
          gamerules: { advance_time: false, spawn_mobs: false }
          time: day
        setup:
          - clear {bot}
          - rcon: "kick {bot}"
            expect: { match: Kicked }
          - wait: 20s
        task:
          chat: { sender: Alex, message: "Get 3 iron ingots." }
        timeout: 15m
        success:
          - rcon: "clear {bot} minecraft:iron_ingot 0"
            expect: { countAtLeast: 3 }
          - block: minecraft:furnace
            at: [1, -60, 2]
        failure:
          - event: death
            countAtLeast: 2
          - event: error
            match: "LLM request failed"
            countAtLeast: 3
        budget: { usd: 0.25, tokens: 600000 }
        repeat: 3
        config: { "behavior.rpAgent": false }
    """.trimIndent()

    @Test
    fun parsesAllSections() {
        val s = Scenarios.parse(full)
        assertEquals("iron", s.id)
        assertEquals("core", s.suite)
        assertEquals(listOf("26.1", "26.3"), s.mc)
        assertEquals(WorldSpec("4242", "flat", "easy", mapOf("advance_time" to "false", "spawn_mobs" to "false"), "day"), s.world)
        assertEquals("minecraft:flat", s.world.levelType)
        assertEquals(SetupStep.Command("clear {bot}"), s.setup[0])
        assertEquals("kick {bot}", (s.setup[1] as SetupStep.Command).command)
        assertEquals(Rx("Kicked"), (s.setup[1] as SetupStep.Command).expect?.match)
        assertEquals(SetupStep.Wait(Duration.ofSeconds(20)), s.setup[2])
        assertEquals(TaskSpec(listOf(TaskStep.Chat("Alex", "Get 3 iron ingots."))), s.task)
        assertEquals(Duration.ofMinutes(15), s.timeout)
        assertEquals(Check.Rcon("clear {bot} minecraft:iron_ingot 0", Expect(countAtLeast = 3.0)), s.success[0])
        assertEquals(Check.Rcon("execute if block 1 -60 2 minecraft:furnace", Expect(passed = true)), s.success[1])
        assertEquals(Check.Event("death", countAtLeast = 2), s.failure[0])
        assertEquals(Check.Event("error", match = Rx("LLM request failed"), countAtLeast = 3), s.failure[1])
        assertEquals(Budget(0.25, 600_000), s.budget)
        assertEquals(3, s.repeat)
        assertEquals(mapOf("behavior.rpAgent" to "false"), s.config)
    }

    @Test
    fun defaultsAndVersionGroups() {
        val s = Scenarios.parse("success:\n  - log: done\ntask:\n  goal: build a hut\n", defaultId = "hut", defaultSuite = "build")
        assertEquals("hut", s.id)
        assertEquals("build", s.suite)
        assertEquals(WorldSpec(), s.world)
        assertEquals(Duration.ofMinutes(5), s.timeout)
        assertEquals(TaskSpec(listOf(TaskStep.Goal("build a hut"))), s.task)
        assertEquals(1, s.repeat)
        assertTrue(s.appliesTo("26.2"))
        val grouped = Scenarios.parse(full)
        assertTrue(grouped.appliesTo("26.1.2"))
        assertTrue(grouped.appliesTo("26.3"))
        assertFalse(grouped.appliesTo("26.2"))
        assertFalse(grouped.appliesTo("26.10"))
    }

    @Test
    fun plainChatUsesDefaultSender() {
        assertEquals(TaskSpec(listOf(TaskStep.Chat("Tester", "hi"))), Scenarios.parse("task: { chat: hi }\nsuccess: [ { log: x } ]").task)
    }

    @Test
    fun invalidYamlReportsPath() {
        fun err(yaml: String) = assertThrows<ScenarioException> { Scenarios.parse(yaml) }.message!!
        assertTrue(err("task: { goal: x }").contains("'success'"))
        assertTrue(err("succes: []\nsuccess: [ { log: x } ]").contains("succes"))
        assertTrue(err("success: [ { log: x } ]\ntimeout: soon").contains("timeout"))
        assertTrue(err("success: [ { log: \"(\" } ]").contains("success[0].log"))
        assertTrue(err("success: [ { rcon: list, expect: { atLeast: 1 } } ]").contains("success[0].expect"))
        assertTrue(err("success: [ { nothing: 1 } ]").contains("success[0]"))
        assertTrue(err("success: [ { log: x } ]\ntask: { }").contains("task"))
        assertTrue(err("success: [ { log: x } ]\nsetup: [ { sleep: 1s } ]").contains("setup[0]"))
    }

    @Test
    fun parseDurations() {
        assertEquals(Duration.ofSeconds(90), parseDuration("90s"))
        assertEquals(Duration.ofSeconds(90), parseDuration("90"))
        assertEquals(Duration.ofMinutes(15), parseDuration("15m"))
        assertEquals(Duration.ofMinutes(90), parseDuration("1.5h"))
        assertEquals(Duration.ofMillis(500), parseDuration("500ms"))
        assertThrows<ScenarioException> { parseDuration("15 minutes") }
    }

    @Test
    fun taskStepsHoldAndBlockRegion() {
        val s = Scenarios.parse("""
            task:
              - chat: { sender: Alice, message: "nice sunset" }
              - waitFor: { event: action_start }
                timeout: 2m
              - wait: 10s
              - rcon: "say hi"
                expect: { match: hi }
              - goal: collect logs
              - chat: stop
            success:
              - block: minecraft:cobblestone
                from: [3, -61, -1]
                to: [1, -61, 1]
            hold:
              grace: 30s
              for: 2m
              checks:
                - event: brain_turn_start
                  countAtMost: 0
        """.trimIndent())
        assertEquals(listOf(
            TaskStep.Chat("Alice", "nice sunset"),
            TaskStep.WaitFor(Check.Event("action_start"), Duration.ofMinutes(2)),
            TaskStep.Wait(Duration.ofSeconds(10)),
            TaskStep.Command("say hi", Expect(match = Rx("hi"))),
            TaskStep.Goal("collect logs"),
            TaskStep.Chat("Tester", "stop"),
        ), s.task!!.steps)
        val blocks = s.success.single() as Check.Blocks
        assertEquals(9, blocks.positions.size)
        assertEquals(listOf(1, -61, -1), blocks.positions.first())
        assertEquals(Hold(Duration.ofMinutes(2), Duration.ofSeconds(30), listOf(Check.Event("brain_turn_start", countAtMost = 0))), s.hold)
        fun err(yaml: String) = assertThrows<ScenarioException> { Scenarios.parse(yaml) }.message!!
        assertTrue(err("success: [ { log: x } ]\ntask: []").contains("task"))
        assertTrue(err("success: [ { log: x } ]\ntask: [ { dance: 1 } ]").contains("task[0]"))
        assertTrue(err("success: [ { log: x } ]\nhold: { checks: [ { log: x } ] }").contains("for"))
        assertTrue(err("success: [ { block: stone, from: [0, 0, 0] } ]").contains("success[0]"))
    }

    @Test
    fun shippedSuitesParse() {
        for (suite in listOf("smoke", "core", "survival", "social", "build")) {
            val all = Scenarios.resolve(suite, Path.of("scenarios"))
            assertTrue(all.isNotEmpty() && all.all { it.suite == suite && it.success.isNotEmpty() }, suite)
        }
    }

    @Test
    fun shippedSmokeSuiteParses() {
        val smoke = Scenarios.resolve("smoke", Path.of("scenarios"))
        assertTrue(smoke.size >= 7, "smoke has ${smoke.size} scenarios")
        assertTrue(smoke.all { it.suite == "smoke" && it.success.isNotEmpty() })
        assertNull(smoke.firstOrNull { !it.appliesTo("26.3") })
    }
}
