package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.forResearch
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSchemas
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import java.nio.file.Path

class ModesAndSocialTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun agentModeParsing() {
        assertEquals(AgentMode.HELPER, AgentMode.parse("helper"))
        assertEquals(AgentMode.HELPER, AgentMode.parse(" HELPER "))
        assertEquals(AgentMode.RP, AgentMode.parse("rp"))
        assertEquals(AgentMode.RP, AgentMode.parse("RP"))
        assertNull(AgentMode.parse(null))
        assertNull(AgentMode.parse(""))
        assertNull(AgentMode.parse("turbo"))

        val legacy = FileJson.decodeFromString(BehaviorConfig.serializer(), """{"brainEnabled":true,"rpAgent":true}""")
        assertEquals(AgentMode.RP, legacy.agentMode)
        assertTrue(legacy.fastMacros)
        assertTrue(legacy.socialFrontEnd)
        assertTrue(legacy.autonomousDrives)
        assertTrue(legacy.reflectorEnabled)
        assertFalse(legacy.rpRewrite)
        assertTrue(legacy.rpAgent)
        assertTrue(legacy.effectiveSocialFrontEnd)
        assertTrue(legacy.effectiveAutonomousDrives)
        assertTrue(legacy.effectiveReflector)
        assertFalse(legacy.effectiveRpRewrite)

        val helperJson = FileJson.decodeFromString(
            BehaviorConfig.serializer(),
            """{"agentMode":"HELPER","socialFrontEnd":true,"autonomousDrives":true,"reflectorEnabled":true,"rpRewrite":true}"""
        )
        assertEquals(AgentMode.HELPER, helperJson.agentMode)
        assertFalse(helperJson.effectiveSocialFrontEnd)
        assertFalse(helperJson.effectiveAutonomousDrives)
        assertFalse(helperJson.effectiveReflector)
        assertFalse(helperJson.effectiveRpRewrite)

        val encoded = FileJson.encodeToString(BehaviorConfig.serializer(), helperJson)
        assertTrue("\"agentMode\": \"helper\"" in encoded, encoded)

