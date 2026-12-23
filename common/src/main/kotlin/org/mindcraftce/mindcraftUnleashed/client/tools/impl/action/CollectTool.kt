package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg

object CollectTool : TypedTool {
    override val name = "collect"
    override val description = "Pick up loose item drops near you. Does not gather blocks from the terrain. " +
        "Use the default radius unless you need a smaller search. If nothing is gained, change approach or gather fresh resources."
    override val parameters = listOf(
        ToolParameter("radius", "integer", "Search radius in blocks (default 16)", required = false)
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val radius = if ("radius" in args) args.intArg("radius") else 16
        if (radius == null || radius < 1) return ToolResult.failed("Use a positive radius in blocks.", ToolCodes.BAD_ARGS)
        val context = currentCoroutineContext()
        return DropPickup.sweep(agent, radius.toDouble(), observe = { visible ->
            if (context.isActive) agent.deathWatcher.observeCollection(radius, visible) else null
        }, pickupHint = { gains -> SmeltTool.pickupHint(agent, gains) }).result
    }
}
