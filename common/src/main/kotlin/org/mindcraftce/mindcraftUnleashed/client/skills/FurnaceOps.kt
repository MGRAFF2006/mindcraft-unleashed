package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

// smelting in an already-open furnace (Crafting finds/places it and crafts planks)
class FurnaceOps @JvmOverloads constructor(
    private val client: Minecraft,
    private val privateHelper: () -> Boolean = { false },
) {

    private val menu = MenuOps(client)

    suspend fun smeltAt(
        player: LocalPlayer,
        handler: AbstractFurnaceMenu,
        furnacePos: BlockPos,
        itemId: Identifier,
        count: Int,
        reservedFuel: Map<String, Int> = emptyMap()
    ): SmeltResult {
        val syncId = handler.containerId
        suspend fun click(slot: Int, action: ContainerInput) {
            onMainThread { client.gameMode?.handleContainerInput(syncId, slot, 0, action, player) }
        }

        val hadFuel = onMainThread { handler.slots[FUEL].hasItem() }
        try {
            // Quick move sends a whole stack (and routes logs to the input slot).
            // Load just the chosen fuel so reserved sticks and planks stay available.
            if (!hadFuel) {
                val fuel = onMainThread {
                    val inventory = InventorySnapshot.furnaceInventory(player)
                    val roots = Items.MANGROVE_ROOTS.defaultInstance
                    // Deposit selects by item ID. Skip the fallback if it might take a customized stack.
                    val canBurnRoots = privateHelper() && "mangrove_roots" in inventory &&
                        handler.slots[FUEL].mayPlace(roots) && player.inventory.nonEmptyStacks().none { (slot, stack) ->
                            slot in 0..35 && stack.`is`(Items.MANGROVE_ROOTS) && !stack.componentsPatch.isEmpty
                        }
                    val ticks = if (canBurnRoots) client.level?.fuelValues()?.burnDuration(roots) ?: 0 else 0
                    FuelPolicy.openFurnaceFuel(inventory, count, reservedFuel, ticks)
                }
                if (fuel != null) {
                    val loaded = menu.deposit(handler, Identifier.parse(fuel.item), fuel.count, listOf(FUEL))
                    if (loaded == 0 && onMainThread { !handler.isLit }) {
                        return SmeltResult(false, 0, "Could not load ${fuel.item} into the furnace")
                    }
                } else if (onMainThread { !handler.isLit }) {
                    return SmeltResult(false, 0, "No spare fuel in inventory (need coal, planks, logs, etc.)", needsFuel = true)
                }
            }
            if (menu.deposit(handler, itemId, count, listOf(INPUT)) == 0) {
                return SmeltResult(false, 0, "Could not load '${itemId.path}' into the furnace")
            }

            // plain furnaces do ~10s/item, break if nothing finishes for 12s
            val deadline = System.currentTimeMillis() + 15_000 + count * 10_500L
            var lastCollect = System.currentTimeMillis()
            var smelted = 0
            while (System.currentTimeMillis() < deadline && smelted < count) {
                delay(1000)
                if (onMainThread { player.containerMenu !== handler }) break
                val output = onMainThread { handler.slots[OUTPUT].item.count }
                if (output > 0) {
                    val taken = menu.withdraw(handler, null, output, listOf(OUTPUT))
                    if (taken == 0) return SmeltResult(false, smelted, "Couldn't collect furnace output, check inventory space")
                    smelted += taken
                    lastCollect = System.currentTimeMillis()
                } else if (onMainThread { handler.slots[INPUT].item.isEmpty }) {
                    break
                } else if (onMainThread { !handler.isLit && handler.slots[FUEL].item.isEmpty }) {
                    if (smelted == 0) return SmeltResult(false, 0, "Furnace ran out of fuel", needsFuel = true)
                    break
                }
                if (System.currentTimeMillis() - lastCollect > 12_000) break
            }

            return if (smelted > 0)
                SmeltResult(true, smelted, "Smelted $smelted ${itemId.path} (furnace at ${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z})")
            else
                SmeltResult(false, 0, "Smelting produced no output: wrong input or not enough fuel")
        } finally {
            cleanup {
                // skip cleanup if disconnected or another menu replaced this one
                if (onMainThread { client.player === player && player.containerMenu === handler }) {
                    for (slot in if (hadFuel) listOf(INPUT) else listOf(INPUT, FUEL)) {
                        if (onMainThread { !handler.slots[slot].item.isEmpty }) {
                            click(slot, ContainerInput.QUICK_MOVE)
                            delay(50)
                        }
                    }
                    delay(50)
                    onMainThread { if (player.containerMenu === handler) player.closeContainer() }
                }
            }
        }
    }

    private companion object {
        const val INPUT = 0
        const val FUEL = 1
        const val OUTPUT = 2
    }
}
