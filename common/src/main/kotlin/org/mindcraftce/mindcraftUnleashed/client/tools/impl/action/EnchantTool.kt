package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.sync.withLock
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.EnchantmentMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantment
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.skills.playerHandlerSlot
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult.Companion.failed
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object EnchantTool : TypedTool {
    override val name = "enchant"
    override val description = "Enchant one tool, weapon or armor piece (including worn armor) using XP and " +
        "lapis_lazuli. Uses a nearby enchanting_table or places one from inventory. Reports the actual enchantments."
    override val parameters = listOf(
        ToolParameter("item", "string", "Unenchanted gear, e.g. diamond_pickaxe or diamond_chestplate"),
        ToolParameter("tier", "integer", "Table row 1-3. Spends that many levels and lapis. " +
            "Omit for the cheapest affordable offer.", required = false)
    )
    override val isAction = true
    override val timeoutMs = 120_000L

    private val TABLE = Identifier.parse("enchanting_table")
    private val LAPIS = Identifier.parse("lapis_lazuli")
    private const val GEAR_SLOT = 0
    private const val LAPIS_SLOT = 1
    private const val SYNC_MS = 3_000L

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val item = args.stringArg("item")?.let(ItemNames::resolve)
            ?: return failed("Specify an item to enchant, e.g. diamond_pickaxe", ToolCodes.BAD_ARGS)
        val tier = args["tier"]?.let {
            it.toString().trim().toIntOrNull()?.takeIf { n -> n in 1..3 }
                ?: return failed("Choose tier 1, 2 or 3, or omit it", ToolCodes.BAD_ARGS)
        }
        val player = agent.client.player ?: return failed("Not connected", ToolCodes.NOT_CONNECTED)
        val required = tier ?: 1
        val inv = player.inventory
        // Prefer worn gear over a spare of the same type.
        fun gear() = inv.nonEmptyStacks().lastOrNull { (index, stack) ->
            index < Inventory.SLOT_OFFHAND && stack.itemId == item && stack.isEnchantable && stack.maxStackSize == 1
        }
        val problem = onMainThread {
            val lapis = inv.nonEquipmentItems.filter { it.itemId == LAPIS }.sumOf { it.count }
            when {
                player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty ->
                    failed("Close the current menu and clear the cursor first", ToolCodes.OPEN_FAILED)
                gear() == null -> failed("Need unenchanted ${item.path} in inventory or worn. " +
                    "Only enchantable gear can use this tool.", ToolCodes.MISSING_ITEM)
                lapis < required -> failed("Need $required lapis_lazuli in inventory, have $lapis", ToolCodes.MISSING_ITEM)
                player.experienceLevel < required -> failed("Earn XP first. Need at least level $required, " +
                    "currently ${player.experienceLevel}", ToolCodes.NO_PROGRESS)
                else -> null
            }
        }
        if (problem != null) return problem

        val pos = agent.worldReader.findBlocksFast(TABLE, 1, StationPlacementGuard.RANGE).firstOrNull() ?: run {
            if (agent.inventoryOps.findItem(TABLE) == null)
                return failed("No nearby enchanting_table. Craft one with 4 obsidian, 2 diamonds and 1 book, " +
                    "or move near one.", ToolCodes.NOT_FOUND)
            agent.building.placeNearby(TABLE)
                ?: return failed("Clear space nearby to place the enchanting_table", ToolCodes.PLACE_FAILED)
        }
        val path = agent.navigation.goToGetBlockOutcome(pos)
        if (path.result != PathResult.SUCCESS) return agent.navigation.failureResult(path.result, "enchanting_table", path.cause)

        // Keep armor on during travel. Shift-click only from the actual inventory menu.
        return agent.inventoryOps.autoEquipLock.withLock {
            val session = onMainThread {
                val source = gear() ?: return@onMainThread null
                val wornSlot = source.index.takeIf { it >= Inventory.INVENTORY_SIZE }
                TableSession(agent, player, source.value.copy(), wornSlot)
            } ?: return failed("No unenchanted ${item.path} after traveling", ToolCodes.MISSING_ITEM)
            session.run(pos, tier)
        }
    }

    // The displayed XP level gates the offer. Only the row number is deducted in XP levels and lapis.
    internal fun chooseTier(costs: IntArray, clues: IntArray, level: Int, lapis: Int, requested: Int?): Int? =
        (1..3).firstOrNull { tier ->
            val cost = costs[tier - 1]
            (requested == null || tier == requested) && clues[tier - 1] >= 0 &&
                cost > 0 && level >= maxOf(tier, cost) && lapis >= tier
        }

    private class TableSession(
        val agent: Agent, val player: LocalPlayer, val gear: ItemStack, val armorSlot: Int?
    ) {
        private val client = agent.client
        private val inventory = player.inventory
        private val name = gear.itemId.path
        private var opening = false
        private var menu: EnchantmentMenu? = null

        private fun inInventory() = client.player === player && player.containerMenu === player.inventoryMenu &&
            player.inventoryMenu.carried.isEmpty

        private fun active(table: EnchantmentMenu) = client.player === player && player.containerMenu === table &&
            table.carried.isEmpty

        private fun shiftClick(slot: Int) {
            client.gameMode?.handleContainerInput(player.containerMenu.containerId, slot, 0, ContainerInput.QUICK_MOVE, player)
        }

        suspend fun run(pos: BlockPos, tier: Int?): ToolResult {
            var returned = false
            val result = try {
                val ready = onMainThread {
                    if (!inInventory()) return@onMainThread false
                    if (armorSlot != null) {
                        if (inventory.freeSlot < 0 || !ItemStack.matches(inventory.getItem(armorSlot), gear))
                            return@onMainThread false
                        shiftClick(playerHandlerSlot(armorSlot))
                    }
                    inventory.findSlotMatchingItem(gear) >= 0
                }
                if (!ready) return failed("Cannot prepare $name. Close other menus and free an inventory slot.",
                    ToolCodes.MISSING_ITEM)
                opening = true
                val table = agent.blockInteraction.interactAndAwait(pos) as? EnchantmentMenu
                    ?: return failed("Could not open the enchanting_table at ${pos.toShortString()}", ToolCodes.OPEN_FAILED)
                opening = false
                menu = table
                enchant(table, tier)
            } finally {
                cleanup { returned = closeAndRestore() }
            }
            if (returned) return result
            val message = "${result.text} Could not confirm return to inventory or re-equipping. Check gear before retrying."
            return if (result.succeeded) ToolResult.partial(message, ToolCodes.INCOMPLETE) else result.copy(text = message)
        }

        private suspend fun enchant(table: EnchantmentMenu, tier: Int?): ToolResult {
            // Vanilla routes shift-clicks to gear and lapis without leaving anything on the cursor.
            val loaded = onMainThread {
                if (!active(table) || table.stateId == 0 || table.slots[GEAR_SLOT].hasItem() || table.slots[LAPIS_SLOT].hasItem())
                    return@onMainThread false
                val source = table.slots.firstOrNull { it.container === inventory && ItemStack.matches(it.item, gear) }
                    ?: return@onMainThread false
                shiftClick(source.index)
                for (slot in table.slots) {
                    if (table.goldCount >= (tier ?: 3)) break
                    if (slot.container === inventory && slot.item.itemId == LAPIS) shiftClick(slot.index)
                }
                ItemStack.matches(table.slots[GEAR_SLOT].item, gear) && table.goldCount > 0
            }
            if (!loaded) return failed("Could not load $name and lapis_lazuli into the enchanting_table", ToolCodes.OPEN_FAILED)

            awaitUntil(SYNC_MS) {
                onMainThread {
                    !active(table) || table.enchantClue.indices.any { i ->
                        (tier == null || tier == i + 1) && table.enchantClue[i] >= 0
                    }
                }
            }
            val failure = onMainThread {
                if (!active(table) || !ItemStack.matches(table.slots[GEAR_SLOT].item, gear))
                    return@onMainThread failed("Enchanting table closed or input changed", ToolCodes.INTERRUPTED)
                val level = player.experienceLevel
                val choice = chooseTier(table.costs, table.enchantClue, level, table.goldCount, tier)
                if (choice == null) {
                    val offers = table.costs.indices.filter { table.enchantClue[it] >= 0 }.joinToString { i ->
                        "tier ${i + 1} needs level ${table.costs[i]} and ${i + 1} lapis"
                    }
                    return@onMainThread failed("No usable offer for $name at level $level with ${table.goldCount} lapis. " +
                        offers.ifEmpty { "Try another piece or adjust nearby bookshelves." }, ToolCodes.NO_PROGRESS)
                }
                val mode = client.gameMode
                if (mode == null || !table.clickMenuButton(player, choice - 1))
                    return@onMainThread failed("Could not select tier $choice for $name", ToolCodes.NO_PROGRESS)
                mode.handleInventoryButtonClick(table.containerId, choice - 1)
                null
            }
            if (failure != null) return failure

            awaitUntil(SYNC_MS) { onMainThread { !active(table) || table.slots[GEAR_SLOT].item.isEnchanted } }
            return onMainThread {
                val output = table.slots[GEAR_SLOT].item
                if (!active(table) || !ItemStack.isSameItem(gear, output) || !output.isEnchanted)
                    return@onMainThread failed("Server did not confirm enchanting $name. Check gear before retrying.", ToolCodes.INCOMPLETE)
                val enchants = output.enchantments
                val names = enchants.keySet().joinToString { Enchantment.getFullname(it, enchants.getLevel(it)).string }
                ToolResult.ok("Enchanted $name with $names.")
            }
        }

        // Closing the vanilla table returns both slots server-side. Wait for the new copy even if
        // another piece with the same enchantments was already in the inventory.
        private suspend fun closeAndRestore(): Boolean {
            // The server may still be replying to the original use packet on cancellation.
            // Leave time for the item return inside the two-second cleanup budget.
            if (opening) awaitUntil(350) { onMainThread { !inInventory() } }
            val (target, before) = onMainThread {
                // An interruption can arrive after the server opens the menu but before
                // interactAndAwait returns its synchronized contents.
                val opened = if (opening) player.containerMenu as? EnchantmentMenu else menu
                val table = opened?.takeIf { active(it) } ?: return@onMainThread gear to 0
                val stack = table.slots[GEAR_SLOT].item
                val target = stack.takeIf { ItemStack.isSameItem(it, gear) }?.copy()
                val count = if (target == null) 0 else inventory.nonEquipmentItems.count { ItemStack.matches(it, target) }
                player.closeContainer()
                (target ?: gear) to count
            }
            val ready = awaitUntil(1_500) {
                onMainThread {
                    !inInventory() || inventory.nonEquipmentItems.count { ItemStack.matches(it, target) } > before
                }
            }
            return ready && onMainThread {
                if (!inInventory()) return@onMainThread false
                val index = inventory.findSlotMatchingItem(target)
                if (index < 0) return@onMainThread false
                if (armorSlot == null) return@onMainThread true
                if (inventory.getItem(armorSlot).isEmpty) shiftClick(playerHandlerSlot(index))
                ItemStack.matches(inventory.getItem(armorSlot), target)
            }
        }
    }
}
