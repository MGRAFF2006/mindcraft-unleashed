package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.config.SettingsUpdate
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStateData
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.QuickActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.RecallTool
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.agent.ChatAddressing
import org.mindcraftce.mindcraftUnleashed.core.agent.Chattiness
import org.mindcraftce.mindcraftUnleashed.core.agent.EpisodicMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.tools.BrainToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParser
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import java.nio.file.Path

class ClientModesTest {

    @TempDir
    lateinit var tempDir: Path

    private fun fakeTool(name: String, params: List<ToolParameter> = emptyList()): Tool = object : TypedTool {
        override val name = name
        override val description = "fake $name"
        override val parameters = params
        override val isAction = true
        override suspend fun perform(agent: Agent, args: Map<String, Any?>) = ToolResult.ok("unused")
    }

    @Test
    fun noBedLeavesTheWorkerRunningAndARealBedAllowsSleep() = runBlocking {
        var preemptions = 0
        suspend fun sleep(noBed: Boolean) = QuickActionTool.dispatch(
            "sleep", "{}", { fakeTool(it) }, { preemptions++ }, sleepWouldDisruptWork = { noBed }
        ) { _, _ -> ToolResult.ok("Sleeping") }
        assertTrue(sleep(true).startsWith("Refused: no bed"))
        assertEquals(0, preemptions)
        assertEquals("Sleeping", sleep(false))
        assertEquals(1, preemptions)
    }

    @Test
    fun stopDuringBedCheckPreventsBothPreemptionAndSleep() = runBlocking {
        var current = true
        val result = QuickActionTool.dispatch(
            "sleep", "{}", { fakeTool(it) }, { error("must not preempt replacement work") },
            sleepWouldDisruptWork = { current = false; false },
            stillCurrent = { current }
        ) { _, _ -> error("must not start sleeping after Stop") }
        assertTrue("[status=cancelled" in result, result)
    }

    @Test
    fun quickEatLeavesWorkerGatheringUntilFoodIsAvailable() = runBlocking {
        val events = mutableListOf<String>()
        suspend fun eat(noFood: Boolean) = QuickActionTool.dispatch(
            "eat", "{}", { fakeTool(it) }, { events.add("stop") }, eatWouldDisruptWork = { noFood }
        ) { tool, _ ->
            events.add(tool.name)
            ToolResult.ok("Ate bread")
        }
        assertTrue(eat(true).startsWith("Refused: no food"))
        assertTrue(events.isEmpty())
        assertEquals("Ate bread", eat(false))
        assertEquals(listOf("stop", "eat"), events)
    }

    @Test
    fun taskChangeDuringFoodCheckCancelsQuickEat() = runBlocking {
        for (noFood in listOf(false, true)) {
            var current = true
            val result = QuickActionTool.dispatch(
                "eat", "{}", { fakeTool(it) }, { error("must not preempt replacement work") },
                eatWouldDisruptWork = { current = false; noFood },
                stillCurrent = { current }
            ) { _, _ -> error("must not start eating after Stop") }
            assertTrue("[status=cancelled" in result, result)
        }
    }

