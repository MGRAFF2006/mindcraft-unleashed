package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool

object CraftTool : TypedTool {
    override val name = "craft"
    override val description = "Craft an item. Handles everything itself: uses your 2x2 inventory grid for " +
        "small recipes, or finds/places/crafts a crafting table for 3x3 recipes. If materials are missing " +
        "it returns exactly what you are short. No need to manage crafting tables yourself"
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to craft, like 'oak_planks', 'stone_pickaxe'"),
        ToolParameter("count", "integer", "Number to craft", required = false),
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val itemName = args.stringArg("item") ?: return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
        val count = args.intArg("count") ?: 1
        val itemId = ItemNames.resolve(itemName) ?: return ToolResult.failed("No item named '$itemName'", ToolCodes.BAD_ARGS)

        val suggestAcquisition = onMainThread { agent.activeSurvivalHelper() }
        val result = agent.crafting.craft(itemId, count, suggestAcquisition)
        return if (result.success) ToolResult.ok(result.message) else ToolResult.failed(result.message, ToolCodes.CRAFT_FAILED)
    }
}
