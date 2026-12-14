package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ListTradesTool : Tool {
    override val name = "listTrades"
    override val description =
        "Walk up to the nearest villager (or wandering trader) and list its trades with their " +
        "index numbers, so you can pick one to execute with the trade tool."
    override val parameters = listOf(
        ToolParameter("entityType", "string", "Trader type (default 'villager')", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val entityType = args.stringArg("entityType") ?: "villager"
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return "No '$entityType' found nearby"

        val offers = agent.trading.listOffers(entity)
            ?: return "Could not open trades (is it a baby/unemployed villager, or out of reach?)"
        if (offers.isEmpty()) return "$entityType opened its trade screen but sent no offers within 3s (server lag?); try listTrades again"
        return "Trades for $entityType:\n" + offers.joinToString("\n") { it.describe() }
    }
}
