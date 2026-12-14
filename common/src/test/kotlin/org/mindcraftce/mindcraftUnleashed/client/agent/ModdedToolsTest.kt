package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.config.SettingsUpdate
import org.mindcraftce.mindcraftUnleashed.client.knowledge.GapRecorder
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchBot
import org.mindcraftce.mindcraftUnleashed.client.persistence.SavedActionStore
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackToolSpec
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.SaveSkillTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.BlockCategory
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.FindToolsTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.InspectNetworkTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.KnowledgeTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.NetworkCell
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ScanAreaTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ScanClearance
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ScannedBlock
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.UseToolTool
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.agent.EndedDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.ModelRouter
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import java.nio.file.Path
import kotlin.io.path.writeText

class ModdedToolsTest {

    @TempDir
    lateinit var tempDir: Path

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
    fun scanAreaOutput() {
        val blocks = listOf(
            ScannedBlock(10, 64, 12, "samplemod:crusher", mapOf("facing" to "north", "lit" to "false", "powered" to "false", "extra" to "ignored"), ScanAreaTool.classifyBlock("samplemod:crusher", hasBlockEntity = true), hasBlockEntity = true),
            ScannedBlock(11, 64, 10, "chest", mapOf("facing" to "west", "waterlogged" to "false"), ScanAreaTool.classifyBlock("chest", hasBlockEntity = true), hasBlockEntity = true),
            ScannedBlock(9, 63, 10, "lava", mapOf("level" to "0"), ScanAreaTool.classifyBlock("lava", hasBlockEntity = false, isFluid = true), hasBlockEntity = false),
            ScannedBlock(10, 64, 15, "oak_slab", mapOf("waterlogged" to "true", "half" to "bottom"), BlockCategory.OTHER, hasBlockEntity = false),
            ScannedBlock(12, 64, 10, "stone", emptyMap(), BlockCategory.OTHER, hasBlockEntity = false),
            ScannedBlock(13, 64, 10, "iron_ore", emptyMap(), BlockCategory.OTHER, hasBlockEntity = false)
        )
        val clearance = ScanClearance(
            groundId = "stone",
            feetId = "air",
            headId = "air",
            overheadAir = 4,
            openSky = false,
            dropoffs = listOf("east (5+m)"),
            nearVoid = false
        )

        val all = ScanAreaTool.formatScan(10, 64, 10, "north", 6, "all", blocks, clearance)
        assertTrue("Scan around (10, 64, 10) facing north (radius=6, filter=all):" in all, all)
        assertTrue("Clearance: ground=stone, feet=air, head=air, overhead=4m air above head" in all, all)
        assertTrue("Hazards: lava at (9, 63, 10)" in all && "dropoff: east (5+m)" in all, all)
        assertTrue("samplemod:crusher [be] [facing=north, lit=false, powered=false]" in all, all)
        assertFalse("extra=ignored" in all, all)
        assertFalse("waterlogged=false" in all, all)
        assertFalse("stone" in all.substringAfter("Notable blocks"), all)

        val moddedOnly = ScanAreaTool.formatScan(10, 64, 10, "north", 6, "modded", blocks)
        assertTrue("samplemod:crusher" in moddedOnly, moddedOnly)
        assertFalse("chest" in moddedOnly, moddedOnly)

        val containers = ScanAreaTool.formatScan(10, 64, 10, "north", 6, "containers", blocks)
        assertTrue("chest" in containers, containers)
        assertFalse("samplemod:crusher" in containers, containers)

        val fluids = ScanAreaTool.formatScan(10, 64, 10, "north", 6, "fluids", blocks)
        assertTrue("oak_slab" in fluids && "waterlogged=true" in fluids, fluids)
        assertTrue("lava" in fluids, fluids)

        val oreFilter = ScanAreaTool.formatScan(10, 64, 10, "north", 6, "ore", blocks)
        assertTrue("iron_ore" in oreFilter, oreFilter)
        assertFalse("chest" in oreFilter, oreFilter)

        val many = (1..60).map { i ->
            ScannedBlock(10 + i, 64, 10, "samplemod:machine_$i", mapOf("facing" to "north", "lit" to "true"), BlockCategory.MACHINE, hasBlockEntity = true)
        }
        val capped = ScanAreaTool.formatScan(10, 64, 10, "north", 12, "all", many)
        assertTrue("... (+" in capped, capped)
        assertTrue(capped.length <= ScanAreaTool.MAX_CHARS + 64, "length=${capped.length}")
    }

