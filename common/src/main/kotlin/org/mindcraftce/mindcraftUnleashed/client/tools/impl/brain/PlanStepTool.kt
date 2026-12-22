package org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.History
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object PlanStepTool : Tool {
    override val name = "planStep"
    override val description = "Ask a fresh adviser about one uncertain milestone or blocker. " +
        "Returns a possible outcome, check and fallback without acting. Use planObtain for item recipes."
    override val parameters = listOf(
        ToolParameter("question", description = "One focused question about a milestone or blocker"),
        ToolParameter("constraints", description = "Operator limits and relevant earlier findings", required = false)
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val question = args.stringArg("question")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return "planStep needs a focused question."
        val advice = brief(agent, question, args.stringArg("constraints").orEmpty())
            ?: return "No advice available. Use observed state and existing constraints without retrying this question."
        return "Optional advice only. Check against the operator's request and current conditions.\n$advice"
    }

    suspend fun brief(agent: Agent, objective: String, constraints: String): String? {
        val context = observations(
            agent.goalManager.getActiveGoal()?.description, agent.worldPulseSnapshot(), agent.history.recentOutcomes(3)
        )
        return agent.planner.brief(agent.llmConfig, objective, constraints, context)
    }

    // Work from the last main-thread snapshot. Never copy player chat or the coordinator transcript.
    internal fun observations(goal: String?, pulse: Agent.WorldPulseSnapshot?, outcomes: List<History.ToolOutcome>): String =
        buildString {
            goal?.let { appendLine("Active goal: ${it.take(300)}") }
            pulse?.let {
                appendLine(it.stats.take(200))
                appendLine("Equipment: ${it.equipment.take(160)}")
                appendLine("Inventory: ${it.inventory.take(480)}")
                appendLine(it.nearby.take(300))
            }
            for (outcome in outcomes.takeLast(3)) {
                val detail = outcome.blocker ?: outcome.code
                append("${outcome.name.take(36)} (${outcome.status.wire})")
                if (detail != null) append(" ${detail.take(120)}")
                appendLine()
            }
        }.trim()
}
