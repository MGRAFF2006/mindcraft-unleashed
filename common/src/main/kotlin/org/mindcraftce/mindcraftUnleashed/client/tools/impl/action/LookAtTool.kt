package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object LookAtTool : Tool {
    override val name = "lookAt"
    override val description = "Look at specific coordinates"
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"

        val player = agent.client.player ?: return "Not connected"

        onMainThread { player.aimAt(Vec3(x + 0.5, y + 0.5, z + 0.5)) }

        return "Looking at ($x, $y, $z)"
    }
}