    @Test
    fun inspectNetworkTracesNetwork() {
        val grid = mapOf(
            Triple(0, 64, 0) to NetworkCell("samplemod:generator", mapOf("lit" to "true"), hasBlockEntity = true),
            Triple(1, 64, 0) to NetworkCell("samplemod:energy_cable", mapOf("powered" to "true")),
            Triple(2, 64, 0) to NetworkCell("samplemod:energy_cable", mapOf("powered" to "false")),
            Triple(2, 65, 0) to NetworkCell("samplemod:crusher", mapOf("powered" to "false", "lit" to "false"), hasBlockEntity = true),
            Triple(3, 64, 0) to NetworkCell("chest", hasBlockEntity = true),
            Triple(1, 63, 0) to NetworkCell("stone"),
            Triple(1, 64, 1) to NetworkCell("othermod:pipe", mapOf("facing" to "north"))
        )

        val fullWalk = InspectNetworkTool.walkNetwork(0, 64, 0, maxNodes = 32, sameModOnly = false) { x, y, z -> grid[Triple(x, y, z)] }
        assertEquals(6, fullWalk.nodes.size, "Should walk generator, cables, crusher, chest, othermod:pipe but skip stone")
        assertFalse(fullWalk.truncated)
        assertTrue(fullWalk.nodes.none { it.id == "stone" })

        val cable1 = fullWalk.nodes.first { it.x == 1 && it.y == 64 && it.z == 0 }
        assertEquals(listOf("S", "E", "W"), cable1.edges)
        val cable2 = fullWalk.nodes.first { it.x == 2 && it.y == 64 && it.z == 0 }
        assertEquals(listOf("E", "W", "U"), cable2.edges)

        val formatted = InspectNetworkTool.formatNetwork(fullWalk)
        assertTrue("6 node(s)" in formatted, formatted)
        assertTrue("Endpoints/machines:" in formatted && "samplemod:crusher (2, 65, 0)" in formatted && "chest (3, 64, 0)" in formatted, formatted)
        assertTrue("Diagnostics (unpowered/unlit):" in formatted && "powered=false, lit=false" in formatted, formatted)

        val sameMod = InspectNetworkTool.walkNetwork(0, 64, 0, maxNodes = 32, sameModOnly = true) { x, y, z -> grid[Triple(x, y, z)] }
        assertEquals(4, sameMod.nodes.size)
        assertTrue(sameMod.nodes.all { it.id.startsWith("samplemod:") })
        assertTrue("[sameModOnly]" in InspectNetworkTool.formatNetwork(sameMod))

        val capped = InspectNetworkTool.walkNetwork(0, 64, 0, maxNodes = 2, sameModOnly = false) { x, y, z -> grid[Triple(x, y, z)] }
        assertEquals(2, capped.nodes.size)
        assertTrue(capped.truncated)
        assertTrue("capped at 2" in InspectNetworkTool.formatNetwork(capped))

        val airWalk = InspectNetworkTool.walkNetwork(99, 64, 99) { _, _, _ -> NetworkCell("air", isAir = true) }
        assertNull(airWalk.originId)
        assertTrue("is air or unloaded" in InspectNetworkTool.formatNetwork(airWalk))
    }

    @Test
    fun testModdedToolsAreRegistered() = runBlocking {
        ToolRegistry.registerDefaults()
        val core = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = true)

        for (name in listOf("scanArea", "inspectNetwork", "pauseGoal", "resumeGoal")) {
            assertFalse(name in core, "'$name' must NOT bloat CoreTools.frozenCoreTools")
            assertNotNull(ToolRegistry.get(name), "'$name' must be registered in ToolRegistry")
            assertNotNull(BrainToolRegistry.get(name), "'$name' must be registered in BrainToolRegistry")
        }

        val found = FindToolsTool.search(ToolRegistry.all(), core, ToolGrants.BRAIN_OWNED, query = "network")
        assertTrue("inspectNetwork" in found, found)
        val foundScan = FindToolsTool.search(ToolRegistry.all(), core, ToolGrants.BRAIN_OWNED, query = "scanArea")
        assertTrue("scanArea" in foundScan, foundScan)

