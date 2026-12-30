package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldSense
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode

class BrainPrompter(private val agent: Agent, private val knowledge: KnowledgeLibrary) {
    companion object {
        private const val STATUS_DEATHS = 3
        private const val LAST_SAID_MAX_AGE_S = 600

        internal fun promptNameFor(mode: AgentMode): String =
            if (mode == AgentMode.HELPER) "brain-helper" else "brain-system"

        internal fun formatRpSocialStatus(
            mode: AgentMode,
            relationships: String,
            diary: String
        ): String {
            if (mode == AgentMode.HELPER) return ""
            return buildString {
                if (diary.isNotBlank()) {
                    appendLine("=== RECENT MEMORIES (diary) ===")
                    appendLine(diary)
                }
                if (relationships.isNotBlank() && relationships != "No known players") {
                    if (isNotEmpty()) appendLine()
                    appendLine("=== PLAYER RELATIONSHIPS (let this color your tone and trust) ===")
                    appendLine(relationships)
                }
            }.trim()
        }

        internal fun formatSystemPrompt(
            template: String,
            brainToolDocs: String,
            modelSelectionDocs: String?,
            staticKnowledge: String
        ): String = buildString {
            appendLine(template)
            appendLine()
            appendLine("=== YOUR TOOLS (call these; never act in prose) ===")
            appendLine(brainToolDocs)
            appendLine()
            appendLine("Keep the end goal and operator constraints. Assign one observable milestone at a time.")
            appendLine("For unknown recipes use planObtain. Ask planStep about a specific obstacle when needed.")
            appendLine("Each planStep has fresh context. Pass relevant constraints. Do not repeat a settled question.")
            appendLine("Leave local choices to the worker. Check actual gains before advancing or changing the plan.")
            appendLine()
            appendLine("=== TASK TOOLS ===")
            appendLine("The Task always runs with a fixed slim core schema (movement, mining, obtain, craft, smelt,")
            appendLine("place/activate, combat, eat/sleep/shelter, equip/drop/container, memory, recipe, knowledge,")
            appendLine("findTools, useTool, taskDone/taskBlocked, plus scripting/vision when enabled). You own chat and goals.")
            appendLine("For specialist vanilla tools (trade, interactEntity, elytraFly, build, bridge, fillArea,")
            appendLine("barterPiglins, smithNetherite), mod-pack tools, or saved skills, the Task discovers them with")
            appendLine("findTools and calls them with useTool. Pass directTask tools=... to pre-authorize specialists")
            appendLine("in the Task's directive without changing schemas (${ToolGrants.BRAIN_ONLY.joinToString(" and ")} come only from you).")
            modelSelectionDocs?.let {
                appendLine()
                appendLine(it)
            }
            appendLine()
            appendLine("=== YOUR KNOWLEDGE LIBRARY (draw on this to brief the Task) ===")
            appendLine(staticKnowledge)
        }.trim()

        internal fun formatWorldPulse(
            stats: String,
            equipment: String,
            inventory: String,
            nearby: String,
            memory: String
        ): String = buildString {
            appendLine("=== WORLD PULSE ===")
            appendLine(stats)
            if (equipment.isNotBlank() && equipment != "No equipment" && equipment != "Not connected") {
                val oneLine = equipment.lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString(", ")
                if (oneLine.isNotEmpty()) appendLine("Equipment: $oneLine")
            }
            if (inventory.isNotBlank() && inventory != "Not connected") {
                appendLine("Inventory: $inventory")
            }
            if (nearby.isNotBlank()) {
                appendLine(nearby)
            }
            if (memory.isNotBlank()) {
                appendLine(memory)
            }
        }.trim()
    }

    fun buildSystemPrompt(): String {
        val mode = agent.config.behavior.agentMode
        val raw = agent.promptFiles.load(promptNameFor(mode))
            .replace("\$NAME", agent.profile.name)
            .let { if (mode == AgentMode.RP) it.replace("\$CHARACTER", agent.character) else it }
        val template = agent.withPrefix(raw)
        // dynamic state goes in the status note so the system prompt stays cached
        return formatSystemPrompt(template, brainToolDocs(), modelSelectionDocs(), knowledge.toText())
    }

