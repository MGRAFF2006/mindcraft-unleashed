package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.agent.assistsActive
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object SurvivalAssistTool : TypedTool {
    override val name = "survivalAssist"
    override val description = "Private survival handles close fights, hotbar refill and routine retreat alerts locally. " +
        "Only if interfering, pause one for 120s. Pausing combat keeps escape enabled."
    override val isAction = false
    override val parameters = listOf(
        ToolParameter("feature", description = "quiet suppresses routine alerts", enum = Feature.entries.map { it.name.lowercase() }),
        ToolParameter("action", description = "Temporary override", enum = listOf("pause", "resume", "status")),
    )

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val feature = Feature.entries.firstOrNull { it.name.lowercase() == args.stringArg("feature") }
            ?: return ToolResult.failed("Choose combat, refill or quiet.", ToolCodes.BAD_ARGS)
        val action = args.stringArg("action").orEmpty()
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        val player = agent.client.player
        return onMainThread {
            if (!context.isActive || generation != agent.brain.currentGeneration() ||
                agent.client.player !== player || !agent.assistsActive())
                return@onMainThread ToolResult.cancelled("Needs an active private survival goal.")
            val state = agent.assists.update(feature, action)
                ?: return@onMainThread ToolResult.failed("Choose pause, resume or status.", ToolCodes.BAD_ARGS)
            if (action != "status") BrainEventBus.emit("survival_assist", mapOf("state" to state))
            ToolResult.ok(state)
        }
    }
}
