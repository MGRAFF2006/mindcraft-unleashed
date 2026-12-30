package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldSense
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig

class Prompter(private val agent: Agent) {

    // directive mode: one fixed system msg so tools and system[0] cache across directives
    fun buildSystemPrompt(directive: TaskDirective? = null): List<String> {
        val llmConfig = agent.taskLlmConfigFor(directive)
        return if (directive == null) {
            listOf(buildLegacyPrompt(llmConfig))
        } else {
            val coreTools = agent.coreSchemaTools(directive)
            listOf(
                agent.withPrefix(
                    formatDirectiveSystemPrompt(
                        botName = agent.profile.name,
                        navigationTips = agent.promptFiles.load("navigation-tips"),
                        safety = agent.promptFiles.load("safety"),
                        taskRules = agent.promptFiles.load("task-rules"),
                        toolDocs = toolDocs(coreTools, llmConfig, directiveMode = true),
                        scriptAvailable = agent.scriptEngine.available,
                        llmConfig = llmConfig
                    )
                )
            )
        }
    }

    fun buildDirectiveMessage(d: TaskDirective): String {
        val coreTools = agent.coreSchemaTools(d)
        val extraTools = d.allowedTools.orEmpty()
            .filter { it !in coreTools }
            .mapNotNull { ToolRegistry.get(it) }
            .sortedBy { it.name }
        val message = formatDirectiveMessage(d, extraTools)
        if ("build" !in coreTools) return message
        return message + "\nFor a floor, walls or shell use build once with named arguments. Example: build(shape=\"floor\", material=\"cobblestone\", width=5, length=5, x=10, y=64, z=20). Choose the actual site. " +
            "Reuse that origin for unfinished work. Reserve placeBlock for individual details."
    }

    private fun buildLegacyPrompt(llmConfig: LlmConfig): String {
        val template = agent.promptFiles.load("system")
        val reasoning = reasoningInstruction(llmConfig)?.let { "\n\n$it" } ?: ""

        return agent.withPrefix(template
            .replace("\$NAME", agent.profile.name)
            .replace("\$CHARACTER", agent.character)
            .replace("\$STATS", agent.botState.getStatsText())
            .replace("\$INVENTORY", agent.botState.getInventoryText())
            .replace("\$EQUIPMENT", agent.botState.getEquipmentText())
            .replace("\$NEARBY_BLOCKS", agent.botState.getNearbyBlocksText())
            .replace("\$NEARBY_ENTITIES", agent.botState.getNearbyEntitiesText())
            .replace("\$ACTION", agent.botState.getActionText(agent.actionManager.currentAction))
            .replace("\$NAV_STATUS", getNavStatusText())
            .replace("\$GOALS", getGoalsText())
            .replace("\$MEMORY", agent.promptMemory(compact = false))
            .replace("\$COMMAND_DOCS", toolDocs(null, llmConfig, directiveMode = false))
            .replace("\$NAVIGATION_TIPS", agent.promptFiles.load("navigation-tips"))
            .replace("\$RESOURCE_CHAINS", agent.promptFiles.load("resource-chains"))
            .replace("\$CODING", if (agent.scriptEngine.available) agent.promptFiles.load("coding") else "")
            .replace("\$SAFETY", agent.promptFiles.load("safety"))
            .replace("\$GOAL_GUIDE", agent.promptFiles.load("goal-guide"))
            .replace("\$RULES", agent.promptFiles.load("rules"))
            .replace("\$SELF_PROMPT", agent.selfPrompter.currentGoal?.let { "Current goal: $it" } ?: "")
            ) + reasoning
    }

    fun buildStateSnapshot(): String {
        val pulse = agent.worldPulseSnapshot()
        val senseText = pulse?.worldSense?.let { WorldSense.formatTaskSummary(it) }.orEmpty()
        return formatStateSnapshot(
            stats = agent.botState.getCompactStatsText(),
            equipment = agent.botState.getEquipmentText(),
            inventory = agent.botState.getInventoryText(),
            nearbyBlocks = agent.botState.getCompactNearbyBlocksText(maxTypes = 10),
            nearbyEntities = pulse?.workerNearby(agent.currentDirective, agent.deathWatcher.recoveryDirective).orEmpty(),
            currentAction = agent.actionManager.currentAction,
            navStatus = getNavStatusText(),
            goalContext = directiveGoalLine(),
            memory = agent.promptMemory(),
            worldSense = senseText
        )
    }