    @Test
    fun quickActionAllowsOnlyListedActions() = runBlocking {
        val lookup = (QuickActionTool.QUICK_ACTIONS + setOf("mine", "craft", "runScript", "followPlayer")).associateWith { name ->
            when (name) {
                "goToPlayer" -> fakeTool(name, listOf(ToolParameter("player", "string", "Player name")))
                "goToWaypoint" -> fakeTool(name, listOf(ToolParameter("name", "string", "Waypoint name")))
                else -> fakeTool(name)
            }
        }
        var preemptCount = 0
        val ran = mutableListOf<Pair<String, Map<String, Any?>>>()

        for (bad in listOf("mine", "craft", "runScript", "travelToDimension", "followPlayer")) {
            val out = QuickActionTool.dispatch(bad, "{}", lookup::get, { preemptCount++ }) { _, _ -> ToolResult.ok("bad") }
            assertTrue("Refused:" in out && "directTask" in out, out)
        }
        assertEquals(0, preemptCount)

        val missingArg = QuickActionTool.dispatch("goToWaypoint", """{"waypoint":"home"}""", lookup::get, { preemptCount++ }) { _, _ ->
            ToolResult.ok("bad")
        }
        assertTrue("missing required argument(s): name" in missingArg, missingArg)
        assertEquals(0, preemptCount)

        for (badArgs in listOf("[1, 2]", "{not json", "\"hello\"")) {
            val out = QuickActionTool.dispatch("goToPlayer", badArgs, lookup::get, { preemptCount++ }) { _, _ -> ToolResult.ok("bad") }
            assertTrue("Invalid quickAction 'args'" in out, out)
        }
        assertEquals(0, preemptCount)

        val parsedEscaped = ToolParser.parse("""!quickAction(action="goToPlayer", args="{\"player\":\"Steve\"}")""") {
            if (it == "quickAction") BrainToolContracts.QUICK_ACTION else null
        }
        assertEquals(1, parsedEscaped.size)
        assertEquals("""{"player":"Steve"}""", parsedEscaped.single().args["args"])
        val parsedUnquoted = ToolParser.parse("""!quickAction(action="drop", args={"item":"cobblestone","count":5})""") {
            if (it == "quickAction") BrainToolContracts.QUICK_ACTION else null
        }
        assertEquals("""{"item":"cobblestone","count":5}""", parsedUnquoted.single().args["args"])

        val ok = QuickActionTool.dispatch(
            rawAction = "goToPlayer",
            rawArgs = """{"player":"Steve"}""",
            lookup = lookup::get,
            preempt = { preemptCount++ }
        ) { tool, args ->
            ran += tool.name to args
            ToolResult.ok("Arrived next to Steve.")
        }
        assertEquals(1, preemptCount)
        assertEquals("Arrived next to Steve.", ok)
        assertEquals("goToPlayer" to mapOf("player" to "Steve"), ran.single())

        val failed = QuickActionTool.dispatch(
            rawAction = "sleep",
            rawArgs = "   ",
            lookup = lookup::get,
            preempt = { preemptCount++ }
        ) { tool, args ->
            ran += tool.name to args
            ToolResult.failed("No bed found nearby.", ToolCodes.NOT_FOUND)
        }
        assertEquals(2, preemptCount)
        assertEquals(emptyMap<String, Any?>(), ran.last().second)
        assertEquals("No bed found nearby. [status=failed, code=not_found]", failed)
    }

    @Test
    fun testBrainToolsDependOnFastMacros() {
        assertNotNull(BrainToolRegistry.get("quickAction", includeQuickAction = true))
        assertNull(BrainToolRegistry.get("quickAction", includeQuickAction = false))
        assertTrue(BrainToolRegistry.schemas(includeQuickAction = true).any { it.function.name == "quickAction" })
        assertFalse(BrainToolRegistry.schemas(includeQuickAction = false).any { it.function.name == "quickAction" })

        assertNotNull(BrainToolRegistry.get("adjustTrust", includeTrust = true))
        assertNull(BrainToolRegistry.get("adjustTrust", includeTrust = false))
        assertTrue(BrainToolRegistry.schemas(includeTrust = true).any { it.function.name == "adjustTrust" })
        assertFalse(BrainToolRegistry.schemas(includeTrust = false).any { it.function.name == "adjustTrust" })
        assertFalse("adjustTrust" in BrainToolRegistry.signatureLines(includeTrust = false))
    }

    @Test
    fun helperModePromptHidesRelationships() {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        assertEquals("brain-helper", BrainPrompter.promptNameFor(AgentMode.HELPER))
        assertEquals("brain-system", BrainPrompter.promptNameFor(AgentMode.RP))

        val helperPrompt = prompts.load("brain-helper")
        assertFalse("\$CHARACTER" in helperPrompt, "Helper prompt must not inject RP character persona")
        assertTrue("quickAction" in helperPrompt && "directTask" in helperPrompt, helperPrompt)
        assertTrue("ZERO unprompted self-goals" in helperPrompt, helperPrompt)

        val rpPrompt = prompts.load("brain-system")
        assertTrue("\$CHARACTER" in rpPrompt && "quickAction" in rpPrompt && "[INNER THOUGHT]" in rpPrompt, rpPrompt)

        val diary = "- [adventure] Explored a deep cave (with Steve)"
        val relationships = "  Steve: FRIENDLY (trust: 70/100)"
        assertEquals("", BrainPrompter.formatRpSocialStatus(AgentMode.HELPER, relationships, diary))

        val rpStatus = BrainPrompter.formatRpSocialStatus(AgentMode.RP, relationships, diary)
        assertTrue("=== RECENT MEMORIES (diary) ===" in rpStatus && diary in rpStatus, rpStatus)
        assertTrue("=== PLAYER RELATIONSHIPS" in rpStatus && relationships in rpStatus, rpStatus)
    }

