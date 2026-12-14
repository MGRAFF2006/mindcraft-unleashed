package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.forResearch
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools

class GoalParkingAndEscalationTest {

    private fun stubClient(label: String): LlmClient = object : LlmClient {
        override val providerName: String = label
        override suspend fun chatCompletion(
            messages: List<ChatMessage>,
            tools: List<ToolSchema>?,
            temperature: Double?,
            maxTokens: Int?,
            onToken: ((String) -> Unit)?
        ): LlmResponse = LlmResponse("ok", null, "stop", null)
    }

    @Test
    fun goalsCanBeParked() {
        val gm = GoalManager()
        val g1 = gm.addGoal("Automate ore processing", priority = 5)
        val sub1 = gm.addSubGoal(g1.id, "Connect machine power cable")!!
        val g2 = gm.addGoal("Build storage room", priority = 2)

        assertTrue(gm.pauseGoal(g1.id, waitingOn = "gap:g12", reason = "Machine screen unreadable"))
        assertEquals(GoalStatus.PAUSED, gm.getGoal(g1.id)?.status)
        assertEquals("gap:g12", gm.getGoal(g1.id)?.waitingOn)
        assertTrue(gm.getGoal(g1.id)!!.progressLog.last().contains("Machine screen unreadable"))
        assertEquals(g2.id, gm.getActiveGoal()?.id)

        assertTrue(gm.pauseGoal(sub1.id, waitingOn = "question:q7"))

        val rendered = gm.toText()
        assertTrue("Paused goals:" in rendered, rendered)
        assertTrue("[${g1.id}] Automate ore processing [waiting on: gap:g12]" in rendered, rendered)

        assertTrue(gm.resumeWaitingOn("mod:g12").isEmpty())
        assertEquals(GoalStatus.PAUSED, gm.getGoal(g1.id)?.status)

        val resumedByGap = gm.resumeWaitingOn("G12", note = "pack fix landed")
        assertEquals(listOf(g1.id), resumedByGap.map { it.id })
        assertEquals(GoalStatus.ACTIVE, gm.getGoal(g1.id)?.status)
        assertNull(gm.getGoal(g1.id)?.waitingOn)
        assertEquals("pack fix landed", gm.getGoal(g1.id)?.progressLog?.last())

        val subRendered = gm.toText()
        assertTrue("[-] Connect machine power cable [waiting on: question:q7]" in subRendered, subRendered)
        val resumedSub = gm.resumeWaitingOn("research:q7", note = "research answered")
        assertEquals(listOf(sub1.id), resumedSub.map { it.id })
        assertEquals(GoalStatus.ACTIVE, gm.getGoal(sub1.id)?.status)
        assertNull(gm.getGoal(sub1.id)?.waitingOn)

        assertTrue(gm.pauseGoal(g2.id, waitingOn = "q9"))
        assertTrue(gm.resumeGoal(g2.id, note = "continuing manually"))
        assertEquals(GoalStatus.ACTIVE, gm.getGoal(g2.id)?.status)
        assertNull(gm.getGoal(g2.id)?.waitingOn)
        assertFalse(gm.resumeGoal(g2.id), "Resuming an already active goal returns false")

        assertTrue(gm.completeGoal(g2.id))
        assertFalse(gm.pauseGoal(g2.id, waitingOn = "g1"), "Completed goal cannot be paused")
        assertFalse(gm.resumeGoal(g2.id), "Completed goal cannot be resumed")
    }

    @Test
    fun goalJsonWithoutWaitingOnStillLoads() {
        val legacyJson = """{"id":"abc12345","description":"Mine iron","priority":1,"status":"PAUSED","subGoals":[],"progressLog":[],"createdAt":1000}"""
        val decoded = FileJson.decodeFromString(Goal.serializer(), legacyJson)
        assertEquals("abc12345", decoded.id)
        assertEquals(GoalStatus.PAUSED, decoded.status)
        assertNull(decoded.waitingOn)

        val parked = Goal(id = "xyz98765", description = "Wire generator", status = GoalStatus.PAUSED, waitingOn = "gap:g42")
        val roundTrip = FileJson.decodeFromString(Goal.serializer(), FileJson.encodeToString(Goal.serializer(), parked))
        assertEquals("gap:g42", roundTrip.waitingOn)
    }

