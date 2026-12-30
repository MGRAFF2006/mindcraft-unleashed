package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object SurvivalAssistTool : TypedTool {
    override val name = "survivalAssist"
    override val description = "Private survival automates combat, refill, quiet alerts, construction, shields, banking, trip preparation and detours. " +
        "Only if interfering, pause one for 120s. Pausing combat keeps escape enabled."
    override val isAction = false
    override val parameters = listOf(
        ToolParameter("feature", description = "quiet suppresses routine alerts", enum = Feature.entries.map { it.name.lowercase() }),
        ToolParameter("action", description = "Temporary override", enum = listOf("pause", "resume", "status")),
    )

    // Game mode, LAN publication and operator settings can change without another join.
    internal fun syncRegistration(enabled: Boolean) {
        val existing = ToolRegistry.get(name)
        if (enabled && existing == null) ToolRegistry.register(this)
        if (!enabled && existing === this) ToolRegistry.unregister(name)
    }

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val feature = Feature.entries.firstOrNull { it.name.lowercase() == args.stringArg("feature") }
            ?: return ToolResult.failed("Choose one of ${Feature.entries.joinToString { it.name.lowercase() }}.", ToolCodes.BAD_ARGS)
        val action = args.stringArg("action").orEmpty()
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        val player = agent.client.player
        return onMainThread {
            if (!context.isActive || generation != agent.brain.currentGeneration() ||
                agent.client.player !== player || player?.isAlive != true || !agent.privateAssists() ||
                agent.client.isPaused || BrainEventBus.isPaused.get())
                return@onMainThread ToolResult.cancelled("Needs an unpaused private survival session.")
            val state = agent.assists.update(feature, action)
                ?: return@onMainThread ToolResult.failed("Choose pause, resume or status.", ToolCodes.BAD_ARGS)
            if (action != "status") BrainEventBus.emit("survival_assist", mapOf("state" to state))
            ToolResult.ok(state)
        }
    }
}