    fun buildStatusNote(wakeNote: String?): String {
        val sb = StringBuilder()
        sb.appendLine("=== CURRENT GOALS ===")
        // Dormant projects stay in the dashboard and storage without replaying every old milestone.
        val goals = agent.goalManager.toText()
        agent.goalManager.getActiveGoal()?.let { agent.inventoryProgress(it.id) }?.let {
            sb.appendLine("Inventory now: $it. Earlier acquisitions do not prove current ownership.")
        }
        val active = goals.substringBefore("\nPaused goals:")
        sb.appendLine(if (active.startsWith("Active goals:")) active else goals.take(1200).ifEmpty { "No goals set" })
        sb.appendLine()
        if (agent.privateAssists() && agent.goalManager.getActiveGoal() != null)
            sb.appendLine("Keep the active goal. Use directTask for food, shelter and recovery, then return to the goal. Only change the main goal at the player's request. Pause or resume named subgoals by ID. Prefer build with a verified origin for floors, walls and shells over scripts or individual placements.")
        if (agent.privateAssists() && agent.goalManager.getActiveGoal()?.let { it.subGoals.isEmpty() && SurvivalRoute.parse(it.description) != null } == true)
            sb.appendLine("When gathering materials, queue one immediate recipe in directTask with then, e.g. mine 24 raw iron then='smelt 24 raw_iron', or mine stone then='craft stone_pickaxe'. Skip then for uncertain work or recovery.")
        sb.appendLine("=== TASK STATUS (what your Task agent is doing right now) ===")
        sb.appendLine(agent.taskStatusDigest())
        agent.lastSpoken?.let { said ->
            val ago = (System.currentTimeMillis() - said.at) / 1000
            if (ago < LAST_SAID_MAX_AGE_S) sb.appendLine("Last said to ${said.target ?: "everyone"} ${ago}s ago: \"${said.sent}\"")
        }
        if (agent.voice.canSpeak) sb.appendLine("Voice chat is on: say(voice=true) speaks out loud, voice=false types; left out, it follows voice.reply (by default: out loud to players nearby, typed to players far away).")
        if (agent.voice.enabled) {
            agent.voice.router.speakingNow().takeIf { it.isNotEmpty() }?.let { sb.appendLine("Talking on voice chat right now: ${it.joinToString()}") }
            if (agent.voice.output.isSpeaking) sb.appendLine("You are speaking on voice chat right now.")
        }
        sb.appendLine()
        sb.appendLine(buildWorldPulse())
        agent.worldPulseSnapshot()?.gearProgress?.let { progress ->
            sb.appendLine("Gear check from live inventory: $progress")
        }
        agent.worldPulseSnapshot()?.worldSense?.let { sense ->
            sb.appendLine()
            sb.appendLine(WorldSense.formatBrainSection(sense))
        }
        val runtimeCatalog = knowledge.dynamicCatalogText(agent.savedActions.list().map { it.name }.sorted())
        if (runtimeCatalog.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("=== LOADED MODS & SKILLS ===")
            sb.appendLine(runtimeCatalog)
        }
        val deaths = agent.memoryBank.recentDeaths().takeLast(STATUS_DEATHS)
        if (deaths.isNotEmpty()) {
            val now = System.currentTimeMillis()
            sb.appendLine()
            sb.appendLine("=== RECENT DEATHS (newest last) ===")
            deaths.forEach { sb.appendLine("- " + it.describe(now)) }
            agent.deathWatcher.recoveryStatus()?.let { sb.appendLine(it) }
        }
        val rpSocial = formatRpSocialStatus(
            mode = agent.config.behavior.agentMode,
            relationships = agent.relationships.toText(),
            diary = agent.episodicMemory.toCompactText()
        )
        if (rpSocial.isNotBlank()) {
            sb.appendLine()
            sb.appendLine(rpSocial)
        }
        if (wakeNote != null) {
            sb.appendLine()
            sb.appendLine(wakeNote)
        }
        return sb.toString().trim()
    }

    private fun buildWorldPulse(): String {
        val snap = agent.worldPulseSnapshot() ?: return "=== WORLD PULSE ===\nNot connected"
        val memory = agent.promptMemory()
        return formatWorldPulse(snap.stats, snap.equipment, snap.inventory, snap.nearby, memory)
    }

