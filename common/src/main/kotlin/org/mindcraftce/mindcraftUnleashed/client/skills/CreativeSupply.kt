package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.CreativeModeTabs
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

object CreativeSupply {
    fun available(client: Minecraft): Boolean = client.player?.isCreative == true

    sealed interface Given {
        data class Got(val count: Int) : Given
        data object Unknown : Given
        // registered but not in the creative search tab (technical/internal blocks)
        data object NotListed : Given
    }

    suspend fun give(client: Minecraft, item: Identifier, count: Int, countHeld: () -> Int): Given {
        if (!BuiltInRegistries.ITEM.containsKey(item)) return Given.Unknown
        val before = countHeld()
        val sent = onMainThread {
            val player = client.player ?: return@onMainThread null
            val gameMode = client.gameMode ?: return@onMainThread null
            val level = client.level ?: return@onMainThread null
            CreativeModeTabs.tryRebuildTabContents(player.connection.enabledFeatures(), false, level.registryAccess())
            val target = BuiltInRegistries.ITEM.getValue(item)
            val proto = CreativeModeTabs.searchTab().getDisplayItems().firstOrNull { it.item === target }?.copy()
                ?: return@onMainThread -1
            var left = count
            val inv = player.inventory
            for (i in (9..35) + (0..8)) {
                if (left <= 0) break
                if (!inv.getItem(i).isEmpty) continue
                val stack: ItemStack = proto.copyWithCount(minOf(left, proto.maxStackSize))
                inv.setItem(i, stack)
                gameMode.handleCreativeModeItemAdd(stack.copy(), playerHandlerSlot(i))
                left -= stack.count
            }
            count - left
        } ?: return Given.Got(0)
        if (sent < 0) return Given.NotListed
        if (sent > 0) awaitUntil(2_000) { countHeld() >= before + sent }
        return Given.Got((countHeld() - before).coerceAtLeast(0))
    }
}
