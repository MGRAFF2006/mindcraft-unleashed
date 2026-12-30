package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.world.invalidBlock
import org.mindcraftce.mindcraftUnleashed.client.world.PlayerSight
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.MiningRequirements
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import kotlin.math.roundToInt
import kotlin.math.sqrt

object FindBlocksTool : Tool {
    override val name = "findBlocks"
    override val description = "Search for a block type or a comma-separated list. Fair play searches visible blocks only. " +
        "Omit 'block' to list nearby types."
    override val parameters = listOf(
        ToolParameter("block", "string", "Block type to find, like 'diamond_ore', 'chest', 'spawner', or a " +
            "comma-separated list, like 'iron_ore,deepslate_iron_ore'. Omit to list all nearby block types instead", required = false),
        ToolParameter("maxCount", "integer", "Maximum number of results (default 10)", required = false),
        ToolParameter("radius", "integer", "Search radius in blocks (default 128; 16 when listing nearby)", required = false)
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        fun searchRadius(default: Int) = (args.intArg("radius") ?: default).let {
            if (agent.fairPlay) it.coerceIn(1, PlayerSight.RANGE) else it
        }
        val blockNames = args.listArg("block")
            ?: return agent.botState.getNearbyBlocksText(searchRadius(16))
        blockNames.firstNotNullOfOrNull { invalidBlock(it) }?.let { return "Error: $it" }
        val maxCount = (args.intArg("maxCount") ?: 10).coerceAtLeast(0)
        val radius = searchRadius(128)
        val label = blockNames.joinToString("/")

        val player = agent.client.player ?: return "Not connected"
        val playerPos = player.blockPosition()
        val results = blockNames.flatMap { name ->
            agent.worldReader.findBlocksFast(Identifier.parse(name), maxCount, radius).map { it to name }
        }.sortedBy { playerPos.distSqr(it.first) }.take(maxCount)

        val toolNotes = blockNames.mapNotNull { name -> MiningRequirements.describeForSearch(agent, name)?.let { name to it } }

        if (results.isEmpty()) {
            val base = if (agent.fairPlay) "No visible $label within $radius blocks. Move to a new viewpoint or uncover more terrain."
                else "No ${blockNames.joinToString(", ") { "'$it'" }} found within $radius blocks"
            return if (toolNotes.isEmpty()) base
                else "$base (note: ${toolNotes.joinToString("; ") { (name, note) -> "$name $note" }})"
        }

        // only show the nearest 3 to keep history small
        val nearest = results.take(3)
        val coords = nearest.joinToString("; ") { (pos, name) ->
            val type = if (blockNames.size > 1) "$name " else ""
            "$type(${pos.x}, ${pos.y}, ${pos.z}) ${sqrt(playerPos.distSqr(pos)).roundToInt()} away"
        }
        val more = results.size - nearest.size
        return buildString {
            append("Found ${results.size} $label within $radius blocks")
            if (toolNotes.isNotEmpty()) append(": " + toolNotes.joinToString("; ") { (name, note) ->
                if (blockNames.size > 1) "$name $note" else note
            })
            append(". Nearest: $coords")
            if (more > 0) append(" (+$more more)")
        }
    }
}
