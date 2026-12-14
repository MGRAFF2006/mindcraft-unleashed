package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.skills.findSlot
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import kotlinx.coroutines.delay
import net.minecraft.world.inventory.SmithingMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object SmithNetheriteTool : Tool {
    override val name = "smithNetherite"
    override val description = "Upgrade a DIAMOND tool/armor piece to netherite at a smithing table. " +
        "Needs in inventory: the diamond item, 1 netherite_ingot, and 1 " +
        "netherite_upgrade_smithing_template (bastion loot). Finds a nearby smithing table or " +
        "crafts+places one (2 iron + 4 planks)."
    override val parameters = listOf(
        ToolParameter("item", "string", "Diamond item to upgrade, like 'diamond_pickaxe', 'diamond_chestplate'")
    )
    override val isAction = true
    override val timeoutMs = 120_000L

    private val TEMPLATE = Identifier.parse("netherite_upgrade_smithing_template")
    private val INGOT = Identifier.parse("netherite_ingot")
    private val TABLE = Identifier.parse("smithing_table")

    private const val SLOT_TEMPLATE = 0
    private const val SLOT_BASE = 1
    private const val SLOT_MATERIAL = 2
    private const val SLOT_OUTPUT = 3
    private const val INV_START = 4
    private const val INV_END = 39

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val baseName = args.stringArg("item")?.takeIf { it.isNotBlank() }
            ?: return "No item specified: pass the diamond item to upgrade, like 'diamond_pickaxe'"
        if (!baseName.startsWith("diamond_")) {
            return "Only diamond gear upgrades to netherite (got '$baseName'). Upgrade the diamond version."
        }
        val base = Identifier.parse(baseName)
        val result = Identifier.parse(baseName.replaceFirst("diamond_", "netherite_"))
        val player = agent.client.player ?: return "Not connected"

        if (agent.inventoryOps.findItem(base) == null)
            return "No '$baseName' in inventory; obtain it first."
        if (agent.inventoryOps.findItem(INGOT) == null)
            return "No netherite_ingot: obtain netherite_ingot (mines ancient debris at Y~15 " +
                "with a diamond pickaxe, smelts 4 scrap, adds 4 gold ingots)."
        if (agent.inventoryOps.findItem(TEMPLATE) == null)
            return "No netherite_upgrade_smithing_template: it is bastion-remnant chest loot " +
                "(nether) and cannot be crafted; loot one, then call smithNetherite again."

        var tablePos = agent.worldReader.findBlocksFast(TABLE, 1, 16).firstOrNull()
        if (tablePos == null) {
            if (agent.inventoryOps.findItem(TABLE) == null) {
                val r = agent.crafting.craft(TABLE, 1)
                if (!r.success) return "No smithing table nearby and crafting one failed: ${r.message}"
            }
            tablePos = agent.building.placeNearby(TABLE)
                ?: return "Couldn't place the smithing table; clear some ground next to you and retry"
        }

        agent.navigation.goToGetBlock(tablePos)
        val handler = agent.blockInteraction.interactAndAwait(tablePos) as? SmithingMenu
            ?: return "Couldn't open the smithing table at (${tablePos.x}, ${tablePos.y}, ${tablePos.z})"

        try {
            val syncId = handler.containerId
            for ((itemId, target) in listOf(TEMPLATE to SLOT_TEMPLATE, base to SLOT_BASE, INGOT to SLOT_MATERIAL)) {
                val src = handler.findSlot(itemId, INV_START..INV_END)
                    ?: return "Lost '${itemId.path}' while the smithing screen was open"
                onMainThread {
                    agent.client.gameMode?.handleContainerInput(syncId, src, 0, ContainerInput.PICKUP, player)
                    agent.client.gameMode?.handleContainerInput(syncId, target, 0, ContainerInput.PICKUP, player)
                }
                delay(100)
            }

            val ready = awaitUntil(3000) { !handler.slots[SLOT_OUTPUT].item.isEmpty }
            if (!ready) return "The smithing table produced no output: inputs may be invalid " +
                "(template + $baseName + netherite_ingot)"

            onMainThread {
                agent.client.gameMode?.handleContainerInput(syncId, SLOT_OUTPUT, 0, ContainerInput.QUICK_MOVE, player)
            }
            delay(150)
        } finally {
            onMainThread { player.closeContainer() }
        }

        return if (agent.inventoryOps.findItem(result) != null)
            "Upgraded $baseName to ${result.path} (template and ingot consumed)."
        else
            "Smithing finished but no ${result.path} in inventory; check the smithing table."
    }
}
