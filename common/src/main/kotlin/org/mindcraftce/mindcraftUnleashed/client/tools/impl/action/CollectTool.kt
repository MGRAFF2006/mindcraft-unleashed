package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import kotlinx.coroutines.delay
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object CollectTool : Tool {
    override val name = "collect"
    override val description = "Walk to and pick up nearby item drops"
    override val parameters = listOf(
        ToolParameter("radius", "integer", "Search radius in blocks (default 16)", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val world = agent.client.level ?: return "Not connected"
        val player = agent.client.player ?: return "Not connected"
        val radius = args.intArg("radius") ?: 16
        val radiusSq = (radius * radius).toDouble()

        val items = world.entitiesForRendering()
            .filterIsInstance<ItemEntity>()
            .filter { it.distanceToSqr(player) <= radiusSq }
            .sortedBy { it.distanceToSqr(player) }

        if (items.isEmpty()) return "No item drops within $radius blocks"

        val before = InventorySnapshot.take(player)

        for (item in items.take(15)) {
            if (item.isRemoved) continue
            val result = agent.navigation.goTo(item.blockPosition())
            if (result == PathResult.SUCCESS) {
                val pickupStart = System.currentTimeMillis()
                while (!item.isRemoved && System.currentTimeMillis() - pickupStart < 1500) {
                    delay(100)
                }
            }
        }

        val after = InventorySnapshot.take(player)
        val diff = InventorySnapshot.diff(before, after)
        val gains = InventorySnapshot.formatGains(diff)

        return if (gains == "nothing") "Walked to nearby items but picked up nothing"
        else "Collected: $gains"
    }
}