    @Test
    fun pauseAndResumeGoalTools() {
        val goals = GoalManager()
        var changes = 0
        fun run(name: String, vararg args: Pair<String, Any?>) = GoalTools.run(name, goals, mapOf(*args)) { changes++ }

        assertTrue(GoalTools.PAUSE_GOAL in GoalTools.ALL)
        assertTrue(GoalTools.RESUME_GOAL in GoalTools.ALL)
        assertTrue("pauseGoal" in ToolGrants.BRAIN_OWNED)
        assertTrue("resumeGoal" in ToolGrants.BRAIN_OWNED)

        val grants = ToolGrants()
        val grantMsg = grants.request(
            TaskDirective("mine stone"),
            listOf("pauseGoal", "resumeGoal"),
            "want to pause",
            emptySet()
        ) { true }
        assertTrue("The Brain owns" in grantMsg && "pauseGoal" in grantMsg && "resumeGoal" in grantMsg, grantMsg)

        assertEquals("No active goal to pause", run("pauseGoal"))
        val g = goals.addGoal("Set up power network", priority = 3)

        val pausedMsg = run("pauseGoal", "waitingOn" to "gap:g9", "reason" to "missing pack tool")!!
        assertTrue("Goal paused [${g.id}]" in pausedMsg && "[waiting on: gap:g9]" in pausedMsg, pausedMsg)
        assertEquals(GoalStatus.PAUSED, goals.getGoal(g.id)?.status)
        assertEquals(1, changes)

        assertEquals("resumeGoal needs a goal 'id'", run("resumeGoal"))
        assertEquals("Goal 'missing' not found", run("resumeGoal", "id" to "missing"))

        val resumedMsg = run("resumeGoal", "id" to g.id, "note" to "ready now")!!
        assertTrue("Goal resumed [${g.id}]" in resumedMsg, resumedMsg)
        assertEquals(GoalStatus.ACTIVE, goals.getGoal(g.id)?.status)
        assertEquals(2, changes)

        val notPaused = run("resumeGoal", "id" to g.id)!!
        assertTrue("is not paused" in notPaused, notPaused)
    }

