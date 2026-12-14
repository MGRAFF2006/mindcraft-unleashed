package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object TradeTool : Tool {
    override val name = "trade"
    override val description =
        "Trade with the nearest villager/wandering trader. Use listTrades first to get the trade " +
        "index. You must already have the required payment items in your inventory."
    override val parameters = listOf(
        ToolParameter("index", "integer", "Trade index from listTrades (starts at 0)"),
        ToolParameter("count", "integer", "How many times to perform the trade", required = false),
        ToolParameter("entityType", "string", "Trader type (default 'villager')", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val index = args.intArg("index") ?: return "No trade index provided"
        val count = args.intArg("count") ?: 1
        val entityType = args.stringArg("entityType") ?: "villager"
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return "No '$entityType' found nearby"

        val (traded, note) = agent.trading.trade(entity, index, count.coerceIn(1, 64))
        return when {
            traded == 0 -> "Did not trade: $note"
            note == "ok" -> "Completed trade $index x$traded"
            else -> "Completed trade $index x$traded ($note)"
        }
    }
}