    private fun directiveGoalLine(): String {
        val goal = agent.goalManager.getActiveGoal() ?: return "none (just complete the assigned task)"
        val sub = goal.subGoals.firstOrNull { it.status == GoalStatus.ACTIVE }
        return goal.description +
            (agent.inventoryProgress(goal.id)?.let { " (currently $it)" } ?: "") +
            (sub?.let { " -> current sub-goal: ${it.description}" } ?: "") +
            " (your assigned task is one step of this; the Brain owns the larger plan)"
    }

    private fun toolDocs(allowed: Set<String>?, llmConfig: LlmConfig, directiveMode: Boolean): String =
        if (llmConfig.nativeToolCalls) ToolRegistry.nativeDocString(directiveMode = directiveMode)
        else ToolRegistry.toDocString(allowed, directiveMode = directiveMode)

    private fun getGoalsText(): String {
        val text = agent.goalManager.toText()
        return if (text.isEmpty()) "No goals set" else text
    }

    private fun getNavStatusText(): String {
        if (!agent.navigation.isAvailable) return "Navigation: fallback (no Baritone)"
        val status = agent.navigation.getStatus()
        if (!status.isPathing && status.processName == null) return "Navigation: idle"
        return buildString {
            append("Navigation: ")
            if (status.isPathing) append("pathing")
            status.processName?.let { append(" ($it)") }
        }
    }

