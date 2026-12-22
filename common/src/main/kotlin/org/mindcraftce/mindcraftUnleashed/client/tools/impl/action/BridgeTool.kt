package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import net.minecraft.core.Direction
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object BridgeTool : Tool {
    override val name = "bridge"
    override val description = "Build a flat bridge of blocks across a gap in a horizontal direction"
    override val parameters = listOf(
        ToolParameter("block", "string", "Block to bridge with, like 'cobblestone'"),
        ToolParameter(
            "direction", "string", "Direction to build: north, south, east, west, or forward",
            enum = listOf("north", "south", "east", "west", "forward")
        ),
        ToolParameter("length", "integer", "How many blocks long"),
        ToolParameter("lavaOre", "string", "For a short lava gap, name the exposed ore on the far bank. " +
            "Places 1–3 blocks from dry ground without moving (singleplayer survival helper only).", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val block = args.stringArg("block") ?: return "No block provided"
        val directionName = args.stringArg("direction")?.lowercase() ?: return "No direction provided"
        val length = args.intArg("length") ?: return "No length provided"
        val player = agent.client.player ?: return "Not connected"

        val dir = when (directionName) {
            "forward" -> player.direction
            "north" -> Direction.NORTH
            "south" -> Direction.SOUTH
            "east" -> Direction.EAST
            "west" -> Direction.WEST
            else -> return "Invalid direction '$directionName'"
        }

        if ("lavaOre" in args) {
            val ore = args.stringArg("lavaOre")?.takeIf { it.endsWith("_ore") }
                ?: return "Blocker: Expected an exposed ore name for a lava bridge."
            return LavaBridge.build(agent, block, dir, length, ore)
        }
        if (agent.inventoryOps.findItem(Identifier.parse(block)) == null) return "No '$block' in inventory"
        val placed = agent.building.bridge(Identifier.parse(block), dir, length)
        return "Bridged $placed/$length blocks ${dir.serializedName} with $block"
    }
}
