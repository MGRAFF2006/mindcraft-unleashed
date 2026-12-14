package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ObtainTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object PlanObtainTool : Tool {
    override val name = "planObtain"
    override val description = "Preview the full acquisition plan (crafting tree, missing raw materials, " +
        "smelting/machine/mining steps) for an item without doing anything. Use this to verify prerequisites " +
        "and write accurate briefings before calling directTask."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to plan, like 'iron_pickaxe', 'obsidian'"),
        ToolParameter("count", "integer", "How many (default 1)", required = false)
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val itemName = args.stringArg("item")?.takeIf { it.isNotBlank() } ?: return "No item specified"
        val count = (args.intArg("count") ?: 1).coerceAtLeast(1)
        val target = ItemNames.resolve(itemName) ?: return "Invalid item id '$itemName'"
        // warm recipe index off the render thread before reading inventory/recipeBook on main
        RecipeIndex.data()
        return onMainThread { ObtainTool.describePlan(agent, target, count) }
    }
}