    @Test
    fun helperModeNeedsAddressing() {
        assertEquals(Chattiness.QUIET, ChatPolicy.effectiveChattiness(AgentMode.HELPER, Chattiness.NORMAL))
        assertEquals(Chattiness.QUIET, ChatPolicy.effectiveChattiness(AgentMode.HELPER, Chattiness.QUIET))
        assertEquals(Chattiness.CHATTY, ChatPolicy.effectiveChattiness(AgentMode.HELPER, Chattiness.CHATTY))
        assertEquals(Chattiness.NORMAL, ChatPolicy.effectiveChattiness(AgentMode.RP, Chattiness.NORMAL))

        assertEquals(
            PreemptReason.STOP,
            ChatPolicy.shouldPreemptOnChat(AgentMode.HELPER, ChatAddressing.Route.BRAIN, DecisionService.INTENT_STOP, "stop", busy = true)
        )
        assertEquals(
            PreemptReason.NEW_TASK,
            ChatPolicy.shouldPreemptOnChat(AgentMode.HELPER, ChatAddressing.Route.BRAIN, DecisionService.INTENT_TASK, "come here", busy = true)
        )
        assertEquals(
            PreemptReason.NONE,
            ChatPolicy.shouldPreemptOnChat(AgentMode.RP, ChatAddressing.Route.BRAIN, DecisionService.INTENT_TASK, "come here", busy = true)
        )
        assertEquals(
            PreemptReason.STOP,
            ChatPolicy.shouldPreemptOnChat(AgentMode.HELPER, ChatAddressing.Route.BRAIN, null, "Andy, stop!", busy = true, botNames = setOf("Andy"))
        )
        assertEquals(
            PreemptReason.STOP,
            ChatPolicy.shouldPreemptOnChat(AgentMode.RP, ChatAddressing.Route.BRAIN, null, "Andy, stop!", busy = true, botNames = setOf("Andy"))
        )
        assertEquals(
            PreemptReason.NONE,
            ChatPolicy.shouldPreemptOnChat(AgentMode.RP, ChatAddressing.Route.BRAIN_MAYBE, DecisionService.INTENT_STOP, "Bob stop!", busy = true)
        )
        assertEquals(
            PreemptReason.NONE,
            ChatPolicy.shouldPreemptOnChat(AgentMode.HELPER, ChatAddressing.Route.BRAIN, null, "don't stop mining yet", busy = true, botNames = setOf("Andy"))
        )

        val rpDefault = BehaviorConfig(agentMode = AgentMode.RP, rpRewrite = false, rpAgent = true)
        assertFalse(ChatPolicy.shouldRewriteWithRp(rpDefault, fromTask = false, rpAgentEnabled = true), "Brain speaks directly by default")
        assertTrue(ChatPolicy.shouldRewriteWithRp(rpDefault, fromTask = true, rpAgentEnabled = true), "Legacy Task chatter stays intact")

        val rpLegacyRewrite = BehaviorConfig(agentMode = AgentMode.RP, rpRewrite = true, rpAgent = true)
        assertTrue(ChatPolicy.shouldRewriteWithRp(rpLegacyRewrite, fromTask = false, rpAgentEnabled = true))

        val helperCfg = BehaviorConfig(agentMode = AgentMode.HELPER, rpRewrite = true, rpAgent = true)
        assertFalse(ChatPolicy.shouldRewriteWithRp(helperCfg, fromTask = false, rpAgentEnabled = true))
        assertFalse(ChatPolicy.shouldRewriteWithRp(helperCfg, fromTask = true, rpAgentEnabled = true))
    }

    @Test
    fun botStateKeepsEpisodicMemory() {
        val diary = EpisodicMemory().apply {
            record("milestone", "Built a cozy mountain cabin with Alice", players = listOf("Alice"), salience = 5, timestampMs = 1234L, id = "ep1")
        }
        val v6 = BotStateData(
            version = 6,
            name = "Andy",
            memoryBank = buildJsonObject {},
            brainSummary = "Building base",
            episodicMemory = diary.toJson(),
            lastSaved = "2026-12-06T00:00:00Z"
        )
        val encoded = FileJson.encodeToString(BotStateData.serializer(), v6)
        val decoded = FileJson.decodeFromString(BotStateData.serializer(), encoded)
        assertEquals(6, decoded.version)
        assertNotNull(decoded.episodicMemory)

        val restored = EpisodicMemory().apply { loadFromJson(decoded.episodicMemory!!) }
        assertEquals("Built a cozy mountain cabin with Alice", restored.recent(1).single().summary)

        val legacyV5 = """
            {
              "version": 5,
              "name": "Andy",
              "memoryBank": {},
              "brainSummary": "Earlier summary",
              "lastSaved": "2026-12-06T00:00:00Z"
            }
        """.trimIndent()
        val decodedV5 = FileJson.decodeFromString(BotStateData.serializer(), legacyV5)
        assertNull(decodedV5.episodicMemory)
        assertEquals("Earlier summary", decodedV5.brainSummary)

        val legacyV4 = """
            {
              "version": 4,
              "name": "Andy",
              "memoryBank": {},
              "lastSaved": "2026-12-06T00:00:00Z"
            }
        """.trimIndent()
        val decodedV4 = FileJson.decodeFromString(BotStateData.serializer(), legacyV4)
        assertNull(decodedV4.brainSummary)
        assertNull(decodedV4.episodicMemory)
    }

