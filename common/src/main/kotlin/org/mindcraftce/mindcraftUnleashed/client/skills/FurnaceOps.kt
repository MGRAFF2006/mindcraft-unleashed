package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

// smelting in an already-open furnace (Crafting finds/places it and crafts planks)
class FurnaceOps(private val client: Minecraft) {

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

        try {
            if (onMainThread { handler.slots[FUEL].item.isEmpty } && !placeFuel(handler, player, reservedFuel)) {
                return SmeltResult(false, 0, "No fuel in inventory (need coal, planks, logs, etc.)")
            }
            val source = handler.findSlot(itemId, INVENTORY)
                ?: return SmeltResult(false, 0, "No '${itemId.path}' in inventory to smelt")

            click(source, ContainerInput.PICKUP)
            delay(100)
            click(INPUT, ContainerInput.PICKUP)
            delay(100)
            if (onMainThread { !handler.carried.isEmpty }) {
                click(source, ContainerInput.PICKUP)
                delay(50)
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
                    smelted += output
                    lastCollect = System.currentTimeMillis()
                    click(OUTPUT, ContainerInput.QUICK_MOVE)
                    delay(100)
                } else if (onMainThread { handler.slots[INPUT].item.isEmpty }) {
                    break
                }
                if (System.currentTimeMillis() - lastCollect > 12_000) break
            }

            val remaining = onMainThread { handler.slots[OUTPUT].item.count }
            if (remaining > 0) {
                smelted += remaining
                click(OUTPUT, ContainerInput.QUICK_MOVE)
            }

            return if (smelted > 0)
                SmeltResult(true, smelted, "Smelted $smelted ${itemId.path} (furnace at ${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z})")
            else
                SmeltResult(false, 0, "Smelting produced no output: wrong input or not enough fuel")
        } finally {
            cleanup {
                // skip cleanup if disconnected or another menu replaced this one
                if (onMainThread { client.player === player && player.containerMenu === handler }) {
                    for (slot in listOf(INPUT, FUEL)) {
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

    private suspend fun placeFuel(
        handler: AbstractFurnaceMenu,
        player: LocalPlayer,
        reservedFuel: Map<String, Int>
    ): Boolean {
        for (fuelName in FuelPolicy.preferenceOrder(InventorySnapshot.takeByPath(player), reservedFuel)) {
            val source = handler.findSlot(Identifier.parse(fuelName), INVENTORY) ?: continue
            onMainThread { client.gameMode?.handleContainerInput(handler.containerId, source, 0, ContainerInput.QUICK_MOVE, player) }
            delay(100)
            if (onMainThread { !handler.slots[FUEL].item.isEmpty }) return true
        }
        return false
    }

    private companion object {
        const val INPUT = 0
        const val FUEL = 1
        const val OUTPUT = 2
        val INVENTORY = 3..38
    }
}
