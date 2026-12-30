package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.entity.SignBlockEntity
import org.mindcraftce.mindcraftUnleashed.client.compat.sideTexts
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ReadSignTool : Tool {
    override val name = "readSign"
    override val description = "Read the text written on a sign at the given coordinates"
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"
        return onMainThread {
            val pos = BlockPos(x, y, z)
            val lines = if (agent.fairPlay) {
                val player = agent.client.player ?: return@onMainThread "Not connected"
                if (!agent.worldReader.canSee(pos)) return@onMainThread "($x, $y, $z) is out of sight"
                val sign = agent.client.level?.getBlockEntity(pos) as? SignBlockEntity
                    ?: return@onMainThread "No sign at ($x, $y, $z)"
                val side = sign.sideTexts()[if (sign.isFacingFrontText(player)) 0 else 1]
                side.getMessages(false).map { it.string }.filter { it.isNotBlank() }
            } else agent.blockInteraction.readSign(pos) ?: return@onMainThread "No sign at ($x, $y, $z)"
            if (lines.isEmpty()) "The sign at ($x, $y, $z) is blank"
            else "Sign at ($x, $y, $z): " + lines.joinToString(" / ")
        }
    }
}