        val directive = TaskDirective("check machines")
        val deniedPause = UseToolTool.dispatch("pauseGoal", "{}", directive, ToolRegistry::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, deniedPause.status)
        assertEquals(ToolCodes.NOT_GRANTED, deniedPause.code)
    }

    @Test
    fun researchResultsResumeParkedGoals() {
        val goals = GoalManager()
        val gById = goals.addGoal("Use modded smelter")
        val gByMod = goals.addGoal("Craft modded alloy")
        val gByQuestion = goals.addGoal("Configure pressure valve")
        val gOther = goals.addGoal("Unrelated paused goal")

        goals.pauseGoal(gById.id, waitingOn = "gap:g42")
        goals.pauseGoal(gByMod.id, waitingOn = "mod:samplemod")
        goals.pauseGoal(gByQuestion.id, waitingOn = "q17")
        goals.pauseGoal(gOther.id, waitingOn = "g99")

        val gapResumed = GapRecorder.unparkGoalsForGap(goals, "g42", "samplemod")
        assertEquals(setOf(gById.id, gByMod.id), gapResumed.map { it.id }.toSet())
        assertEquals(GoalStatus.ACTIVE, goals.getGoal(gById.id)?.status)
        assertEquals(GoalStatus.ACTIVE, goals.getGoal(gByMod.id)?.status)
        assertEquals(GoalStatus.PAUSED, goals.getGoal(gOther.id)?.status)

        val gapMsg = GapRecorder.formatFixedEvent("samplemod", "screen samplemod:smelter", 3, "", "added handler", gapResumed)
        assertTrue("Resumed paused goal(s):" in gapMsg && gById.id in gapMsg && gByMod.id in gapMsg, gapMsg)

        val qResumed = ResearchBot.unparkGoalsForAnswer(goals, "q17")
        assertEquals(listOf(gByQuestion.id), qResumed.map { it.id })
        assertEquals(GoalStatus.ACTIVE, goals.getGoal(gByQuestion.id)?.status)

        val qMsg = ResearchBot.formatAnswerEvent("q17", "How does pressure valve work?", "Apply redstone to stop flow.", qResumed)
        assertTrue("Resumed paused goal(s): [${gByQuestion.id}] Configure pressure valve" in qMsg, qMsg)
    }

    @Test
    fun knowledgeAnswersListMatchingTools() {
        val packTools = listOf(
            PackTool("samplemod", PackToolSpec("sampleCrush", "Crush raw ore in samplemod crusher", listOf(ToolParameter("ore", "string", "ore id")))),
            PackTool("samplemod" + ModPack.AUTO_SUFFIX, PackToolSpec("samplePowerCheck", "Check cable energy flow", emptyList())),
            PackTool("othermod", PackToolSpec("otherHarvest", "Harvest crops", emptyList()))
        )
        val skills = listOf(
            SavedActionData("crushBatch", "Batch crush ores with samplemod machine", emptyList(), "\"ok\"", tags = listOf("crusher", "automation"), mod = "samplemod"),
            SavedActionData("unrelatedSkill", "Build a bridge", emptyList(), "\"ok\"", tags = listOf("building"))
        )

        val baseAnswer = "Electric Crusher (samplemod:crusher) [samplemod, verified]\nProcesses raw ore into 2 dust."
        val enriched = KnowledgeTool.enrichAnswer(baseAnswer, "crusher", null, packTools, skills)
        assertTrue("=== MATCHING MOD TOOLS & SKILLS (invoke via useTool) ===" in enriched, enriched)
        assertTrue("sampleCrush(ore: string) [mod: samplemod]" in enriched, enriched)
        assertTrue("samplePowerCheck() [mod: samplemod+auto]" in enriched, enriched)
        assertTrue("crushBatch() [skill, mod: samplemod]" in enriched, enriched)
        assertFalse("otherHarvest" in enriched, enriched)
        assertFalse("unrelatedSkill" in enriched, enriched)

        val disabled = "The mod knowledge is off (knowledge.enabled)."
        assertEquals(disabled, KnowledgeTool.enrichAnswer(disabled, "crusher", null, packTools, skills))
        assertEquals("Error: failed", KnowledgeTool.enrichAnswer("Error: failed", "crusher", null, packTools, skills))

        val manyTools = (1..10).map { i ->
            PackTool("samplemod", PackToolSpec("sampleTool$i", "Tool $i for samplemod", emptyList()))
        }
        val capped = KnowledgeTool.enrichAnswer(baseAnswer, "samplemod", "samplemod", manyTools, emptyList())
        val listedLines = capped.substringAfter("=== MATCHING MOD TOOLS & SKILLS (invoke via useTool) ===").trim().lines()
        assertEquals(6, listedLines.size, capped)
    }

    @Test
    fun savedActionsTrackHealth() {
        val file = tempDir.resolve("saved-actions.json")
        file.writeText(
            """[{"name":"legacyTorch","description":"Place torches in tunnel","parameters":[],"code":"\"ok\"","timeoutSeconds":10}]"""
        )
        val registered = LinkedHashMap<String, SavedActionTool>()
        val store = SavedActionStore({ file }) { registered[it.name] = it }
        store.loadAndRegister()

        val loaded = store.get("legacyTorch")
        assertNotNull(loaded)
        assertEquals(emptyList<String>(), loaded!!.tags)
        assertNull(loaded.mod)
        assertFalse(loaded.isDegraded)

        assertEquals(ToolStatus.FAILED, SavedActionTool.toToolResult("Script error: boom").status)
        assertEquals(ToolCodes.ACTION_TIMEOUT, SavedActionTool.toToolResult("Script timed out after 30000ms").code)
        assertEquals(ToolStatus.BLOCKED, SavedActionTool.toToolResult("Blocker: missing fuel").status)
        assertEquals(ToolStatus.OK, SavedActionTool.toToolResult("Placed 8 torches").status)
        assertEquals(ToolStatus.OK, SavedActionTool.toToolResult("Done\n--- log ---\n  Blocker: old retry").status)
        assertEquals(ToolStatus.OK, SavedActionTool.toToolResult("Errors found: 0").status)
        assertEquals(ToolStatus.FAILED, SavedActionTool.toToolResult("error: subskill failed").status)

        assertEquals(listOf("mining", "ore"), SaveSkillTool.parseTags("""["Mining", "ore"]"""))
        assertEquals(listOf("mining", "ore"), SaveSkillTool.parseTagsArg(mapOf("tags" to listOf("Mining", "ore"))))

        store.save(SavedActionData("autoCrush", "Feed ores into crusher", emptyList(), "\"ok\"", tags = SaveSkillTool.parseTags("Ore, Crusher, ore"), mod = "samplemod"))
        store.save(SavedActionData("healthyCrush", "Reliable ore crusher loop", emptyList(), "\"ok\"", tags = listOf("crusher"), mod = "samplemod"))

        assertEquals(listOf("ore", "crusher"), store.get("autoCrush")!!.tags)

        store.recordOutcome("healthyCrush", succeeded = true, nowMs = 100L)
        store.recordOutcome("autoCrush", succeeded = false, error = "Script error: slot empty", nowMs = 101L)
        store.recordOutcome("autoCrush", succeeded = false, error = "Script error: slot empty", nowMs = 102L)
        assertFalse(store.get("autoCrush")!!.isDegraded)

        val thirdFail = store.recordOutcome("autoCrush", succeeded = false, error = "Script error: container missing", nowMs = 103L)!!
        assertTrue(thirdFail.isDegraded)
        assertEquals(3, thirdFail.consecutiveFailures)
        assertEquals(listOf("autoCrush"), store.degraded().map { it.name })
        assertEquals(3, registered["autoCrush"]!!.data.consecutiveFailures)

        val decorated = SavedActionTool.decorateResult(ToolResult.failed("Script error: container missing", ToolCodes.ERROR), thirdFail)
        assertTrue("[SKILL HEALTH WARNING: 'autoCrush' has failed 3x in a row" in decorated.text, decorated.text)

        val ranked = store.search("crusher", modFilter = "samplemod")
        assertEquals(listOf("healthyCrush", "autoCrush"), ranked.map { it.name })

        val modSearch = FindToolsTool.search(
            tools = registered.values,
            coreToolNames = emptySet(),
            mod = "samplemod",
            savedActionOf = store::get
        )
        assertTrue("healthyCrush()" in modSearch && "[1/1 ok]" in modSearch && "[tags: crusher]" in modSearch, modSearch)
        assertTrue("autoCrush()" in modSearch && "[DEGRADED: 3x consecutive failures" in modSearch && "container missing" in modSearch, modSearch)
        assertFalse("legacyTorch" in modSearch, modSearch)

        val recovered = store.recordOutcome("autoCrush", succeeded = true, nowMs = 200L)!!
        assertFalse(recovered.isDegraded)
        assertEquals(0, recovered.consecutiveFailures)
        assertNull(recovered.lastError)
        assertEquals(1, recovered.successCount)
        assertEquals(3, recovered.failCount)

        val reloadedStore = SavedActionStore({ file }) {}
        reloadedStore.loadAndRegister()
        assertEquals(1, reloadedStore.get("autoCrush")!!.successCount)
        assertEquals(3, reloadedStore.get("autoCrush")!!.failCount)
    }

    @Test
    fun modelEscalationHints() {
        val router = ModelRouter(
            ModelSelectionConfig(
                enabled = true,
                defaultTaskModel = "fast",
                models = listOf(
                    ModelChoiceConfig("fast", LlmConfig(provider = "p", model = "m-fast"), mapOf("intelligence" to 4, "knowledge" to 4, "cost" to 10)),
                    ModelChoiceConfig("smart", LlmConfig(provider = "p", model = "m-smart"), mapOf("intelligence" to 9, "knowledge" to 9, "cost" to 3))
                )
            ),
            LlmConfig(provider = "p", model = "m-fast"),
            stubClient("fallback")
        ) { stubClient(it.model) }

        val dir = TaskDirective("Build modded smelter line")
        val nowMs = 10_000L
        val blockedEnded = EndedDirective(dir, "blocked", nowMs - 1_000L)

        val hint = TaskEscalation.escalationHintFor(null, blockedEnded, repeatedToolWarning = false, lastBlockedReason = "mod script failed", router = router, nowMs = nowMs)
        assertNotNull(hint)
        assertTrue("model=\"smart\"" in hint!!, hint)
        assertNull(TaskEscalation.escalationHintFor(null, blockedEnded, repeatedToolWarning = false, lastBlockedReason = "mod script failed", router = router, nowMs = nowMs + 10 * 60_000L))

        router.recordOutcome(dir.objective, "fast", succeeded = false)
        val (unchanged, noNote) = TaskEscalation.resolveAutoEscalation(false, dir, dir, "blocked", "mod script failed", router)
        assertNull(unchanged.modelId)
        assertNull(noNote)

        val (upgraded, note) = TaskEscalation.resolveAutoEscalation(true, dir, dir, "blocked", "mod script failed", router)
        assertEquals("smart", upgraded.modelId)
        assertNotNull(note)
        assertTrue("auto-escalated Task model to 'smart'" in note!!, note)

        router.recordOutcome(dir.objective, "smart", succeeded = false)
        val (pinned, pinnedNote) = TaskEscalation.resolveAutoEscalation(true, dir, upgraded, "blocked", "mod script failed", router)
        assertEquals("smart", pinned.modelId)
        assertNull(pinnedNote)

        assertEquals(BlockCategory.MACHINE, ScanAreaTool.classifyBlock("samplemod:wind_turbine", hasBlockEntity = true))
        assertEquals(BlockCategory.MACHINE, ScanAreaTool.classifyBlock("samplemod:combiner", hasBlockEntity = true))
        assertEquals(BlockCategory.OTHER, ScanAreaTool.classifyBlock("pumpkin", hasBlockEntity = false))
        assertEquals(BlockCategory.OTHER, ScanAreaTool.classifyBlock("dead_bush", hasBlockEntity = false))
        assertEquals(BlockCategory.OTHER, ScanAreaTool.classifyBlock("tube_coral", hasBlockEntity = false))
        assertFalse(InspectNetworkTool.isNetworkBlock(NetworkCell("redstone_ore")))
        assertFalse(InspectNetworkTool.isNetworkBlock(NetworkCell("samplemod:cut_stone")))
        assertTrue(InspectNetworkTool.walkNetwork(0, 64, 0) { _, _, _ -> NetworkCell("stone") }.nodes.isEmpty())

        val unrelatedSkill = SavedActionData("goToBase", "Walk to base in minecraft", emptyList(), "\"ok\"")
        val noLeak = KnowledgeTool.enrichAnswer("Nothing matched.", "how to do minecraft:furnace", null, emptyList(), listOf(unrelatedSkill))
        assertFalse("goToBase" in noLeak, noLeak)

        val explicit = dir.copy(modelId = "fast")
        val (kept, keptNote) = TaskEscalation.resolveAutoEscalation(true, explicit, dir, "blocked", "mod script failed", router)
        assertEquals("fast", kept.modelId)
        assertNull(keptNote)

        val cfg = MindcraftConfig()
        val view = SettingsUpdate.view(cfg, ConfigRefs.NONE)
        assertEquals("false", view["behavior"]!!.jsonObject["autoEscalateTaskModel"]!!.jsonPrimitive.content)
        val applied = SettingsUpdate.apply(
            cfg,
            ConfigRefs.NONE,
            FileJson.parseToJsonElement("""{"behavior": {"autoEscalateTaskModel": true}}""").jsonObject
        )
        assertTrue(applied.config.behavior.autoEscalateTaskModel)

        val prompts = PromptFiles(tempDir.resolve("prompts"))
        val rpPrompt = prompts.load("brain-system")
        val helperPrompt = prompts.load("brain-helper")
        for (p in listOf(rpPrompt, helperPrompt)) {
            assertTrue("scanArea" in p && "inspectNetwork" in p && "pauseGoal" in p && "resumeGoal" in p, p)
        }
    }
}