    @Test
    fun recallShowsMemoriesInRpMode() {
        val bank = MemoryBank().apply {
            remember("base", BlockPos(10, 64, -5))
            remember("ore_tip", "iron cave to the north")
        }
        val episodic = EpisodicMemory().apply {
            record("adventure", "Found a fortress in the nether with Bob", players = listOf("Bob"), salience = 5)
        }

        val hit = RecallTool.formatSearch("fortress", bank, episodic)
        assertTrue("Memories:" in hit && "Found a fortress in the nether with Bob (with Bob)" in hit, hit)
        assertEquals("No memory found for 'fortress'", RecallTool.formatSearch("fortress", bank, null))

        val listed = RecallTool.formatAll(emptyList(), bank, episodic)
        assertTrue("Waypoints:" in listed && "base (memory): (10, 64, -5)" in listed, listed)
        assertTrue("Notes:" in listed && "ore_tip: iron cave to the north" in listed, listed)
        assertTrue("Memories:" in listed && "Found a fortress in the nether with Bob" in listed, listed)

        val helperListed = RecallTool.formatAll(emptyList(), bank, null)
        assertFalse("Memories:" in helperListed || "fortress" in helperListed, helperListed)

        assertEquals("No memory found for 'unicorn'", RecallTool.formatSearch("unicorn", bank, episodic))
    }

    @Test
    fun settingsUpdateHandlesModeFields() {
        val config = MindcraftConfig()
        val view = SettingsUpdate.view(config, ConfigRefs.NONE)
        val behaviorView = view["behavior"]!!.jsonObject
        assertEquals("rp", behaviorView["agentMode"]!!.jsonPrimitive.content)
        assertEquals("true", behaviorView["fastMacros"]!!.jsonPrimitive.content)
        assertEquals("true", behaviorView["socialFrontEnd"]!!.jsonPrimitive.content)
        assertEquals("true", behaviorView["autonomousDrives"]!!.jsonPrimitive.content)
        assertEquals("true", behaviorView["reflectorEnabled"]!!.jsonPrimitive.content)
        assertEquals("false", behaviorView["rpRewrite"]!!.jsonPrimitive.content)

        val patch = FileJson.parseToJsonElement(
            """{"behavior": {"agentMode": "HELPER", "fastMacros": false, "socialFrontEnd": false, "autonomousDrives": false, "reflectorEnabled": false, "rpRewrite": true}}"""
        ).jsonObject
        val applied = SettingsUpdate.apply(config, ConfigRefs.NONE, patch)
        assertEquals(setOf("behavior"), applied.changed)
        assertEquals(AgentMode.HELPER, applied.config.behavior.agentMode)
        assertFalse(applied.config.behavior.fastMacros)
        assertFalse(applied.config.behavior.socialFrontEnd)
        assertFalse(applied.config.behavior.autonomousDrives)
        assertFalse(applied.config.behavior.reflectorEnabled)
        assertTrue(applied.config.behavior.rpRewrite)
        assertFalse(applied.config.behavior.effectiveRpRewrite)

        val invalidMode = FileJson.parseToJsonElement("""{"behavior": {"agentMode": "chaos"}}""").jsonObject
        val err1 = assertThrows<SettingsUpdate.Invalid> { SettingsUpdate.apply(config, ConfigRefs.NONE, invalidMode) }
        assertTrue("behavior.agentMode" in err1.message!!, err1.message)

        val unknownField = FileJson.parseToJsonElement("""{"behavior": {"bogus": true}}""").jsonObject
        val err2 = assertThrows<SettingsUpdate.Invalid> { SettingsUpdate.apply(config, ConfigRefs.NONE, unknownField) }
        assertTrue("unknown field 'bogus'" in err2.message!!, err2.message)
    }
}
