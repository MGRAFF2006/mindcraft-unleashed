package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.world.entity.EquipmentSlot
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object EquipTool : Tool {
    override val name = "equip"
    override val description =
        "Equip an item: holds tools/weapons in the main hand, wears armor on the body, " +
        "or places an item (shield, totem) in the off-hand. Armor is auto-detected; set " +
        "slot only to override (like slot='offhand')."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to equip, like 'diamond_sword', 'iron_chestplate', 'shield'"),
        ToolParameter(
            "slot", "string",
            "Optional target slot. Omit for auto (armor worn, everything else held).",
            required = false,
            enum = listOf("hand", "offhand", "head", "chest", "legs", "feet")
        )
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val itemName = args.stringArg("item") ?: return "No item specified"
        val itemId = ItemNames.resolve(itemName) ?: return "No item named '$itemName'"
        val target = args.stringArg("slot")?.lowercase()

        val success = when (target) {
            null, "" -> agent.inventoryOps.equip(itemId)
            "hand", "mainhand" -> agent.inventoryOps.equipToSlot(itemId, EquipmentSlot.MAINHAND)
            "offhand" -> agent.inventoryOps.equipToOffhand(itemId)
            "head" -> agent.inventoryOps.equipToSlot(itemId, EquipmentSlot.HEAD)
            "chest" -> agent.inventoryOps.equipToSlot(itemId, EquipmentSlot.CHEST)
            "legs" -> agent.inventoryOps.equipToSlot(itemId, EquipmentSlot.LEGS)
            "feet" -> agent.inventoryOps.equipToSlot(itemId, EquipmentSlot.FEET)
            else -> return "Unknown slot '$target'"
        }

        val where = when (target) {
            null, "", "hand", "mainhand" -> "to hand"
            "offhand" -> "to off-hand"
            else -> "to $target"
        }
        return if (success) "Equipped $itemName $where" else "No '$itemName' in inventory"
    }
}
