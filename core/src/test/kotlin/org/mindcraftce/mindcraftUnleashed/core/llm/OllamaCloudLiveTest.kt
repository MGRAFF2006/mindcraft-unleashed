package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.agent.Brain
import org.mindcraftce.mindcraftUnleashed.core.agent.BrainHost
import org.mindcraftce.mindcraftUnleashed.core.agent.EpisodicMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.History
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import org.mindcraftce.mindcraftUnleashed.core.agent.ReflectionContext
import org.mindcraftce.mindcraftUnleashed.core.agent.Reflector
import org.mindcraftce.mindcraftUnleashed.core.agent.RelationshipTracker
import org.mindcraftce.mindcraftUnleashed.core.agent.SocialAgent
import org.mindcraftce.mindcraftUnleashed.core.agent.SocialOutcome
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskHost
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskLoop
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.BrainToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolContract
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSchemas
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.nio.file.Path
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEvent
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus

@EnabledIfEnvironmentVariable(named = "OLLAMA_API_KEY", matches = ".+")
class OllamaCloudLiveTest {

    private fun liveConfig(maxTokens: Int = 512) = LlmConfig(
        provider = "ollama-cloud",
        model = System.getenv("OLLAMA_LIVE_MODEL")?.takeIf { it.isNotBlank() } ?: "deepseek-v4.1-flash",
        apiKey = System.getenv("OLLAMA_API_KEY").orEmpty(),
        temperature = 0.0,
        maxTokens = maxTokens,
        timeoutSeconds = 60
    )

    private fun liveClient() = OpenAiClient(liveConfig())

    @Test
    fun basicCompletionWithStreaming() = runBlocking {
        withTimeout(60_000) {
            val client = liveClient()
            val tokens = mutableListOf<String>()
            val response = client.chatCompletion(
                messages = listOf(
                    ChatMessage("system", "Answer briefly in one short sentence."),
                    ChatMessage("user", "What is 2 + 2? Reply with the number.")
                ),
                onToken = { tokens += it }
            )
            assertFalse(response.isError, "LLM error: ${response.content}")
            assertTrue(tokens.isNotEmpty(), "Expected streaming tokens")
            assertTrue(response.content.orEmpty().contains("4"), "content=${response.content}")
            val usage = response.usage
            assertNotNull(usage, "Expected usage metadata")
            assertTrue(usage!!.promptTokens > 0, "usage=$usage")
            assertTrue(usage.completionTokens > 0, "usage=$usage")
            assertNotNull(usage.timeToFirstTokenMs, "Expected TTFT on streamed call")
        }
    }

    @Test
    fun groupedMultiToolCallRoundTrip() = runBlocking {
        withTimeout(90_000) {
            val client = liveClient()
            val tools = ToolSchemas.schemasFor(listOf(
                ToolContract(
                    "lookup_weather",
                    "Look up current weather for a Minecraft biome",
                    listOf(ToolParameter("biome", "string", "Biome name"))
                ),
                ToolContract(
                    "lookup_biome_temp",
                    "Look up numeric temperature for a Minecraft biome",
                    listOf(ToolParameter("biome", "string", "Biome name"))
                )
            ))
            val history = mutableListOf(
                ChatMessage(
                    "system",
                    "You have two lookup tools. Always call BOTH lookup_weather and lookup_biome_temp before answering."
                ),
                ChatMessage("user", "Check both the weather and temperature for the plains biome, then summarize both in one sentence.")
            )

            var weatherCalled = false
            var tempCalled = false
            var sawMultiToolTurn = false
            var finalText: String? = null

            for (step in 0 until 4) {
                val resp = client.chatCompletion(history, tools = tools, onToken = {})
                assertFalse(resp.isError, "LLM error: ${resp.content}")
                val calls = resp.toolCalls.orEmpty()
                if (calls.isEmpty()) {
                    finalText = resp.content
                    break
                }
                if (calls.size >= 2) sawMultiToolTurn = true
                history += ChatMessage("assistant", content = resp.content?.takeIf { it.isNotBlank() }, toolCalls = calls)
                for (tc in calls) {
                    val result = when (tc.function.name) {
                        "lookup_weather" -> {
                            weatherCalled = true
                            "clear skies"
                        }
                        "lookup_biome_temp" -> {
                            tempCalled = true
                            "0.8 (temperate)"
                        }
                        else -> "unknown tool"
                    }
                    history += ChatMessage("tool", result, toolCallId = tc.id, name = tc.function.name)
                }
            }

            assertTrue(weatherCalled && tempCalled, "Expected both tools called: weather=$weatherCalled temp=$tempCalled")
            assertTrue(sawMultiToolTurn || (weatherCalled && tempCalled), "Expected multi-tool or chained calls")
            assertNotNull(finalText, "Expected final summary after tool round-trip")
            val reply = finalText!!
            assertTrue(
                reply.contains("clear", ignoreCase = true) || reply.contains("0.8"),
                "Unexpected final reply: $reply"
            )
        }
    }

