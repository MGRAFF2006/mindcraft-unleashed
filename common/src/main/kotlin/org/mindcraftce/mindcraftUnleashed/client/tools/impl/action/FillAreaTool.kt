package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Building
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacedBlocks
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object FillAreaTool : Tool {
    override val name = "fillArea"
    override val description =
        "Fill the empty (air) cells of a box region with a block, between two corners, or pass " +
        "block='air' to instead mine out (clear) every block in the region (blocks you placed yourself stay unless " +
        "breakPlaced=true), or block='farmland' to till the grass/dirt of the box with a hoe where it lies (give the " +
        "ground layer's y; nothing is dug out) and pour a water source into its center if the field would be dry. " +
        "Max ${Building.MAX_AREA} cells per call."
    override val parameters = listOf(
        ToolParameter("block", "string", "Block to fill with, like 'cobblestone'; use 'air' to clear " +
            "(mine out) the whole region instead"),
        ToolParameter("x1", "integer", "First corner X"),
        ToolParameter("y1", "integer", "First corner Y"),
        ToolParameter("z1", "integer", "First corner Z"),
        ToolParameter("x2", "integer", "Second corner X"),
        ToolParameter("y2", "integer", "Second corner Y"),
        ToolParameter("z2", "integer", "Second corner Z"),
        ToolParameter("breakPlaced", "boolean", "With block='air': also break blocks you placed yourself (default false)", required = false),
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val block = args.stringArg("block") ?: return "No block provided"
        val c = listOf("x1", "y1", "z1", "x2", "y2", "z2").map { args.intArg(it) ?: return "Invalid coordinates" }
        val a = BlockPos(c[0], c[1], c[2])
        val b = BlockPos(c[3], c[4], c[5])
        val tooLarge = "Region too large (> ${Building.MAX_AREA} cells). Use a smaller box."
        if (agent.fairPlay && !onMainThread {
            agent.worldReader.canSee(a) && agent.worldReader.canSee(b) &&
                BlockPos.betweenClosed(a, b).asSequence().take(Building.MAX_AREA + 1).all { agent.worldReader.canSee(it) }
        }) return "Blocker: Some cells are out of sight. Work on one visible layer at a time."
        if (block.equals("air", ignoreCase = true)) {
            val r = agent.building.clearArea(a, b, args.boolArg("breakPlaced")) ?: return tooLarge
            if (r.broken == 0 && r.spared > 0)
                return PlacedBlocks.refusal(if (r.spared == 1) "the one block in that region was" else "all ${r.spared} blocks in that region were")
            return "Cleared ${r.broken} blocks from the region" +
                if (r.spared > 0) "; left ${r.spared} blocks you placed yourself standing (breakPlaced=true breaks them)" else ""
        }
        if (block.removePrefix("minecraft:").equals("farmland", ignoreCase = true)) return agent.building.tillArea(a, b, visibleOnly = agent.fairPlay) ?: tooLarge
        if (agent.inventoryOps.findItem(Identifier.parse(block)) == null) return "No '$block' in inventory"
        val placed = agent.building.fillArea(Identifier.parse(block), a, b)
        return if (placed < 0) tooLarge else "Filled $placed air cells with $block"
    }
}