    @Test
    fun escalationPicksStrongestModel() {
        val fallbackCfg = LlmConfig(provider = "ollama", model = "default-model")
        val fallbackClient = stubClient("fallback")

        val disabledRouter = ModelRouter(ModelSelectionConfig(enabled = false), fallbackCfg, fallbackClient) { stubClient(it.model) }
        assertNull(disabledRouter.recommendEscalation(null, "failed"))

        val singleRouter = ModelRouter(
            ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig("fast", LlmConfig(provider = "p", model = "m-fast"), mapOf("intelligence" to 4, "cost" to 10)),
                    ModelChoiceConfig("off", LlmConfig(provider = "p", model = "m-off"), mapOf("intelligence" to 10), enabled = false)
                )
            ),
            fallbackCfg, fallbackClient
        ) { stubClient(it.model) }
        assertNull(singleRouter.recommendEscalation("fast", "blocked"))

        val router = ModelRouter(
            ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig(
                        id = "fast",
                        llm = LlmConfig(provider = "p", model = "m-fast"),
                        scores = mapOf("cost" to 10, "speed" to 10, "intelligence" to 4, "knowledge" to 4, "code" to 3)
                    ),
                    ModelChoiceConfig(
                        id = "smart",
                        llm = LlmConfig(provider = "p", model = "m-smart"),
                        scores = mapOf("cost" to 3, "speed" to 5, "intelligence" to 9, "knowledge" to 9, "code" to 6)
                    ),
                    ModelChoiceConfig(
                        id = "coder",
                        llm = LlmConfig(provider = "p", model = "m-coder"),
                        scores = mapOf("cost" to 4, "speed" to 6, "intelligence" to 8, "knowledge" to 8, "code" to 10)
                    )
                )
            ),
            fallbackCfg, fallbackClient
        ) { stubClient(it.model) }

        val generalRec = router.recommendEscalation("fast", "could not reach ore")
        assertNotNull(generalRec)
        assertEquals("smart", generalRec!!.modelId)
        assertEquals(23, generalRec.scoreDelta)

        val codingRec = router.recommendEscalation("fast", "Script error: TypeError in modded machine handler")
        assertNotNull(codingRec)
        assertEquals("coder", codingRec!!.modelId)
        assertTrue(codingRec.scoreDelta > 0)
        assertTrue("scripting/mod" in codingRec.reason, codingRec.reason)

        val smartToCoder = router.recommendEscalation("smart", "javascript syntax error")
        assertNotNull(smartToCoder)
        assertEquals("coder", smartToCoder!!.modelId)
        assertEquals(4, smartToCoder.scoreDelta)

        assertNull(router.recommendEscalation("smart", "blocked on pathing"))
        assertNull(router.recommendEscalation("coder", "javascript syntax error"))

        // "decision model" must not match "mod" as a scripting/mod failure
        val decisionBlock = router.recommendEscalation("fast", "judged blocked by the decision model")
        assertEquals("smart", decisionBlock?.modelId)
        assertFalse("scripting/mod" in decisionBlock!!.reason, decisionBlock.reason)

        val costOnly = ModelRouter(
            ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "pro",
                models = listOf(
                    ModelChoiceConfig("cheap", LlmConfig(provider = "p", model = "m-cheap"), mapOf("cost" to 10, "speed" to 10)),
                    ModelChoiceConfig("pro", LlmConfig(provider = "p", model = "m-pro"), mapOf("cost" to 2, "speed" to 3))
                )
            ),
            fallbackCfg, fallbackClient
        ) { stubClient(it.model) }
        assertNull(costOnly.recommendEscalation("pro", "blocked"))
    }

    @Test
    fun testModelRouterTracksFailuresPerObjective() {
        val fallbackCfg = LlmConfig(provider = "ollama", model = "default-model")
        val router = ModelRouter(
            ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig("fast", LlmConfig(provider = "p", model = "m-fast"), mapOf("tier" to 1)),
                    ModelChoiceConfig("strong", LlmConfig(provider = "p", model = "m-strong"), mapOf("tier" to 5))
                )
            ),
            fallbackCfg, stubClient("fallback")
        ) { stubClient(it.model) }

        assertEquals("strong", router.recommendEscalation(null)?.modelId)

        router.recordOutcome("Wire power generator", null, succeeded = false)
        assertEquals(1, router.consecutiveFailures("  wire   power generator! "))
        assertEquals("fast", router.lastFailedModelId("wire power generator."))

        router.recordOutcome("Wire power generator", "fast", succeeded = false)
        assertEquals(2, router.consecutiveFailures("Wire power generator"))

        router.recordOutcome("Wire power generator!", "strong", succeeded = true)
        assertEquals(0, router.consecutiveFailures("Wire power generator"))
        assertNull(router.lastFailedModelId("Wire power generator"))

        val gm = GoalManager()
        val parent = gm.addGoal("Parent project")
        val pausedSub = gm.addSubGoal(parent.id, "Blocked sub")!!
        gm.pauseGoal(pausedSub.id, waitingOn = "gap:g99")
        gm.completeGoal(parent.id)
        assertEquals(GoalStatus.COMPLETED, gm.getGoal(pausedSub.id)?.status)
        assertTrue(gm.resumeWaitingOn("gap:g99").isEmpty())

        val modGoal = gm.addGoal("Use auto pack")
        gm.pauseGoal(modGoal.id, waitingOn = "mod:samplemod+auto")
        assertEquals(listOf(modGoal.id), gm.resumeWaitingOn("mod:samplemod").map { it.id })

        for (i in 1..40) {
            router.recordOutcome("objective $i", "fast", succeeded = false)
        }
        assertEquals(0, router.consecutiveFailures("objective 1"))
        assertEquals(0, router.consecutiveFailures("objective 8"))
        assertEquals(1, router.consecutiveFailures("objective 9"))
        assertEquals(1, router.consecutiveFailures("objective 40"))

        router.reset()
        assertEquals(0, router.consecutiveFailures("objective 40"))
    }

    @Test
    fun autoEscalateTaskModelDefaults() {
        val defaults = BehaviorConfig()
        assertFalse(defaults.autoEscalateTaskModel)

        val research = BehaviorConfig(autoEscalateTaskModel = true).apply { forResearch() }
        assertFalse(research.autoEscalateTaskModel)

        val legacy = FileJson.decodeFromString(BehaviorConfig.serializer(), """{"brainEnabled": true}""")
        assertFalse(legacy.autoEscalateTaskModel)
    }
}