        val research = BehaviorConfig(rpRewrite = true)
        research.forResearch()
        assertFalse(research.fastMacros)
        assertFalse(research.socialFrontEnd)
        assertFalse(research.autonomousDrives)
        assertFalse(research.reflectorEnabled)
        assertFalse(research.rpRewrite)
        assertFalse(research.rpAgent)
    }

    @Test
    fun driveWakesRankLowest() {
        val q = WakeQueue()
        q.offer("drive", 5)
        q.offer("checkin", 10)
        q.offer("idle", 20)
        q.offer("player", 30)
        q.offer("drive", 40)

        val drained = generateSequence { q.poll() }.toList()
        assertEquals(listOf("player@30", "idle@20", "checkin@10", "drive@40"), drained)
    }

    private class FakeBrainTool(override val name: String, vararg params: Pair<String, Boolean>) : ToolSpec {
        override val description = "test tool"
        override val parameters = params.map { (p, req) -> ToolParameter(p, "string", p, req) }
        override val isAction = false
    }

    private class TestBrainHost : BrainHost<ToolSpec> {
        override val events = AgentEvents()
        private val tools = listOf(
            FakeBrainTool("directTask", "objective" to true),
            FakeBrainTool("quickAction", "action" to true, "args" to false),
            FakeBrainTool("say", "message" to true),
            FakeBrainTool("wait"),
            FakeBrainTool("recipe", "item" to true)
        ).associateBy { it.name }
        override var behavior = BehaviorConfig()
        override val goalManager = GoalManager()
        override var lastDirectiveAt = 0L
        override var isProcessing = false
        override var selfPrompterDormant = false
        override var recoveryInFlight = false
        override var llmPaused = false
        override var brainNativeToolCalls = true
        override var currentObjective: String? = null
        override var currentAction: String? = null
        override var currentActionAgeMs = -1L
        override var actionBusy = false
        var script: (Int) -> LlmResponse = { LlmResponse("ok", null, "stop", null) }
        val requests = mutableListOf<List<ChatMessage>>()
        val ran = mutableListOf<String>()
        val directives = mutableListOf<TaskDirective>()

        override val brainLlm = object : LlmClient {
            override val providerName = "fake"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                requests += messages
                return script(requests.size - 1)
            }
        }

        override fun brainToolSchemas() = ToolSchemas.schemasFor(tools.values)
        override fun findBrainTool(name: String) = tools[name]
        override fun brainSystemPrompt() = "brain system"
        override fun brainStatusNote(wakeNote: String?) = listOfNotNull("STATUS", wakeNote).joinToString("\n")
        override fun madeProgressWithin(ms: Long) = false
        override suspend fun routineTaskStatus(): String? = null
        override fun continueTask(note: String) {}
        override fun consumeLastBlocker(): String? = null
        override suspend fun submitBrainDirective(directive: TaskDirective): String? {
            directives += directive
            return null
        }
        override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>): String {
            ran += tool.name
            return "ok: ${tool.name}"
        }
    }

    private fun toolCalls(vararg names: String) = LlmResponse(
        null,
        names.mapIndexed { i, n -> ToolCall("c$i", function = FunctionCall(n, "{}")) },
        "tool_calls",
        null
    )

    @Test
    fun quickActionCanBeFollowedBySay() = runBlocking {
        var now = 10_000L
        val host = TestBrainHost()
        val brain = Brain(host, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
        try {
            host.script = { iter ->
                when (iter) {
                    0 -> toolCalls("quickAction")
                    1 -> toolCalls("say")
                    else -> LlmResponse("done", null, "stop", null)
                }
            }
            brain.onPlayerMessage("Steve", "come here")
            brain.handleWake(brain.takePendingWake()!!)
            assertEquals(listOf("quickAction", "say"), host.ran)
            assertTrue(host.directives.isEmpty(), "quickAction handled player wake; must not spawn fallback directive")

            host.ran.clear()
            host.requests.clear()
            now += 5_000
            host.script = { iter ->
                if (iter == 0) toolCalls("quickAction") else LlmResponse("all set", null, "stop", null)
            }
            brain.onPlayerMessage("Steve", "eat some food")
            brain.handleWake(brain.takePendingWake()!!)
            assertEquals(listOf("quickAction"), host.ran)
            assertTrue(host.directives.isEmpty(), "quickAction alone must not trigger raw Task fallback")
        } finally {
            brain.shutdown()
        }
    }

    @Test
    fun socialExchangesShowInWakeNote() = runBlocking {
        var now = 10_000L
        val host = TestBrainHost()
        val brain = Brain(host, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
        try {
            val gen = brain.currentGeneration()
            brain.noteSocialExchange("Alice", "Hey there!", "Hey Alice, ready for adventure!", expectedGeneration = gen)
            assertNull(brain.takePendingWake(), "noteSocialExchange must not wake Brain")
            assertEquals(0, brain.historyChars(), "noteSocialExchange must not mutate Brain history")

            brain.onEvent("SYSTEM", "Rain started")
            brain.takePendingWake()
            brain.noteSocialExchange("Bob", "Nice weather huh", "Ha, classic rain!", expectedGeneration = gen)
            assertNull(brain.takePendingWake())

            host.script = { toolCalls("wait") }
            now += 1_000
            brain.onPlayerMessage("Steve", "status?")
            brain.handleWake(brain.takePendingWake()!!)

            assertTrue(host.directives.isEmpty(), "wait() on player wake must not trigger fallback directive")

            val req = host.requests.last()
            val historyMsgs = req.filter { it.role != "system" }.dropLast(1)
            val statusNote = req.last().content.orEmpty()
            assertTrue(historyMsgs.none { it.role == "assistant" }, "Social banter must not inject raw assistant prose turns")
            assertTrue("[RECENT SOCIAL CHAT" in statusNote, statusNote)
            assertTrue("Alice: \"Hey there!\" -> you replied: \"Hey Alice, ready for adventure!\"" in statusNote, statusNote)
            assertTrue("Bob: \"Nice weather huh\" -> you replied: \"Ha, classic rain!\"" in statusNote, statusNote)

            val charsBefore = brain.historyChars()
            repeat(80) { i ->
                brain.noteSocialExchange("Alice", "chat $i " + "a".repeat(300), "reply $i " + "b".repeat(300))
            }
            assertNull(brain.takePendingWake())
            assertEquals(charsBefore, brain.historyChars())

            val staleGen = brain.currentGeneration()
            brain.reset()
            brain.noteSocialExchange("Alice", "pre-reset", "stale reply", expectedGeneration = staleGen)
            now += 1_000
            brain.onPlayerMessage("Steve", "hi after reset")
            brain.handleWake(brain.takePendingWake()!!)
            assertFalse("stale reply" in host.requests.last().last().content.orEmpty())
        } finally {
            brain.shutdown()
        }
    }

    @Test
    fun testDroppedDriveWakesLeaveNoHistory() = runBlocking {
        var now = 10_000L
        val host = TestBrainHost()
        val brain = Brain(host, minIntervalMs = 0, clock = { now }, eventDebounceMs = 0)
        try {
            host.script = { toolCalls("wait") }

            host.isProcessing = true
            brain.onDrive("Check the farm")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue(host.requests.isEmpty())

            host.isProcessing = false
            host.actionBusy = true
            now += 1_000
            brain.onDrive("Look around")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue(host.requests.isEmpty())

            host.actionBusy = false
            host.currentObjective = "mine iron"
            now += 1_000
            brain.onDrive("Wander")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue(host.requests.isEmpty())

            host.currentObjective = null
            host.recoveryInFlight = true
            now += 1_000
            brain.onDrive("Build a bridge")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue(host.requests.isEmpty())

            host.recoveryInFlight = false
            host.behavior.agentMode = AgentMode.HELPER
            now += 1_000
            brain.onDrive("Helper must ignore drives")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue(host.requests.isEmpty())
            host.behavior.agentMode = AgentMode.RP

            host.lastDirectiveAt = now + 5_000
            brain.handleWake("drive@${now + 1_000}")
            assertTrue(host.requests.isEmpty())
            assertEquals(0, brain.historyChars(), "Dropped drive wakes must not leak [INNER THOUGHT] into history")

            now += 10_000
            brain.onDrive("I should check if I have enough bread.")
            val wake = brain.takePendingWake()!!
            assertTrue(wake.startsWith("drive@"), wake)
            brain.handleWake(wake)
            assertEquals(1, host.requests.size)
            val thoughts = host.requests.single().filter { it.role == "user" && "[INNER THOUGHT]" in it.content.orEmpty() }
            assertEquals(1, thoughts.size, "Expected only the fired thought, got: $thoughts")
            assertEquals("[INNER THOUGHT]: I should check if I have enough bread.", thoughts.single().content)

            host.recoveryInFlight = true
            host.ran.clear()
            host.script = { iter -> if (iter == 0) toolCalls("quickAction") else toolCalls("wait") }
            now += 10_000
            brain.onEvent("SYSTEM", "Dusk approaching")
            brain.handleWake(brain.takePendingWake()!!)
            assertTrue("quickAction" !in host.ran, "Non-player quickAction must be refused during death recovery: ${host.ran}")
        } finally {
            brain.shutdown()
        }
    }

    @Test
    fun socialAgentOutcomes() = runBlocking {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        val rels = RelationshipTracker().apply { adjustTrust("Alice", 20, "shared food") }
        val events = AgentEvents()
        val seenEvents = mutableListOf<BrainEvent>()
        events.subscribe { seenEvents += it }

        var nextResponse: () -> LlmResponse = { LlmResponse("<think>friendly</think>Hey Alice! Ready to roll?", null, "stop", null) }
        val sentRequests = mutableListOf<List<ChatMessage>>()
        val fakeLlm = object : LlmClient {
            override val providerName = "fake-social"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                sentRequests += messages
                return nextResponse()
            }
        }

        val social = SocialAgent(fakeLlm, prompts, rels, "Andy", "Cheerful explorer", events)

        val r1 = social.respond("Alice", "hey Andy!", listOf("Alice: hey Andy!"), "idle")
        assertEquals(SocialOutcome.Reply("Hey Alice! Ready to roll?"), r1)
        assertTrue(seenEvents.any { it.type == "social_reply" && it.data["sender"] == "Alice" })
        assertEquals("system", sentRequests[0][0].role)
        assertTrue("Andy" in sentRequests[0][0].content.orEmpty() && "Cheerful explorer" in sentRequests[0][0].content.orEmpty())
        assertTrue("FRIENDLY" in sentRequests[0][1].content.orEmpty())

        nextResponse = { LlmResponse("[ESCALATE]", null, "stop", null) }
        assertEquals(SocialOutcome.Escalate, social.respond("Alice", "mine 10 iron for me"))
        assertTrue(seenEvents.any { it.type == "social_escalate" })

        nextResponse = { LlmResponse("[SILENT]", null, "stop", null) }
        assertEquals(SocialOutcome.Silent, social.respond("Alice", "lol"))
        assertTrue(seenEvents.any { it.type == "social_silent" })

        nextResponse = { LlmResponse.error("HTTP 502") }
        assertEquals(SocialOutcome.Escalate, social.respond("Alice", "hi"))

        nextResponse = { LlmResponse("   ", null, "stop", null) }
        assertEquals(SocialOutcome.Escalate, social.respond("Alice", "hi"))

        nextResponse = { LlmResponse(null, null, BudgetedLlmClient.PAUSED, null) }
        assertEquals(SocialOutcome.Silent, social.respond("Alice", "hi"))

        assertEquals(SocialOutcome.Escalate, SocialAgent.parseOutcome("<think>truncated reasoning before close"))
        assertEquals(SocialOutcome.Reply("Hey!"), SocialAgent.parseOutcome("prefilled thoughts...</THINK>\n\"<Andy> Hey!\"", "Andy"))
        assertEquals(SocialOutcome.Escalate, SocialAgent.parseOutcome("!directTask(objective=\"mine\")", "Andy"))
        assertEquals(SocialOutcome.Silent, SocialAgent.parseOutcome("[SUPPRESS]", "Andy"))

        val beforeReplies = seenEvents.count { it.type == "social_reply" }
        nextResponse = {
            social.reset()
            LlmResponse("Stale greeting from before reset", null, "stop", null)
        }
        assertEquals(SocialOutcome.Silent, social.respond("Alice", "hi again"))
        assertEquals(beforeReplies, seenEvents.count { it.type == "social_reply" })
    }

    @Test
    fun episodicMemoryBounds() {
        val mem = EpisodicMemory(maxEntries = 3)
        mem.record("milestone", "Defeated the wither with Alice", players = listOf("Alice"), salience = 5, timestampMs = 100)
        mem.record("social", "Chatted about weather", players = listOf("Bob"), salience = 1, timestampMs = 200)
        mem.record("adventure", "Found a lush cave near spawn", salience = 3, timestampMs = 300)
        mem.record("building", "Built a bridge across the river with Alice", players = listOf("Alice"), salience = 4, timestampMs = 400)

        assertEquals(3, mem.size)
        val summaries = mem.recent(10).map { it.summary }
        assertTrue("Defeated the wither with Alice" in summaries)
        assertFalse("Chatted about weather" in summaries)
        assertTrue("Built a bridge across the river with Alice" in summaries)

        val hits = mem.search("Alice bridge")
        assertEquals("Built a bridge across the river with Alice", hits.first().summary)

        val compact = mem.toCompactText(limit = 2)
        assertTrue("[adventure] Found a lush cave near spawn" in compact, compact)
        assertTrue("[building] Built a bridge across the river with Alice (with Alice)" in compact, compact)

        val json = mem.toJson()
        val restored = EpisodicMemory(maxEntries = 3)
        restored.loadFromJson(json)
        assertEquals(mem.recent(10), restored.recent(10))

        restored.clear()
        assertTrue(restored.isEmpty)

        val saturated = EpisodicMemory(maxEntries = 3)
        repeat(3) { i -> saturated.record("milestone", "Major boss #$i", salience = 5, timestampMs = i.toLong()) }
        saturated.record("social", "Shared cake with Bob", players = listOf("Bob"), salience = 2, timestampMs = 100)
        assertTrue(saturated.recent(10).any { it.summary == "Shared cake with Bob" }, "Fresh episode must not be immediately evicted")

        saturated.record("adventure", "東京の城を見つけた", salience = 3, timestampMs = 200)
        assertEquals(1, saturated.search("東京").size)
        assertTrue(saturated.search("???").isEmpty())
    }

    @Test
    fun reflectorParses() = runBlocking {
        val prompts = PromptFiles(tempDir.resolve("prompts-reflect"))
        val episodic = EpisodicMemory()
        val rels = RelationshipTracker()
        val events = AgentEvents()
        val seen = mutableListOf<BrainEvent>()
        events.subscribe { seen += it }
        val ideas = mutableListOf<String>()

        var now = 1_000_000L
        var llmCalls = 0
        var replyContent = """
            ```json
            {
              "episode": "Mined diamonds underground with Steve and escaped a creeper.",
              "salience": 4,
              "tag": "adventure",
              "players": ["Steve"],
              "trustUpdates": [
                {"player": "Steve", "delta": 25, "reason": "saved me from a creeper"},
                {"player": "Griefer", "delta": -40, "reason": "broke my bed"}
              ],
              "projectIdea": "build an enchanting nook near the mineshaft"
            }
            ```
        """.trimIndent()

        val fakeLlm = object : LlmClient {
            override val providerName = "fake-reflect"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ): LlmResponse {
                llmCalls++
                return LlmResponse(replyContent, null, "stop", null)
            }
        }

        val reflector = Reflector(
            llm = fakeLlm,
            promptFiles = prompts,
            episodicMemory = episodic,
            relationships = rels,
            events = events,
            onProjectIdea = { ideas += it },
            clock = { now }
        )
        val ctx = ReflectionContext(
            trigger = "goal_complete",
            recentChat = listOf("Steve: watch out for that creeper!"),
            recentOutcomes = listOf("mine: Mined 3 diamond_ore"),
            completedGoals = listOf("find diamonds")
        )

        val ep = reflector.reflect(ctx, milestone = true)
        assertNotNull(ep)
        assertEquals("adventure", ep!!.tag)
        assertEquals(4, ep.salience)
        assertEquals(listOf("Steve"), ep.players)
        assertEquals(1, episodic.size)
        // trust deltas clamp to -5..+5 from default 50
        assertEquals(55, rels.get("Steve")!!.trustLevel)
        assertEquals(45, rels.get("Griefer")!!.trustLevel)
        assertEquals(listOf("build an enchanting nook near the mineshaft"), ideas)
        assertTrue(seen.any { it.type == "reflection_done" && it.data["trigger"] == "goal_complete" })

        now += 30_000L
        assertNull(reflector.reflect(ctx, milestone = true))
        assertNull(reflector.reflect(ctx, milestone = false))
        assertEquals(1, llmCalls)

        // past the 60s milestone floor, still inside the 5m normal cooldown
        now += 35_000L
        assertNull(reflector.reflect(ctx, milestone = false))
        replyContent = """{"episode":"Survived a skeleton ambush.","salience":3,"tag":"survival","players":[],"trustUpdates":[],"projectIdea":null}"""
        assertNotNull(reflector.reflect(ctx, milestone = true))
        assertEquals(2, llmCalls)

        reflector.reset()
        now += 1_000L
        assertNotNull(reflector.reflect(ctx, milestone = false))
        assertEquals(3, llmCalls)

        val messy = """
            Sure! Here is {context} for the diary:
            ```json
            {
              "episode": "Explored a trial chamber with Bob.",
              "salience": 4.0,
              "tag": "null",
              "players": "Bob",
              "trustUpdates": [{"player": "Bob", "delta": +2, "reason": "shared torches"}],
              "projectIdea": "null"
            }
            ```
        """.trimIndent()
        val parsedMessy = Reflector.parseOutput(messy)
        assertNotNull(parsedMessy)
        assertEquals("Explored a trial chamber with Bob.", parsedMessy!!.episode)
        assertEquals(4, parsedMessy.salience)
        assertEquals("general", parsedMessy.tag)
        assertEquals(listOf("Bob"), parsedMessy.players)
        assertEquals(listOf(TrustDelta("Bob", 2, "shared torches")), parsedMessy.trustUpdates)
        assertNull(parsedMessy.projectIdea)
        assertNull(Reflector.parseOutput("<think>unclosed thinking {\"episode\":\"leak\"}"))
    }

    @Test
    fun driveEngineTiming() {
        var now = 0L
        val engine = DriveEngine(clock = { now })

        fun snap(
            isBusy: Boolean = false,
            hasActiveGoal: Boolean = false,
            hasActiveDirective: Boolean = false,
            inDeathRecovery: Boolean = false,
            llmPaused: Boolean = false,
            foodCount: Int = 10,
            healthRatio: Double = 1.0,
            hasBedOrHome: Boolean = true,
            isDuskOrNight: Boolean = false,
            nearbyPlayers: List<String> = listOf("Steve"),
            otherPlayersOnline: Int = 1
        ) = DriveSnapshot(
            nowMs = now,
            isBusy = isBusy,
            hasActiveGoal = hasActiveGoal,
            hasActiveDirective = hasActiveDirective,
            inDeathRecovery = inDeathRecovery,
            llmPaused = llmPaused,
            foodCount = foodCount,
            healthRatio = healthRatio,
            hasBedOrHome = hasBedOrHome,
            isDuskOrNight = isDuskOrNight,
            nearbyPlayers = nearbyPlayers,
            otherPlayersOnline = otherPlayersOnline
        )

        now = 200_000L
        assertNull(engine.evaluate(snap(isBusy = true)))
        assertNull(engine.evaluate(snap(hasActiveGoal = true)))
        assertNull(engine.evaluate(snap(hasActiveDirective = true)))
        assertNull(engine.evaluate(snap(inDeathRecovery = true)))
        assertNull(engine.evaluate(snap(llmPaused = true)))
        engine.enabled = false
        assertNull(engine.evaluate(snap()))
        engine.enabled = true

        engine.noteActivity(now)
        repeat(6) { engine.recordSignal("player_gift", "Steve dropped bread near you", nowMs = now) }
        val signalThought = engine.evaluate(snap())
        assertNotNull(signalThought)
        assertEquals(1, Regex("Steve dropped bread near you").findAll(signalThought!!).count(), signalThought)
        engine.recordSignal("player_hit", "Skeleton arrow grazed you", nowMs = now + 20_000L)
        now += 20_000L
        assertNull(engine.evaluate(snap()))
        now += 10_000L
        assertNotNull(engine.evaluate(snap()))

        engine.noteActivity(now)
        val expectedThresholds = listOf(90_000L, 180_000L, 360_000L, 720_000L, 900_000L, 900_000L)
        for (expected in expectedThresholds) {
            assertEquals(expected, engine.currentIdleThresholdMs(otherPlayersOnline = 1))
            now += expected - 1_000L
            assertNull(engine.evaluate(snap()), "Should not fire 1s before threshold=$expected")
            now += 1_000L
            assertNotNull(engine.evaluate(snap()), "Should fire at threshold=$expected")
        }

        engine.noteActivity(now)
        assertEquals(90_000L, engine.currentIdleThresholdMs(otherPlayersOnline = 1))

        assertEquals(1_800_000L, engine.currentIdleThresholdMs(otherPlayersOnline = 0))
        now += 15 * 60_000L
        assertNull(engine.evaluate(snap(nearbyPlayers = emptyList(), otherPlayersOnline = 0)))
        now += 15 * 60_000L
        assertNotNull(engine.evaluate(snap(nearbyPlayers = emptyList(), otherPlayersOnline = 0)))

        engine.noteActivity(now)
        now += 90_000L
        val hungry = engine.evaluate(snap(foodCount = 1))!!
        assertTrue("low on food" in hungry, hungry)

        engine.noteActivity(now)
        engine.setProjectIdea("build a cozy lighthouse")
        now += 90_000L
        val project = engine.evaluate(snap())!!
        assertTrue("cozy lighthouse" in project, project)
        assertNull(engine.pendingProjectIdea(), "projectIdea should be consumed once fired")
    }
}
