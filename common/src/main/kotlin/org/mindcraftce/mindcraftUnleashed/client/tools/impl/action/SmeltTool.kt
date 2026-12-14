package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool

object SmeltTool : TypedTool {
    override val name = "smelt"
    override val description = "Smelt items. Handles everything itself: finds the nearest usable furnace, or " +
        "places/crafts one if there's none free, adds fuel from your inventory, and collects the output. " +
        "Returns a clear reason if you lack the item or fuel. No need to manage furnaces yourself"
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to smelt, like 'raw_iron', 'cobblestone'"),
        ToolParameter("count", "integer", "Number to smelt", required = false),
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val itemName = args.stringArg("item") ?: return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
        val count = args.intArg("count") ?: 1
        val itemId = ItemNames.resolve(itemName) ?: return ToolResult.failed("No item named '$itemName'", ToolCodes.BAD_ARGS)

        val result = agent.crafting.smelt(itemId, count)
        return when {
            !result.success -> ToolResult.failed(result.message, ToolCodes.SMELT_FAILED)
            result.amountSmelted < count -> ToolResult.partial(result.message, ToolCodes.INCOMPLETE)
            else -> ToolResult.ok(result.message)
        }
    }
}