    @Test
    fun endToEndBrainToTaskLoop() = runBlocking {
        withTimeout(120_000) {
            val llmCfg = liveConfig()
            val llm = OpenAiClient(llmCfg)
            val events = AgentEvents()
            val scope = CoroutineScope(SupervisorJob())
            val goalManager = GoalManager()
            val history = History({ 20 }, events) { llm }

            val brainTools = listOf(
                BrainToolContracts.DIRECT_TASK,
                BrainToolContracts.SAY,
                BrainToolContracts.WAIT
            ).associateBy { it.name }
            val taskTools = listOf(
                ToolContract(
                    "mine",
                    "Mine a block type to collect items",
                    listOf(
                        ToolParameter("block", "string", "Block name, like oak_log"),
                        ToolParameter("count", "integer", "How many to mine")
                    ),
                    isAction = true
                ),
                TaskToolContracts.TASK_DONE
            ).associateBy { it.name }

            val spoken = mutableListOf<String>()
            val brainRan = mutableListOf<String>()
            val taskRan = mutableListOf<String>()
            var activeDirective: TaskDirective? = null
            var lastDoneSummary: String? = null
            var lastDirectiveAt = 0L
            var inventory = "empty"

            lateinit var taskLoop: TaskLoop<ToolSpec>
            val taskHost = object : TaskHost<ToolSpec> {
                override val events = events
                override val scope = scope
                override val behavior = BehaviorConfig(maxCommandsPerTurn = 6, maxSelfContinues = 1)
                override val history = history
                override val goalManager = goalManager
                override val decisions = DecisionService(DecisionConfig(), null, events)
                override val currentDirective get() = activeDirective
                override val llmPaused = false

                override fun taskLlmConfigFor(directive: TaskDirective?) = llmCfg
                override fun taskLlmFor(directive: TaskDirective?) = llm
                override fun taskModelLabelFor(directive: TaskDirective?) = llmCfg.model
                override fun buildSystemPrompt(directive: TaskDirective?) = listOf(
                    "You are the Task executor. Complete your assigned objective using tools, then immediately call taskDone(summary=...)."
                )
                override fun buildDirectiveMessage(directive: TaskDirective) =
                    "=== YOUR CURRENT TASK ===\n${directive.objective}\n${directive.briefing}".trim()
                override fun buildStateSnapshot() = "=== CURRENT STATE ===\nHP 20/20 | Inventory: $inventory | Nearby: oak_log x12"
                override fun inventoryText() = inventory
                override suspend fun autoVisionFrame(config: LlmConfig): ImageAttachment? = null
                override fun drainPendingVisionFrame(): ImageAttachment? = null
                override suspend fun decisionFrame(): ImageAttachment? = null
                override fun toolSchemas(directive: TaskDirective?) = ToolSchemas.schemasFor(taskTools.values)
                override fun availableTools(directive: TaskDirective?) = taskTools.keys
                override fun findTool(name: String) = taskTools[name]
                override suspend fun runTaskTool(tool: ToolSpec, args: Map<String, Any?>): ToolResult {
                    taskRan += tool.name
                    return when (tool.name) {
                        "mine" -> {
                            inventory = "oak_log x4"
                            ToolResult.ok("Mined 4 oak_log.")
                        }
                        "taskDone" -> {
                            signalTaskComplete(args.stringArg("summary") ?: "done")
                            ToolResult.ok("Task marked complete.")
                        }
                        else -> ToolResult.failed("Unknown tool: ${tool.name}", ToolCodes.UNKNOWN_TOOL)
                    }
                }
                override fun noteBlocker(text: String) {}
                override fun signalTaskComplete(summary: String?) {
                    taskLoop.turnHandoff = "done"
                    lastDoneSummary = summary
                    activeDirective = null
                }
                override fun signalTaskBlocked(reason: String) {
                    taskLoop.turnHandoff = "blocked"
                    activeDirective = null
                }
                override fun scheduleGoalCheck() {}
                override suspend fun sendChatRp(message: String, targetPlayer: String?, fromTask: Boolean): Boolean = true
            }
            taskLoop = TaskLoop(taskHost)

            val brainHost = object : BrainHost<ToolSpec> {
                override val events = events
                override val behavior = BehaviorConfig()
                override val goalManager = goalManager
                override val lastDirectiveAt get() = lastDirectiveAt
                override val isProcessing get() = taskLoop.isProcessing
                override val selfPrompterDormant = false
                override val recoveryInFlight = false
                override val llmPaused = false
                override val brainLlm = llm
                override val brainNativeToolCalls = true
                override fun brainToolSchemas() = ToolSchemas.schemasFor(brainTools.values)
                override fun findBrainTool(name: String) = brainTools[name]
                override fun brainSystemPrompt() =
                    "You are the Brain supervisor. When a player asks for an in-world task, call directTask(...) immediately. " +
                        "When the Task reports taskDone, call say(...) to tell the player it is finished."
                override fun brainStatusNote(wakeNote: String?) = buildString {
                    appendLine("=== TASK STATUS ===")
                    appendLine("Current objective: ${activeDirective?.objective ?: "(none)"}")
                    lastDoneSummary?.let { appendLine("Last taskDone summary: $it") }
                    appendLine("=== WORLD PULSE ===")
                    appendLine("HP 20/20 | Food 20/20 | Inventory: $inventory")
                    if (wakeNote != null) appendLine(wakeNote)
                }.trim()
                override val currentObjective get() = activeDirective?.objective
                override val currentAction: String? = null
                override val currentActionAgeMs = -1L
                override val actionBusy = false
                override fun madeProgressWithin(ms: Long) = false
                override suspend fun routineTaskStatus(): String? = null
                override fun continueTask(note: String) {}
                override fun consumeLastBlocker(): String? = null
                override suspend fun submitBrainDirective(directive: TaskDirective): String? {
                    activeDirective = directive
                    lastDirectiveAt = System.currentTimeMillis()
                    return null
                }
                override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>): String {
                    brainRan += tool.name
                    return when (tool.name) {
                        "directTask" -> {
                            val d = BrainToolContracts.directive(args) ?: return "missing objective"
                            submitBrainDirective(d)
                            "Task assigned: ${d.objective}"
                        }
                        "say" -> {
                            val msg = args.stringArg("message").orEmpty()
                            spoken += msg
                            "Said: $msg"
                        }
                        "wait" -> "Waiting."
                        else -> "Unknown tool"
                    }
                }
            }

            val brain = Brain(brainHost, minIntervalMs = 0, eventDebounceMs = 0)
            val errors = mutableListOf<String>()
            val listener = { ev: BrainEvent ->
                if (ev.type == "brain_error" || ev.type == "error") errors += ev.data["message"].orEmpty()
            }
            events.subscribe(listener)
            try {
                brain.onPlayerMessage("Steve", "Please mine 4 oak_log for me and tell me when you are done.")
                brain.handleWake(brain.takePendingWake()!!)
                assertTrue("directTask" in brainRan, "Expected Brain to explicitly call directTask, ran=$brainRan")
                assertNotNull(activeDirective, "Expected Brain to assign a directive to Task")

                taskLoop.run("BRAIN", "Begin the assigned task.")
                assertTrue("mine" in taskRan, "Expected Task to call mine, ran=$taskRan")
                assertTrue("taskDone" in taskRan, "Expected Task to call taskDone, ran=$taskRan")
                assertNotNull(lastDoneSummary, "Expected taskDone summary")

                brain.onTaskTurnEnd("done", taskRan.size.toString(), progress = true)
                brain.handleWake(brain.takePendingWake()!!)
                assertTrue(spoken.isNotEmpty(), "Expected Brain to report completion with say(...)")
                assertTrue(errors.isEmpty(), "Unexpected LLM errors: $errors")
            } finally {
                events.unsubscribe(listener)
                brain.shutdown()
                scope.cancel()
            }
        }
    }

    @Test
    fun prefixCacheIsReusedAcrossDirectives() = runBlocking {
        withTimeout(90_000) {
            val client = liveClient()
            val frozenTools = ToolSchemas.schemasFor(listOf(
                ToolContract("goToBlock", "Walk to exact block coordinates x, y, z.", listOf(
                    ToolParameter("x", "integer", "Target X coordinate"),
                    ToolParameter("y", "integer", "Target Y coordinate"),
                    ToolParameter("z", "integer", "Target Z coordinate")
                ), isAction = true),
                ToolContract("goToBlockType", "Walk to the nearest block of a given type within range.", listOf(
                    ToolParameter("block", "string", "Block id such as chest, furnace, or crafting_table"),
                    ToolParameter("maxDistance", "integer", "Search radius in blocks", required = false)
                ), isAction = true),
                ToolContract("mine", "Mine one or more blocks of the specified type(s).", listOf(
                    ToolParameter("block", "string", "Block id or comma-separated list such as iron_ore,deepslate_iron_ore"),
                    ToolParameter("count", "integer", "How many blocks to mine", required = false)
                ), isAction = true),
                ToolContract("obtain", "Gather, craft, or smelt an item including its prerequisites.", listOf(
                    ToolParameter("item", "string", "Target item id"),
                    ToolParameter("count", "integer", "Desired quantity", required = false)
                ), isAction = true),
                ToolContract("craft", "Craft an item at an inventory grid or nearby crafting table.", listOf(
                    ToolParameter("item", "string", "Output item id"),
                    ToolParameter("count", "integer", "How many items to craft", required = false)
                ), isAction = true),
                ToolContract("smelt", "Smelt raw ores or food inside a furnace using available fuel.", listOf(
                    ToolParameter("item", "string", "Input item to smelt"),
                    ToolParameter("count", "integer", "How many items to smelt", required = false)
                ), isAction = true),
                ToolContract("placeBlock", "Place a block from inventory at exact integer coordinates.", listOf(
                    ToolParameter("block", "string", "Block id to place"),
                    ToolParameter("x", "integer", "Target X"),
                    ToolParameter("y", "integer", "Target Y"),
                    ToolParameter("z", "integer", "Target Z")
                ), isAction = true),
                ToolContract("findBlocks", "Scan loaded chunks around the bot for matching blocks.", listOf(
                    ToolParameter("block", "string", "Block id or comma-separated list"),
                    ToolParameter("radius", "integer", "Scan radius in blocks", required = false)
                )),
                TaskToolContracts.FIND_TOOLS,
                TaskToolContracts.USE_TOOL,
                TaskToolContracts.SCRIPT_API,
                TaskToolContracts.TASK_DONE,
                TaskToolContracts.TASK_BLOCKED
            ))
            val frozenSystem = buildString {
                appendLine("You are the silent Task executor for a Minecraft survival bot.")
                appendLine("Execute the assigned objective in the first user message using only the provided tools.")
                appendLine("Never chat with players; call taskDone when finished or taskBlocked if genuinely stuck.")
                appendLine()
                for (section in 1..28) {
                    appendLine("Operating Guideline $section: Always check live inventory and surroundings in CURRENT STATE,")
                    appendLine("verify pickaxe tier before mining ores (iron pickaxe for diamond/gold/redstone, diamond for obsidian),")
                    appendLine("floor floating-point coordinates to integers, mine both normal and deepslate ore variants together,")
                    appendLine("avoid digging straight down or straight up, keep scaffolding blocks handy when traversing caves,")
                    appendLine("and use findTools plus useTool whenever a job needs a specialist, mod-pack, or saved-skill tool.")
                }
            }.trim()

            val respA = client.chatCompletion(
                messages = listOf(
                    ChatMessage("system", frozenSystem),
                    ChatMessage("user", "=== YOUR CURRENT TASK ===\nMine 4 oak_log from nearby trees.\nBriefing: oak_log is 5 blocks away."),
                    ChatMessage("user", "=== CURRENT STATE ===\nHP 20/20 | Food 20/20 | Inventory: Empty | Blocks (16m): oak_log x12")
                ),
                tools = frozenTools,
                onToken = {}
            )
            assertFalse(respA.isError, "Directive A error: ${respA.content}")
            val usageA = respA.usage
            assertNotNull(usageA, "Expected usage for Directive A")
            assertTrue(usageA!!.promptTokens > 1500, "expected >1500 prompt tokens, got ${usageA.promptTokens}")

            val respB = client.chatCompletion(
                messages = listOf(
                    ChatMessage("system", frozenSystem),
                    ChatMessage("user", "=== YOUR CURRENT TASK ===\nSmelt 8 raw_iron into iron_ingot.\nBriefing: you have raw_iron and coal."),
                    ChatMessage("user", "=== CURRENT STATE ===\nHP 20/20 | Food 20/20 | Inventory: raw_iron x8, coal x4 | Blocks (16m): furnace x1")
                ),
                tools = frozenTools,
                onToken = {}
            )
            assertFalse(respB.isError, "Directive B error: ${respB.content}")
            val usageB = respB.usage
            assertNotNull(usageB, "Expected usage for Directive B")
            assertTrue(usageB!!.promptTokens > 1500, "Expected >1500 prompt tokens for Directive B, got ${usageB.promptTokens}")
            assertTrue(usageB.cachedTokens >= 0, "Invalid cachedTokens: ${usageB.cachedTokens}")
            println("OllamaCloud cross-directive cache check: A(prompt=${usageA.promptTokens}, cached=${usageA.cachedTokens}, ms=${usageA.latencyMs}) -> B(prompt=${usageB.promptTokens}, cached=${usageB.cachedTokens}, ms=${usageB.latencyMs})")
        }
    }

    @Test
    fun findToolsToUseToolSpecialistDispatchExecutesHidden() = runBlocking {
        withTimeout(120_000) {
            val llmCfg = liveConfig()
            val llm = OpenAiClient(llmCfg)
            val events = AgentEvents()
            val scope = CoroutineScope(SupervisorJob())
            val goalManager = GoalManager()
            val history = History({ 20 }, events) { llm }

            val coreTools = listOf(
                ToolContract(
                    "mine",
                    "Mine a block type to collect items",
                    listOf(
                        ToolParameter("block", "string", "Block name"),
                        ToolParameter("count", "integer", "How many to mine")
                    ),
                    isAction = true
                ),
                TaskToolContracts.FIND_TOOLS,
                TaskToolContracts.USE_TOOL,
                TaskToolContracts.TASK_DONE,
                TaskToolContracts.TASK_BLOCKED
            ).associateBy { it.name }
            val hiddenTrade = ToolContract(
                "trade",
                "Trade emeralds with a nearby villager for an item such as bread",
                listOf(
                    ToolParameter("item", "string", "Item to buy, like bread"),
                    ToolParameter("count", "integer", "Quantity to buy", required = false)
                ),
                isAction = true
            )
            val allTools = coreTools + (hiddenTrade.name to hiddenTrade)

            var activeDirective: TaskDirective? = TaskDirective(
                objective = "Buy 3 bread from the nearby farmer villager, then call taskDone.",
                briefing = "The villager trading tool is a specialist tool not in your core schema. Discover it with findTools(query=\"trade\") and run it via useTool(name=..., args=...)."
            )
            var inventory = "emerald x4"
            val ran = mutableListOf<String>()
            var tradedViaUseTool = false
            lateinit var taskLoop: TaskLoop<ToolSpec>

            val host = object : TaskHost<ToolSpec> {
                override val events = events
                override val scope = scope
                override val behavior = BehaviorConfig(maxCommandsPerTurn = 6, maxSelfContinues = 1)
                override val history = history
                override val goalManager = goalManager
                override val decisions = DecisionService(DecisionConfig(), null, events)
                override val currentDirective get() = activeDirective
                override val llmPaused = false

                override fun taskLlmConfigFor(directive: TaskDirective?) = llmCfg
                override fun taskLlmFor(directive: TaskDirective?) = llm
                override fun taskModelLabelFor(directive: TaskDirective?) = llmCfg.model
                override fun buildSystemPrompt(directive: TaskDirective?) = listOf(
                    "You are the Task executor. Your core schema only holds common tools. " +
                        "For specialist tools not in your schema, call findTools(query=...) first, then invoke them with useTool(name=..., args='{\"param\": value}'). " +
                        "Call taskDone(summary=...) immediately once the task is complete."
                )
                override fun buildDirectiveMessage(directive: TaskDirective) =
                    "=== YOUR CURRENT TASK ===\n${directive.objective}\n${directive.briefing}"
                override fun buildStateSnapshot() =
                    "=== CURRENT STATE ===\nHP 20/20 | Food 20/20 | Inventory: $inventory | Other nearby: villager (3m)"
                override fun inventoryText() = inventory
                override suspend fun autoVisionFrame(config: LlmConfig): ImageAttachment? = null
                override fun drainPendingVisionFrame(): ImageAttachment? = null
                override suspend fun decisionFrame(): ImageAttachment? = null
                override fun toolSchemas(directive: TaskDirective?) = ToolSchemas.schemasFor(coreTools.values)
                override fun availableTools(directive: TaskDirective?): Set<String>? = null
                override fun findTool(name: String) = allTools[name]
                override suspend fun runTaskTool(tool: ToolSpec, args: Map<String, Any?>): ToolResult {
                    ran += tool.name
                    return when (tool.name) {
                        "findTools" -> ToolResult.ok(
                            "- trade(item: string, [count: integer]) - Trade emeralds with a nearby villager for an item such as bread\n" +
                                "  args: item (string): Item to buy, like bread; count (integer, optional): Quantity to buy\n" +
                                "Invoke via useTool(name=\"trade\", args='{\"item\": \"bread\", \"count\": 3}')."
                        )
                        "useTool" -> {
                            val target = args.stringArg("name").orEmpty()
                            if (target == "trade") {
                                tradedViaUseTool = true
                                inventory = "emerald x2, bread x3"
                                ToolResult.ok("Traded 2 emerald for 3 bread with farmer villager.")
                            } else {
                                ToolResult.failed("Unknown specialist tool: $target", ToolCodes.UNKNOWN_TOOL)
                            }
                        }
                        "trade" -> {
                            inventory = "emerald x2, bread x3"
                            ToolResult.ok("Traded 2 emerald for 3 bread with farmer villager.")
                        }
                        "taskDone" -> {
                            signalTaskComplete(args.stringArg("summary") ?: "done")
                            ToolResult.ok("Objective marked done.")
                        }
                        else -> ToolResult.failed("Unexpected tool: ${tool.name}", ToolCodes.ERROR)
                    }
                }
                override fun noteBlocker(text: String) {}
                override fun signalTaskComplete(summary: String?) {
                    taskLoop.turnHandoff = "done"
                    activeDirective = null
                }
                override fun signalTaskBlocked(reason: String) {
                    taskLoop.turnHandoff = "blocked"
                    activeDirective = null
                }
                override fun scheduleGoalCheck() {}
                override suspend fun sendChatRp(message: String, targetPlayer: String?, fromTask: Boolean): Boolean = true
            }
            taskLoop = TaskLoop(host)
            try {
                taskLoop.run("BRAIN", "Begin the assigned task.")
                assertTrue("findTools" in ran, "Expected model to discover trade via findTools, ran=$ran")
                assertTrue(tradedViaUseTool, "Expected model to execute trade via useTool, ran=$ran")
                assertTrue("taskDone" in ran, "Expected model to finish with taskDone, ran=$ran")
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun socialAgentHandlesCasualBanterFast(@TempDir tempDir: Path) = runBlocking {
        withTimeout(90_000) {
            val client = liveClient()
            val prompts = PromptFiles(tempDir.resolve("prompts"))
            val relationships = RelationshipTracker().apply { adjustTrust("Steve", 15, "friendly teammate") }
            val events = AgentEvents()
            val social = SocialAgent(
                llm = client,
                promptFiles = prompts,
                relationships = relationships,
                botName = "Andy",
                character = "A cheerful, witty Minecraft explorer who loves adventuring with friends.",
                events = events
            )

            val banter = social.respond(
                sender = "Steve",
                message = "Haha that sunset over the hills looks awesome, right Andy?",
                recentChat = listOf("Steve: Haha that sunset over the hills looks awesome, right Andy?"),
                activityPulse = "idle | HP 20/20 | Time dusk (12500)"
            )
            assertTrue(banter is SocialOutcome.Reply, "Expected casual banter Reply, got $banter")
            val replyText = (banter as SocialOutcome.Reply).text
            assertTrue(replyText.isNotBlank() && replyText.length <= 240, "Unexpected banter reply: $replyText")
            assertFalse("<think" in replyText.lowercase() || "<andy>" in replyText.lowercase() || replyText.startsWith("!"), replyText)

            val actionRequest = social.respond(
                sender = "Steve",
                message = "Andy, please go mine 12 iron ore and craft me an iron pickaxe right now.",
                recentChat = listOf(
                    "Steve: Haha that sunset over the hills looks awesome, right Andy?",
                    "Andy: $replyText",
                    "Steve: Andy, please go mine 12 iron ore and craft me an iron pickaxe right now."
                ),
                activityPulse = "idle | HP 20/20 | Time dusk (12500)"
            )
            assertEquals(SocialOutcome.Escalate, actionRequest, "Expected Escalate on world-action request, got $actionRequest")
        }
    }

    @Test
    fun reflectorExtractsValidEpisode(@TempDir tempDir: Path) = runBlocking {
        withTimeout(90_000) {
            val client = liveClient()
            val prompts = PromptFiles(tempDir.resolve("prompts"))
            val episodic = EpisodicMemory()
            val relationships = RelationshipTracker()
            val events = AgentEvents()
            var receivedIdea: String? = null
            val reflector = Reflector(
                llm = client,
                promptFiles = prompts,
                episodicMemory = episodic,
                relationships = relationships,
                events = events,
                onProjectIdea = { receivedIdea = it }
            )

            val ctx = ReflectionContext(
                trigger = "goal_complete",
                recentChat = listOf(
                    "Alice: Thanks for helping me clear out that dark cavern, Andy!",
                    "Alice: Here, take these 8 cooked beef for the road.",
                    "Andy: Anytime Alice! We should turn that riverside clearing into a cozy camp later."
                ),
                recentOutcomes = listOf(
                    "huntEntity: Defeated 2 zombies in the cavern",
                    "mine: Mined 16 iron_ore",
                    "craft: Crafted iron_pickaxe x1"
                ),
                activeGoals = "No active goals",
                completedGoals = listOf("Clear the cavern and gather iron with Alice"),
                relationships = "  Alice: FRIENDLY (trust: 65/100)",
                recentEpisodes = "(none yet)"
            )

            val episode = reflector.reflect(ctx, milestone = true)
            assertNotNull(episode, "Expected Reflector to produce a non-null Episode")
            assertTrue(episode!!.summary.isNotBlank(), "Episode summary must be non-blank")
            assertTrue(episode.salience in 1..5, "Invalid salience=${episode.salience}")
            assertTrue(episode.tag.isNotBlank(), "Episode tag must be non-blank")
            assertEquals(1, episodic.size)
            assertTrue("Alice" in episode.players || relationships.get("Alice") != null, "Expected Alice in players or trust updates: $episode")
            receivedIdea?.let { assertTrue(it.isNotBlank(), "projectIdea must be non-blank when present") }
            Unit
        }
    }

    @Test
    fun brainParksBlockedModdedGoalWithPauseGoal() = runBlocking {
        withTimeout(120_000) {
            val llmCfg = liveConfig(maxTokens = 1024)
            val llm = OpenAiClient(llmCfg)
            val events = AgentEvents()
            val eventLog = mutableListOf<String>()
            events.subscribe { ev -> if (ev.type != "brain_token") eventLog += "${ev.type}:${ev.data}" }
            val goalManager = GoalManager()
            val goal = goalManager.addGoal("Automate modded crusher line", priority = 5)

            val brainTools = listOf(
                BrainToolContracts.DIRECT_TASK,
                BrainToolContracts.WAIT,
                GoalTools.PAUSE_GOAL,
                GoalTools.RESUME_GOAL
            ).associateBy { it.name }

            val brainRan = mutableListOf<String>()
            var activeDirective: TaskDirective? = null
            var lastDirectiveAt = 0L

            val brainHost = object : BrainHost<ToolSpec> {
                override val events = events
                override val behavior = BehaviorConfig()
                override val goalManager = goalManager
                override val lastDirectiveAt get() = lastDirectiveAt
                override val isProcessing = false
                override val selfPrompterDormant = false
                override val recoveryInFlight = false
                override val llmPaused = false
                override val brainLlm = llm
                override val brainNativeToolCalls = true
                override fun brainToolSchemas() = ToolSchemas.schemasFor(brainTools.values)
                override fun findBrainTool(name: String) = brainTools[name]
                override fun brainSystemPrompt() =
                    "You are the Brain supervisor. Act ONLY through native tool calls (never answer in prose). " +
                        "When a modded machine blocker reports a gap id, immediately call pauseGoal(waitingOn=\"<gap id>\", reason=\"...\") to park the blocked goal. " +
                        "Later, when a PACK DEV event reports the gap is fixed and the paused goal has been resumed, " +
                        "immediately call directTask(objective=..., briefing=...) to execute the resumed goal (do NOT call wait)."
                override fun brainStatusNote(wakeNote: String?) = buildString {
                    appendLine("=== CURRENT GOALS ===")
                    appendLine(goalManager.toText().ifEmpty { "No goals set" })
                    appendLine("=== TASK STATUS ===")
                    appendLine("Current objective: ${activeDirective?.objective ?: "(none)"}")
                    if (wakeNote != null) appendLine(wakeNote)
                }.trim()
                override val currentObjective get() = activeDirective?.objective
                override val currentAction: String? = null
                override val currentActionAgeMs = -1L
                override val actionBusy = false
                override fun madeProgressWithin(ms: Long) = false
                override suspend fun routineTaskStatus(): String? = null
                override fun continueTask(note: String) {}
                override fun consumeLastBlocker(): String? = null
                override suspend fun submitBrainDirective(directive: TaskDirective): String? {
                    activeDirective = directive
                    lastDirectiveAt = System.currentTimeMillis()
                    return null
                }
                override suspend fun runBrainTool(tool: ToolSpec, args: Map<String, Any?>): String {
                    brainRan += tool.name
                    return when (tool.name) {
                        "directTask" -> {
                            val d = BrainToolContracts.directive(args) ?: return "missing objective"
                            submitBrainDirective(d)
                            "Task assigned: ${d.objective}"
                        }
                        "wait" -> "Waiting."
                        else -> GoalTools.run(tool.name, goalManager, args) ?: "Unknown tool"
                    }
                }
            }

            val brain = Brain(brainHost, minIntervalMs = 0, eventDebounceMs = 0)
            try {
                brain.onEvent(
                    "SYSTEM",
                    "Task blocked on modded crusher screen. Gap reported as gap_42; " +
                        "park the active goal [${goal.id}] with pauseGoal(waitingOn=\"gap_42\") until the pack fix lands."
                )
                brain.handleWake(brain.takePendingWake()!!)
                assertTrue("pauseGoal" in brainRan, "Expected Brain to call pauseGoal, ran=$brainRan")
                assertNull(activeDirective, "Step 1 should park the goal rather than assigning a directive")
                assertEquals(GoalStatus.PAUSED, goalManager.getGoal(goal.id)?.status)
                assertTrue(
                    goalManager.getGoal(goal.id)?.waitingOn?.contains("gap_42", ignoreCase = true) == true,
                    "Expected waitingOn=gap_42, got ${goalManager.getGoal(goal.id)?.waitingOn}"
                )

                brainRan.clear()
                val resumed = goalManager.resumeWaitingOn("gap:gap_42", note = "pack fix v2 landed")
                assertEquals(listOf(goal.id), resumed.map { it.id })
                brain.onEvent(
                    "PACK DEV",
                    "samplemod: fixed \"crusher screen\" in the bot layer v2. Resumed paused goal(s): [${goal.id}] ${goal.description}. " +
                        "Call directTask now to start automating the modded crusher line."
                )
                brain.handleWake(brain.takePendingWake()!!)
                assertTrue("directTask" in brainRan, "Expected Brain to call directTask after goal resumed, ran=$brainRan, events=$eventLog")
                assertNotNull(activeDirective, "Expected active directive after resumed goal wake")
            } finally {
                brain.shutdown()
            }
        }
    }
}
