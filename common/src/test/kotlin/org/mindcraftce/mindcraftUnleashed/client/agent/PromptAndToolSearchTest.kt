package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackToolSpec
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.FindToolsTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.ScriptApiTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.UseToolTool
import org.mindcraftce.mindcraftUnleashed.client.world.BotState
import org.mindcraftce.mindcraftUnleashed.client.world.EntityInfo
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import java.nio.file.Path

class PromptAndToolSearchTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun taskSystemPromptIsFixed() {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        ToolRegistry.registerDefaults()

        val withScripts = Prompter.formatDirectiveSystemPrompt(
            botName = "Andy",
            navigationTips = prompts.load("navigation-tips"),
            safety = prompts.load("safety"),
            taskRules = prompts.load("task-rules"),
            toolDocs = ToolRegistry.nativeDocString(directiveMode = true),
            scriptAvailable = true,
            llmConfig = LlmConfig(reasoningEffort = "high")
        )
        val withoutScripts = Prompter.formatDirectiveSystemPrompt(
            botName = "Andy",
            navigationTips = prompts.load("navigation-tips"),
            safety = prompts.load("safety"),
            taskRules = prompts.load("task-rules"),
            toolDocs = ToolRegistry.nativeDocString(directiveMode = true),
            scriptAvailable = false,
            llmConfig = LlmConfig(reasoningEffort = "high")
        )

        val dynamicSkill = SavedActionTool(SavedActionData("customSmelt", "Smelt fast", emptyList(), "\"ok\""))
        ToolRegistry.register(dynamicSkill)
        try {
            val afterSkill = Prompter.formatDirectiveSystemPrompt(
                botName = "Andy",
                navigationTips = prompts.load("navigation-tips"),
                safety = prompts.load("safety"),
                taskRules = prompts.load("task-rules"),
                toolDocs = ToolRegistry.nativeDocString(directiveMode = true),
                scriptAvailable = true,
                llmConfig = LlmConfig(reasoningEffort = "high")
            )
            assertEquals(withScripts, afterSkill)
        } finally {
            ToolRegistry.unregister("customSmelt")
        }

