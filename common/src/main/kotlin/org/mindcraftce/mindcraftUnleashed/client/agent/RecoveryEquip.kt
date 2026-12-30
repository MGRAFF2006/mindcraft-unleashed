package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import net.minecraft.client.Options
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.playerHandlerSlot
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

/** Recovery may only act in the player's idle inventory. Never close a menu to reach it. */
internal object RecoveryEquip {
    fun manualInput(keys: Options) = keys.keyUse.isDown || keys.keyAttack.isDown || keys.keyShift.isDown ||
        keys.keyDrop.isDown || keys.keySwapOffhand.isDown || keys.keyPickItem.isDown || keys.keyInventory.isDown ||
        keys.keyHotbarSlots.any { it.isDown } || keys.keyUp.isDown || keys.keyDown.isDown || keys.keyLeft.isDown ||
        keys.keyRight.isDown || keys.keyJump.isDown || keys.keySprint.isDown

    // Inventory indices throughout. A hotbar tool only needs selection. A packed tool trades
    // places with the current hand so there is no second selection after the swap.
    internal fun equipNow(
        lock: Mutex, item: String, slot: String, selected: Int, stacks: Sequence<TravelKit.Stack>,
        ready: () -> Boolean, move: (source: Int, target: Int) -> Boolean
    ): Boolean {
        if (!lock.tryLock()) return false
        try {
            if (!ready()) return false
            val source = stacks.firstOrNull {
                it.slot in 0..35 && it.item == item && it.count == 1 && it.remaining >= 2
            }?.slot ?: return false
            val target = when (slot) {
                "hand" -> if (source < 9) source else selected
                "offhand" -> if (item == "shield") Inventory.SLOT_OFFHAND else return false
                "head" -> 39
                "chest" -> 38
                "legs" -> 37
                "feet" -> 36
                else -> return false
            }
            return move(source, target)
        } finally {
            lock.unlock()
        }
    }

    private fun blocked(reason: String) = ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)

    suspend fun equip(agent: Agent, args: Map<String, Any?>, valid: () -> Boolean): ToolResult {
        val item = args["item"] as? String ?: return blocked("Missing recovery item.")
        val slot = args["slot"] as? String ?: return blocked("Missing recovery slot.")
        val client = agent.client
        val player = client.player ?: return blocked("No player.")
        val world = client.level ?: return blocked("No world.")
        val game = client.gameMode ?: return blocked("No game mode.")
        val menu = player.inventoryMenu
        val context = currentCoroutineContext()
        fun owns() = client.player === player && client.level === world && client.gameMode === game &&
            player.containerMenu === menu && client.currentScreen() == null
        fun ready() = context.isActive && owns() && menu.carried.isEmpty && agent.privateAssists() &&
            !client.isPaused && !agent.modeRunner.isRunning && player.isAlive && !player.isUsingItem &&
            !player.isSecondaryUseActive && !manualInput(client.options) && valid()

        val equipped = onMainThread {
            val inv = player.inventory
            // Read the live bag only after acquiring the lock and rechecking the trip.
            val stacks = (0..35).asSequence().mapNotNull { index ->
                val stack = inv.getItem(index)
                if (stack.isEmpty) return@mapNotNull null
                val id = stack.itemId
                if (id.namespace != "minecraft") return@mapNotNull null
                TravelKit.Stack(index, id.path, stack.count,
                    remaining = if (stack.isDamageableItem) stack.maxDamage - stack.damageValue else Int.MAX_VALUE)
            }
            equipNow(agent.inventoryOps.autoEquipLock, item, slot, inv.selectedSlot, stacks, ::ready) { source, target ->
                if (!context.isActive || !owns() || !menu.carried.isEmpty) return@equipNow false
                val from = inv.getItem(source).copy()
                val prior = inv.getItem(target).copy()
                val origin = playerHandlerSlot(source)
                when {
                    source == target -> inv.selectedSlot = source
                    target < 9 || target == Inventory.SLOT_OFFHAND ->
                        game.handleContainerInput(menu.containerId, origin, target, ContainerInput.SWAP, player)
                    else -> {
                        val dest = playerHandlerSlot(target)
                        val armor = menu.slots[dest]
                        if (!armor.mayPlace(from) || !armor.mayPickup(player)) return@equipNow false
                        // Return displaced armor (or a refused piece) before yielding, even on failure.
                        RecoveryChest.transfer(origin, dest, 1, 1, { !menu.carried.isEmpty }) { index, button ->
                            if (owns()) game.handleContainerInput(menu.containerId, index, button, ContainerInput.PICKUP, player)
                        }
                    }
                }
                owns() && menu.carried.isEmpty && ItemStack.matches(from, inv.getItem(target)) &&
                    ItemStack.matches(prior, inv.getItem(source)) && (slot != "hand" || inv.selectedSlot == target)
            }
        }
        return if (equipped) ToolResult.ok("Equipped $item to $slot")
        else blocked("Recovery equipment or inventory changed. Recheck before travelling.")
    }
}
