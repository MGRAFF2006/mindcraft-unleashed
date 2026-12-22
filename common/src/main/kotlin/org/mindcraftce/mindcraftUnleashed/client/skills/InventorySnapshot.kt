package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.player.LocalPlayer
import net.minecraft.resources.Identifier

object InventorySnapshot {

    fun take(player: LocalPlayer): Map<Identifier, Int> =
        player.inventory.nonEmptyStacks().groupingBy { it.value.itemId }.fold(0) { sum, (_, stack) -> sum + stack.count }

    // counts by item path for FuelPolicy
    internal fun furnaceInventory(player: LocalPlayer): Map<String, Int> =
        FuelPolicy.available(player.inventory.nonEmptyStacks().map { (index, stack) ->
            Triple(index, stack.itemId, stack.count)
        })

    fun takeByPath(player: LocalPlayer): Map<String, Int> =
        take(player).entries.groupingBy { it.key.path }.fold(0) { sum, e -> sum + e.value }

    fun diff(before: Map<Identifier, Int>, after: Map<Identifier, Int>): Map<Identifier, Int> =
        (before.keys + after.keys).associateWith { (after[it] ?: 0) - (before[it] ?: 0) }.filterValues { it != 0 }

    fun formatGains(diff: Map<Identifier, Int>): String =
        diff.filterValues { it > 0 }.entries.joinToString(", ") { "${it.value} ${it.key.path}" }.ifEmpty { "nothing" }
}