        assertTrue(Prompter.DIRECTIVE_SCRIPTING_CONTRACT.length in 700..1_300,
            "Scripting contract length=${Prompter.DIRECTIVE_SCRIPTING_CONTRACT.length}")
        assertTrue("scriptApi(" in withScripts)
        assertTrue("findTools(" in withScripts && "useTool(" in withScripts)
        assertFalse("ALL TOOL NAMES" in withScripts)
        assertFalse("barterPiglins" in withScripts)
        assertFalse("Plain prose with no tool call is also sent to chat" in withScripts)
        assertFalse("mods.findItems" in withoutScripts, "mods.findItems must not appear when scripting is disabled")
        assertFalse("scriptApi(" in withoutScripts)
        assertTrue(withScripts.length < prompts.load("coding").length, "system prompt should be far smaller than the coding reference")
    }

    @Test
    fun localGemmaWorkerKeepsLiveStateAndSafetyGuidanceWithoutRequestingReasoning() {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        val gemma = LlmConfig(provider = "local", model = "gemma4-it:12b", reasoningEffort = "none")
        fun prompt(config: LlmConfig) = Prompter.formatDirectiveSystemPrompt(
            botName = "Andy",
            navigationTips = "custom navigation",
            safety = "custom safety",
            taskRules = prompts.load("task-rules"),
            toolDocs = ToolRegistry.nativeDocString(directiveMode = true),
            scriptAvailable = false,
            llmConfig = config
        )

        val compact = prompt(gemma)
        val regular = prompt(gemma.copy(provider = "openrouter"))
        assertTrue(compact.length < regular.length)
        assertFalse("<think>" in compact)
        assertTrue("<think>" in regular)
        assertTrue("CURRENT STATE" in compact && "custom navigation" in compact && "custom safety" in compact)
        assertTrue(prompts.load("task-rules") in compact)
        assertTrue("travelToDimension requires Brain authorization" in compact)
        assertTrue("findTools(" in compact && "useTool(" in compact && "container" in compact)
    }

    @Test
    fun localGemmaWorkerCanDiscoverAndRunDeferredTools() = runBlocking {
        ToolRegistry.registerDefaults()
        val gemma = LlmConfig(provider = "local", model = "gemma4-it:12b", reasoningEffort = "none")
        fun core(config: LlmConfig?) = CoreTools.workerTools(config, scriptAvailable = true, includeCaptureView = true)
        val regular = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = true)
        assertEquals(regular, core(null))
        assertEquals(regular, core(gemma.copy(provider = "openrouter")))
        assertEquals(regular, core(gemma.copy(model = "other")))
        assertEquals(regular, core(gemma.copy(nativeToolCalls = false)))

        val compact = core(gemma)
        val advertised = ToolRegistry.toSchemas(compact).map { it.function.name }.toSet()
        val deferred = setOf("activateBlock", "container", "farm", "followPlayer")
        assertTrue("huntEntity" in advertised)
        assertEquals(regular - deferred, advertised)
        for (name in deferred) {
            val result = FindToolsTool.search(ToolRegistry.all(), compact, ToolGrants.BRAIN_OWNED, query = name)
            assertTrue("- $name(" in result, result)
        }
        val dispatched = UseToolTool.dispatch(
            "container", """{"action":"open","x":1,"y":64,"z":2}""",
            TaskDirective("Check my chest"), ToolRegistry::get
        ) { tool, args ->
            assertEquals("container", tool.name)
            assertEquals("open", args["action"])
            ToolResult.ok("Chest opened")
        }
        assertTrue(dispatched.succeeded, dispatched.text)
    }

    @Test
    fun directiveMessageCarriesObjective() {
        ToolRegistry.registerDefaults()
        val directive = TaskDirective(
            objective = "Buy 6 bread from a villager",
            directive = "Keep at least 2 emeralds",
            briefing = "Farmer villagers trade emeralds for bread.",
            allowedTools = setOf("trade", "travelToDimension")
        )
        val extras = listOfNotNull(ToolRegistry.get("trade"), ToolRegistry.get("travelToDimension"))
        val msg = Prompter.formatDirectiveMessage(directive, extras)

        assertTrue(msg.startsWith("=== YOUR CURRENT TASK (assigned by the Brain) ==="), msg)
        assertTrue("Buy 6 bread from a villager" in msg, msg)
        assertTrue("Approach / constraints: Keep at least 2 emeralds" in msg, msg)
        assertTrue("Farmer villagers trade emeralds for bread." in msg, msg)
        assertTrue("Pre-authorized extra tools" in msg && "useTool(" in msg, msg)
        assertTrue("trade(" in msg && "travelToDimension(" in msg, msg)
        assertFalse("!trade(" in msg || "!travelToDimension(" in msg, msg)
    }

    @Test
    fun brainSystemPromptDoesNotChange() {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        var packKnowledge = ""
        var packOverview = ""
        var cardLine = ""

        val library = KnowledgeLibrary(
            promptFiles = prompts,
            gameDir = tempDir.resolve("game"),
            packKnowledge = { packKnowledge },
            packOverview = { packOverview },
            maxPackChars = { 4000 },
            cardsLine = { cardLine }
        )

        val beforeKnowledge = library.toText()
        val beforeSystem = BrainPrompter.formatSystemPrompt(
            template = prompts.load("brain-system").replace("\$NAME", "Andy").replace("\$CHARACTER", "Friendly explorer"),
            brainToolDocs = "Act through native tool calls only.",
            modelSelectionDocs = null,
            staticKnowledge = beforeKnowledge
        )
        assertEquals("", library.dynamicCatalogText(emptyList()))
        assertFalse("NAVIGATION / TOOL TIPS" in beforeKnowledge)
        assertTrue("RESOURCE GATHERING CHAINS" in beforeKnowledge)

        packKnowledge = "## sample_mod\nFull long mod guide..."
        packOverview = "## sample_mod\nCompact summary\nTopics: Power; Machines"
        cardLine = "Knowledge cards (look up with knowledge(query); the Task has the tool too): sample_mod (4)"
        ToolRegistry.register(SavedActionTool(SavedActionData("autoWall", "Build wall", emptyList(), "\"ok\"")))
        try {
            val afterKnowledge = library.toText()
            val afterSystem = BrainPrompter.formatSystemPrompt(
                template = prompts.load("brain-system").replace("\$NAME", "Andy").replace("\$CHARACTER", "Friendly explorer"),
                brainToolDocs = "Act through native tool calls only.",
                modelSelectionDocs = null,
                staticKnowledge = afterKnowledge
            )
            assertEquals(beforeKnowledge, afterKnowledge)
            assertEquals(beforeSystem, afterSystem)
            assertFalse("autoWall" in afterSystem)
            assertFalse("sample_mod (4)" in afterSystem)

            val catalog = library.dynamicCatalogText(listOf("autoWall"))
            assertTrue("sample_mod" in catalog, catalog)
            assertTrue("sample_mod (4)" in catalog, catalog)
            assertTrue("Saved skills" in catalog && "autoWall" in catalog, catalog)
        } finally {
            ToolRegistry.unregister("autoWall")
        }
    }

    @Test
    fun taskStateSnapshotIsCompact() {
        val blocks = (1..14).associate { i -> "block_$i" to (20 - i) }
        val compactBlocks = BotState.formatCompactNearbyBlocks(blocks, radius = 16, maxTypes = 10)
        assertEquals(1, compactBlocks.lines().size)
        assertTrue(compactBlocks.startsWith("Blocks (16m): block_1 x19"), compactBlocks)
        assertTrue("(+4 more)" in compactBlocks, compactBlocks)

        val memory = MemoryBank().apply {
            remember("base", BlockPos(10, 64, -20))
            remember("ore_note", "iron near cave")
        }
        val snapshot = Prompter.formatStateSnapshot(
            stats = "HP 20/20 | Food 18/20 | Pos (10, 64, -20) overworld/plains | Time day (6000) | clear | survival",
            equipment = "Head: iron_helmet\nMainhand: iron_pickaxe",
            inventory = "oak_log x12, bread x5",
            nearbyBlocks = compactBlocks,
            nearbyEntities = Agent.WorldPulseSnapshot("", "", "", BotState.formatCompactNearby(listOf(
                EntityInfo("Zombie", "zombie", Vec3(14.0, 64.0, -20.0), 20f, 4.0, hostile = true)
            )), emptyPickupRadius = 32).workerNearby(TaskDirective("Get iron armor"), null),
            currentAction = null,
            navStatus = "Navigation: idle",
            goalContext = "get iron armor (your assigned task is one step of this; the Brain owns the larger plan)",
            memory = memory.toCompactText()
        )
        assertTrue("HP 20/20 | Food 18/20" in snapshot, snapshot)
        assertTrue("Equipment: Head: iron_helmet, Mainhand: iron_pickaxe" in snapshot, snapshot)
        assertTrue("Blocks (16m):" in snapshot && "(+4 more)" in snapshot, snapshot)
        assertTrue("Hostiles: zombie (4m)" in snapshot, snapshot)
        assertTrue("No pickup candidates within 32 blocks. Skip collect here." in snapshot, snapshot)
        assertTrue("Action: idle | Navigation: idle" in snapshot, snapshot)
        assertTrue("Waypoints: base (10, 64, -20)" in snapshot, snapshot)
    }

    @Test
    fun findToolsSearches() {
        ToolRegistry.registerDefaults()
        val packHuman = PackTool("sample_mod", PackToolSpec("samplePress", "Press ingots into plates", listOf(
            ToolParameter("ingot", "string", "Ingot id")
        )))
        val packAuto = PackTool("sample_mod" + ModPack.AUTO_SUFFIX, PackToolSpec("sampleWire", "Draw wire from plates", emptyList()))
        val otherPack = PackTool("other_mod", PackToolSpec("otherCrusher", "Crush ores", emptyList()))
        val skill = SavedActionTool(SavedActionData("torchGrid", "Place a torch grid", listOf(
            ToolParameter("spacing", "integer", "Spacing in blocks")
        ), "\"ok\""))

        val tools = ToolRegistry.all() + listOf(packHuman, packAuto, otherPack, skill)
        val core = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = true)
        val hidden = ToolGrants.BRAIN_OWNED

        val catalog = FindToolsTool.search(tools, core, hidden)
        assertTrue("Specialist vanilla tools:" in catalog, catalog)
        assertTrue("Mod pack tools:" in catalog && "[sample_mod]:" in catalog && "[sample_mod+auto]:" in catalog, catalog)
        assertTrue("Saved skills:" in catalog && "torchGrid" in catalog, catalog)
        assertTrue("travelToDimension" in catalog && "[requires Brain grant]" in catalog, catalog)
        assertFalse("  - mine(" in catalog, catalog)
        assertFalse("  - chat(" in catalog, catalog)
        assertFalse("  - setGoal(" in catalog, catalog)

        val pressMatch = FindToolsTool.search(tools, core, hidden, query = "press ingot")
        assertTrue("samplePress" in pressMatch && "[mod: sample_mod]" in pressMatch, pressMatch)
        assertFalse("otherCrusher" in pressMatch, pressMatch)

        val dimMatch = FindToolsTool.search(tools, core, hidden, query = "dimension")
        assertTrue("travelToDimension" in dimMatch && "[requires Brain grant]" in dimMatch, dimMatch)

        val modOnly = FindToolsTool.search(tools, core, hidden, mod = "sample_mod")
        assertTrue("samplePress" in modOnly && "sampleWire" in modOnly, modOnly)
        assertFalse("otherCrusher" in modOnly, modOnly)
        assertFalse("trade(" in modOnly, modOnly)

        val coreHint = FindToolsTool.search(tools, core, hidden, query = "goToYLevel")
        assertTrue("Core tools already in your schema" in coreHint && "goToYLevel" in coreHint, coreHint)
    }

    @Test
    fun testUseToolValidatesCall() = runBlocking {
        val fakeTrade = object : TypedTool {
            override val name = "trade"
            override val description = "Trade with villager"
            override val parameters = listOf(ToolParameter("item", "string", "item"))
            override val isAction = true
            override suspend fun perform(agent: Agent, args: Map<String, Any?>) = ToolResult.ok("unused")
        }
        val fakeTravel = object : TypedTool {
            override val name = "travelToDimension"
            override val description = "Travel dimensions"
            override val parameters = emptyList<ToolParameter>()
            override val isAction = true
            override suspend fun perform(agent: Agent, args: Map<String, Any?>) = ToolResult.ok("unused")
        }
        val fakeChat = object : TypedTool {
            override val name = "chat"
            override val description = "Send chat"
            override val parameters = listOf(ToolParameter("message", "string", "msg"))
            override val isAction = false
            override suspend fun perform(agent: Agent, args: Map<String, Any?>) = ToolResult.ok("unused")
        }
        val lookup = mapOf(fakeTrade.name to fakeTrade, fakeTravel.name to fakeTravel, fakeChat.name to fakeChat)
        val ran = mutableListOf<Pair<String, Map<String, Any?>>>()
        val directive = TaskDirective("buy bread")

        val recursive = UseToolTool.dispatch("useTool", "{}", directive, lookup::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, recursive.status)
        assertEquals(ToolCodes.BAD_ARGS, recursive.code)

        val unknown = UseToolTool.dispatch("noSuchTool", "{}", directive, lookup::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, unknown.status)
        assertEquals(ToolCodes.UNKNOWN_TOOL, unknown.code)

        val deniedDim = UseToolTool.dispatch("travelToDimension", "{}", directive, lookup::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, deniedDim.status)
        assertEquals(ToolCodes.NOT_GRANTED, deniedDim.code)
        val allowedDim = UseToolTool.dispatch(
            "travelToDimension",
            "{}",
            directive.copy(allowedTools = setOf("travelToDimension")),
            lookup::get
        ) { t, a ->
            ran += t.name to a
            ToolResult.ok("Entered nether")
        }
        assertEquals(ToolStatus.OK, allowedDim.status)

        val legacyDim = UseToolTool.dispatch("travelToDimension", "{}", null, lookup::get) { t, a ->
            ran += t.name to a
            ToolResult.ok("Entered nether")
        }
        assertEquals(ToolStatus.OK, legacyDim.status)

        val deniedChat = UseToolTool.dispatch("chat", """{"message":"hi"}""", directive, lookup::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, deniedChat.status)
        assertEquals(ToolCodes.NOT_GRANTED, deniedChat.code)
        assertTrue("The Brain owns chat and goals; call taskDone or taskBlocked instead." in deniedChat.text)
        val legacyChat = UseToolTool.dispatch("chat", """{"message":"hi"}""", null, lookup::get) { t, a ->
            ran += t.name to a
            ToolResult.ok("Sent")
        }
        assertEquals(ToolStatus.OK, legacyChat.status)

        val badArgs = UseToolTool.dispatch("trade", "[1, 2, 3]", directive, lookup::get) { _, _ -> ToolResult.ok("bad") }
        assertEquals(ToolStatus.FAILED, badArgs.status)
        assertEquals(ToolCodes.BAD_ARGS, badArgs.code)

        val blockerResult = ToolResult.blocked("Villager has no bread.", "no farmer villager nearby", ToolCodes.NOT_FOUND)
        val dispatched = UseToolTool.dispatch("!trade(item)", """{"item":"bread","count":3}""", directive, lookup::get) { t, a ->
            ran += t.name to a
            blockerResult
        }
        assertEquals(blockerResult, dispatched)
        assertEquals(mapOf("item" to "bread", "count" to 3), ran.last().second)
    }

    @Test
    fun scriptApiReturnsOneTopicOfReference() {
        val prompts = PromptFiles(tempDir.resolve("prompts"))
        val full = prompts.load("coding")

        assertEquals(full, ScriptApiTool.sliceTopic(full, null))
        assertEquals(full, ScriptApiTool.sliceTopic(full, "all"))

        val bot = ScriptApiTool.sliceTopic(full, "bot")
        assertTrue("bot.getPosition()" in bot && "skills.mine" in bot, bot)
        assertFalse("menu.open(" in bot)
        assertTrue(bot.length < full.length / 2)

        val tools = ScriptApiTool.sliceTopic(full, "tools")
        assertTrue("OPTION 1 -- runScript" in tools && "tools.placeBlock" in tools && "SANDBOX LIMITS" in tools, tools)
        assertFalse("menu.open(" in tools)

        val world = ScriptApiTool.sliceTopic(full, "world")
        assertTrue("world.getBlockAt" in world && "Math.floor()" in world, world)
        assertFalse("menu.open(" in world)

        val menu = ScriptApiTool.sliceTopic(full, "menu")
        assertTrue("menu.open(" in menu && "menu.deposit" in menu, menu)
        assertFalse("EXAMPLES:" in menu)

        val mods = ScriptApiTool.sliceTopic(full, "mods")
        assertTrue("mods.findItems" in mods && "registry.items" in mods && "NAMING CONVENTIONS:" in mods, mods)
        assertFalse("menu.open(" in mods)

        val examples = ScriptApiTool.sliceTopic(full, "examples")
        assertTrue("EXAMPLES:" in examples && "saveSkill(" in examples, examples)
        assertFalse("menu.open(" in examples)

        val bad = ScriptApiTool.sliceTopic(full, "nonexistent")
        assertTrue("Unknown scriptApi topic" in bad && "bot, tools, world, menu, mods, examples" in bad, bad)
    }
}
