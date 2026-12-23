package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object DropTool : Tool {
    override val name = "drop"
    override val description = "Drop items from your inventory. Pass item='...' to drop a specific item, or junk=true to safely drop low-value clutter when bags are full (never drops gear, food, or valuables)."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to drop, like 'cobblestone' (omit when using junk=true)", required = false),
        ToolParameter("count", "integer", "Number to drop (default 1), or target free slots with junk=true (default 6)", required = false),
        ToolParameter("junk", "boolean", "If true, safely drop low-value clutter to free bag space", required = false)
    )
    override val isAction = true

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult =
        dropResult(execute(agent, args)) {
            onMainThread {
                agent.activeSurvivalHelper() && (agent.client.player?.inventory?.freeSlot ?: 0) < 0
            }
        }

    // The local guard intercepts execute. Keep its refusal and never turn a named request into a discard.
    internal suspend fun dropResult(text: String, fullHelper: suspend () -> Boolean): ToolResult {
        val refusal = "Error: dropping named items is disabled."
        if (!text.startsWith(refusal) || !fullHelper()) return ToolResult.fromText(text)
        return ToolResult.fromText(
            "$refusal For bag space on safe open ground, call drop(junk=true) without item or count. " +
                "To store specific items, use your own chest."
        )
    }

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (args.boolArg("junk")) {
            return clearClutter(agent, (args.intArg("count") ?: 6).coerceIn(2, 18))
        }

        val itemName = args.stringArg("item") ?: return "No item specified (provide 'item' or junk=true)"
        val count = args.intArg("count") ?: 1
        val itemId = ItemNames.resolve(itemName) ?: return "No item named '$itemName'"
        val dropped = agent.inventoryOps.drop(itemId, count)
        return if (dropped > 0) "Dropped $dropped $itemName"
        else "No '$itemName' found in inventory to drop"
    }
}
