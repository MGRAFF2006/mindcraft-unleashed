package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates

object BlockInfoTool : Tool {
    override val name = "blockInfo"
    override val description = "Read a block's id and state properties (facing, lit, powered, age, a modded " +
        "machine's own properties) and its block entity type, without moving."
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"
        return onMainThread {
            val level = agent.client.level ?: return@onMainThread "Not connected"
            val pos = BlockPos(x, y, z)
            if (!agent.worldReader.canSee(pos)) return@onMainThread "($x, $y, $z) is out of sight"
            if (!level.isLoaded(pos)) return@onMainThread "($x, $y, $z) is not loaded"
            "($x, $y, $z): " + BlockStates.read(level, pos).describe()
        }
    }
}
