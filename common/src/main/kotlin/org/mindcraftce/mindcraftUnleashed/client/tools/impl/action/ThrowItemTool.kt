package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ThrowItemTool : Tool {
    override val name = "throwItem"
    override val description =
        "Throw a usable item: ender pearl (teleport), snowball/egg, or a splash/lingering potion. " +
        "Aims at the nearest matching entity if entityType is given, otherwise straight ahead."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to throw, like 'ender_pearl', 'snowball', 'splash_potion'"),
        ToolParameter("entityType", "string", "Optional target to aim at, like 'zombie'", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val itemName = args.stringArg("item") ?: return "No item specified"
        if (!agent.inventoryOps.equip(Identifier.parse(itemName))) {
            return "No '$itemName' in inventory"
        }
        val target = args.stringArg("entityType")?.let {
            agent.worldReader.findNearestEntity(it)
                ?: if (agent.fairPlay) return "Blocker: No visible $it. Item kept." else null
        }
        return combatReport(agent.combat.throwAt(target))
    }
}
