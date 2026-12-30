package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId

/** Verify both halves of a single chest menu (storage and player inventory) on the integrated server. */
internal class TripChest(private val server: MinecraftServer, private val player: LocalPlayer, private val world: ClientLevel) {
    // Server thread. The client menu alone doesn't identify the block that opened it.
    fun expected(menu: AbstractContainerMenu, pos: BlockPos) = menu is ChestMenu && menu.rowCount == 3 &&
        menu.slots.first().container === server.getLevel(world.dimension())?.getBlockEntity(pos)

    suspend fun contents(menu: ChestMenu, pos: BlockPos) = withContext(server.asCoroutineDispatcher()) {
        val remote = server.playerList.getPlayer(player.uuid)?.containerMenu as? ChestMenu
        if (remote == null || remote.containerId != menu.containerId || !remote.carried.isEmpty || !expected(remote, pos)) null
        else remote.slots.map { it.item.copy() }
    }

    suspend fun verified(menu: ChestMenu, pos: BlockPos, after: List<ItemStack>) = withTimeoutOrNull(600) {
        awaitUntil(500) {
            val actual = contents(menu, pos)
            actual != null && actual.size == after.size && after.indices.all { ItemStack.matches(after[it], actual[it]) }
        }
    } == true

    fun record(agent: Agent, pos: BlockPos, dimension: String, after: List<ItemStack>) {
        val contents = after.take(27).filterNot { it.isEmpty }
        val counts = contents.groupingBy { it.itemId }.fold(0) { total, stack -> total + stack.count }
        agent.containerMemory.record(pos, counts, dimension = dimension, freeSlots = 27 - contents.size)
    }
}