    private fun brainToolDocs(): String =
        if (agent.llmConfig.nativeToolCalls) {
            val modelInstruction = if (agent.hasMultipleTaskModels()) " Choose a model id if needed."
                else ""
            """
                |Act through native tool calls only. You may issue several in one reply (like say +
                |directTask). Give directTask one outcome, its success check and hard constraints.$modelInstruction
                |add a tools= list only to pre-authorize a specialist in the Task's directive (like tools="trade" or
                |"travelToDimension").
            """.trimMargin()
        }
        else """
        |Write each call on its own line starting with "!". Numbers bare, text in quotes; prefer
        |name=value pairs for clarity. You may issue several in one reply (like say + directTask).
        |${if (agent.hasMultipleTaskModels()) "If TASK MODEL CHOICES are shown, include model=\"id\" on directTask when a non-default executor fits." else ""}
        |Examples:
        |    !say("On it!")
        |    !directTask(objective="get full iron armor", briefing="Need 24 iron: mine iron_ore + deepslate_iron_ore at Y=16, smelt at a furnace, then craft. No furnace yet -> make one from 8 cobblestone.")
        |    !injectNote("There's lava to your west, go around it.")
        |    !stopTask()
        |    !wait()
        |Use ONLY these tools:
        |${BrainToolRegistry.signatureLines(
            includeModelParameter = agent.hasMultipleTaskModels(),
            includeFollowUp = agent.privateAssists(),
            includeCaptureView = agent.brainCanCaptureView(),
            includeQuickAction = agent.brainIncludeQuickAction(),
            includeTrust = agent.brainIncludeTrust()
        )}
    """.trimMargin()

    private fun modelSelectionDocs(): String? {
        val activeIds = agent.availableTaskModelIds().toSet()
        if (!agent.config.modelSelection.enabled || activeIds.isEmpty()) return null
        val selection = agent.config.modelSelection
        val models = selection.models
            .filter { it.enabled && it.id.trim() in activeIds }
            .distinctBy { it.id.trim() }
        if (models.size < 2) return null

        val criteria = selection.criteria.filter { it.name.isNotBlank() }
        val defaultId = selection.defaultTaskModel.trim()
            .takeIf { it in activeIds }
            ?: models.first().id.trim()

        return buildString {
            appendLine("=== TASK MODEL CHOICES (pick one with directTask model=...) ===")
            appendLine("When assigning a Task directive, choose the executor model whose scores fit the work.")
            appendLine("Scores are user-configured and higher is always better; for cost, higher means cheaper/better value.")
            appendLine("If you omit model=, the default is `$defaultId`. Use exact model ids.")
            if (criteria.isNotEmpty()) {
                appendLine()
                appendLine("| Criterion | Meaning | Prioritize when |")
                appendLine("| --- | --- | --- |")
                for (criterion in criteria) {
                    appendLine("| ${cell(criterion.name)} | ${cell(criterion.description)} | ${cell(criterion.whenToPrioritize)} |")
                }
            }
            appendLine()
            appendLine("| Model id | Provider/model | Scores | Notes |")
            appendLine("| --- | --- | --- | --- |")
            for (model in models) {
                val id = model.id.trim()
                val scoreText = scoreSummary(model.scores, criteria.map { it.name })
                appendLine("| ${cell(id)} | ${cell("${model.llm.provider}/${model.llm.model}")} | ${cell(scoreText)} | ${cell(model.notes)} |")
            }
            appendLine()
            appendLine("Selection examples:")
            appendLine("- Simple known action or cheap continuation: prioritize speed and cost; use a fast/cheap model.")
            appendLine("- Long resource chain, blocker recovery, danger, or unclear player intent: prioritize intelligence and knowledge over cost.")
            appendLine("- Build design, naming, style, or social nuance: prioritize creativity, with enough intelligence to plan tools correctly.")
            appendLine("- If the Task just failed or looped, upgrade to a more intelligent/knowledgeable model and change the approach.")
            appendLine("Call example: directTask(objective=\"mine 24 iron ore\", briefing=\"...\", model=\"$defaultId\").")
        }.trim()
    }

    private fun scoreSummary(scores: Map<String, Int>, orderedCriteria: List<String>): String {
        val ordered = orderedCriteria.mapNotNull { name -> scores[name]?.let { "$name=$it" } }
        val extras = scores.entries
            .filter { (name, _) -> name !in orderedCriteria }
            .sortedBy { it.key }
            .map { (name, value) -> "$name=$value" }
        return (ordered + extras).joinToString(", ").ifBlank { "(no scores)" }
    }

    private fun cell(text: String): String =
        text.replace('\n', ' ').replace('|', '/').ifBlank { " " }
}