    companion object {
        internal val DIRECTIVE_SCRIPTING_CONTRACT = """
            |=== SCRIPTING (runScript / scriptApi) ===
            |JavaScript (sandboxed ECMAScript, strict mode, synchronous) lets you batch many steps in one call:
            |- One-time loops/builds/scans: runScript(code=..., timeoutSeconds?=30..600). Call tools via
            |  tools.<name>({...}); each returns { ok, status, text, code, blocker }. Check r.ok and adapt.
            |- Permanent reusable skills: find saveSkill with findTools(query="saveSkill") and invoke via
            |  useTool(name="saveSkill", args=...). Test with runScript first.
            |- Host objects already in scope (no import/require): bot.*, tools.*, world.*, menu.*, registry.*,
            |  mods.* (including mods.findItems("<query>") for modded display names), skills.*, obtain(item, count), log(...).
            |- Rules: vanilla ids omit "minecraft:"; modded ids keep "<mod>:<id>"; always Math.floor() coordinates
            |  from bot.getPosition(); no async/await/setTimeout/while(true); end with a short status string.
            |- Need exact API signatures or examples? Call scriptApi(topic="bot|tools|world|menu|mods|examples|all").
        """.trimMargin()

        // reasoning models have their own thinking channel, only ask others for <think> tags
        private fun reasoningInstruction(llmConfig: LlmConfig, compact: Boolean = false): String? {
            val effort = llmConfig.reasoningEffort?.lowercase()
            if (compact && effort == "none") return null
            if (effort != null && effort !in setOf("none", "minimal")) return null
            return "Think step by step in <think>...</think> tags before acting."
        }

        internal fun formatDirectiveSystemPrompt(
            botName: String,
            navigationTips: String,
            safety: String,
            taskRules: String,
            toolDocs: String,
            scriptAvailable: Boolean,
            llmConfig: LlmConfig
        ): String = buildString {
            val compact = CoreTools.useCompactSchema(llmConfig)
            if (compact) {
                appendLine("You are $botName's silent Minecraft executor. Carry out the Brain's first user message.")
                appendLine("Trust the latest CURRENT STATE over history. Use native tool calls only. Never chat or manage goals.")
                appendLine("Call taskDone(summary=...) when complete or taskBlocked(reason=...) when genuinely stuck.")
                appendLine("Use exact names and arguments, snake_case vanilla ids without minecraft: and mod:id for mods.")
                appendLine("For ${CoreTools.ON_DEMAND_TOOLS.joinToString()} and other missing tools,")
                appendLine("call findTools(query=...) then useTool(name=..., args='{\"param\": value}').")
            } else {
                appendDirectiveIntro(botName)
            }
            val brainOnlyList = ToolGrants.BRAIN_ONLY.joinToString(" and ")
            val verb = if (ToolGrants.BRAIN_ONLY.size == 1) "requires" else "require"
            appendLine("$brainOnlyList $verb Brain authorization; if needed and not")
            appendLine("pre-authorized in your current task, call taskBlocked(reason=\"need <tool>: ...\").")
            appendLine()
            appendLine(navigationTips)
            appendLine()
            appendLine(safety)
            appendLine()
            appendLine(taskRules)
            reasoningInstruction(llmConfig, compact)?.let {
                appendLine()
                appendLine(it)
            }
            if (!compact) {
                appendLine()
                appendLine(toolDocs)
            }
            if (scriptAvailable) {
                appendLine()
                appendLine(DIRECTIVE_SCRIPTING_CONTRACT)
            }
        }.trim()

        private fun StringBuilder.appendDirectiveIntro(botName: String) {
            appendLine("You are $botName's Task executor: a silent, precise Minecraft hands agent.")
            appendLine("A Brain decides plans and speaks to players; you execute your assigned task in the world through tools.")
            appendLine()
            appendLine("Execute your current task (given in the first user message) autonomously and step by step.")
            appendLine("Never ask for permission or narrate progress in chat. Gather prerequisites yourself.")
            appendLine("If a tool fails, read the result and [Δ inv: ...] delta and try another approach.")
            appendLine("Call taskDone(summary=...) the instant the objective is complete, or taskBlocked(reason=...)")
            appendLine("if you are genuinely stuck on a prerequisite you cannot obtain.")
            appendLine()
            appendLine("A \"CURRENT STATE\" message at the end of the conversation is refreshed every step with")
            appendLine("live stats, inventory, surroundings, and memory. Trust it over older messages.")
            appendLine()
            appendLine("SPECIALIST, MOD & SKILL TOOLS:")
            appendLine("Your core schema stays fixed for speed. For any specialist vanilla tool, mod-pack tool, or")
            appendLine("saved skill not in your core schema, call findTools(query=...) to discover its exact parameters")
            appendLine("and invoke it with useTool(name=..., args='{\"param\": value}').")
        }

        internal fun formatDirectiveMessage(d: TaskDirective, extraTools: List<Tool> = emptyList()): String = buildString {
            appendLine("=== YOUR CURRENT TASK (assigned by the Brain) ===")
            appendLine(d.objective)
            if (d.directive.isNotBlank()) {
                appendLine()
                appendLine("Approach / constraints: ${d.directive}")
            }
            if (d.briefing.isNotBlank()) {
                appendLine()
                appendLine("Briefing and suggestions. Follow the objective and constraints. Adapt to observed facts:")
                appendLine(d.briefing)
            }
            if (extraTools.isNotEmpty()) {
                appendLine()
                appendLine("Pre-authorized extra tools for this task (invoke via useTool(name=..., args='{...}')):")
                for (tool in extraTools.sortedBy { it.name }) {
                    val params = tool.parameters.joinToString(", ") { p ->
                        if (p.required) "${p.name}: ${p.type}" else "[${p.name}: ${p.type}]"
                    }
                    appendLine("- ${tool.name}($params) - ${tool.description}")
                }
            }
        }.trim()

        internal fun formatStateSnapshot(
            stats: String,
            equipment: String,
            inventory: String,
            nearbyBlocks: String,
            nearbyEntities: String,
            currentAction: String?,
            navStatus: String,
            goalContext: String,
            memory: String,
            worldSense: String = ""
        ): String = buildString {
            appendLine("=== CURRENT STATE (auto-refreshed every step; trust this over older messages) ===")
            appendLine(stats)
            if (equipment.isNotBlank() && equipment != "No equipment" && equipment != "Not connected") {
                val oneLine = equipment.lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(", ")
                if (oneLine.isNotEmpty()) appendLine("Equipment: $oneLine")
            }
            appendLine("Inventory: $inventory")
            appendLine(nearbyBlocks)
            if (nearbyEntities.isNotBlank()) appendLine(nearbyEntities)
            appendLine("Action: ${currentAction ?: "idle"} | $navStatus")
            appendLine("Goal: $goalContext")
            if (worldSense.isNotBlank()) appendLine(worldSense)
            if (memory.isNotBlank()) appendLine(memory)
        }.trim()
    }
}
