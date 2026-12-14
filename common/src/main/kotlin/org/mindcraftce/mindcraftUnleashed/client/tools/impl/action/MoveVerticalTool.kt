package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object MoveVerticalTool : Tool {
    override val name = "moveVertical"
    override val description = "Move straight up (pillar by placing blocks beneath you) or down " +
        "(dig; stops automatically over lava or a long drop)."
    override val parameters = listOf(
        ToolParameter("direction", "string", "Which way", enum = listOf("up", "down")),
        ToolParameter("distance", "integer", "How many blocks"),
        ToolParameter("block", "string", "Block to pillar up with, like 'cobblestone' (up only)", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val distance = args.intArg("distance") ?: return "No distance provided"
        return when (args.stringArg("direction")?.lowercase()) {
            "up" -> {
                val block = args.stringArg("block") ?: return "Pillaring up needs a 'block' to place, like 'cobblestone'"
                if (agent.inventoryOps.findItem(Identifier.parse(block)) == null) return "No '$block' in inventory"
                "Pillared up ${agent.building.pillarUp(Identifier.parse(block), distance)}/$distance blocks with $block"
            }
            "down" -> {
                val dug = agent.building.digDown(distance)
                if (dug == distance) "Dug down $dug blocks"
                else "Dug down $dug/$distance blocks then stopped (hazard or unbreakable block below)"
            }
            else -> "Unknown direction: use up or down"
        }
    }
}
