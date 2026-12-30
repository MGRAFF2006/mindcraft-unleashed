package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

internal object RecoveryChest {
    internal data class Candidate<M : Any>(
        val menu: M, val serverId: Int?, val clientId: Int, val ownsScreen: Boolean, val cursorEmpty: Boolean
    )

    internal suspend fun <M : Any> withConfirmedMenu(
        lock: Mutex, open: suspend () -> Candidate<M>?, closeLate: suspend () -> Unit,
        close: suspend (M) -> Unit, withdraw: suspend (M) -> Boolean
    ): Boolean {
        if (!lock.tryLock()) return false
        var observed = false
        var owned: M? = null
        try {
            // Finish identifying the response to an already sent click, even after Stop.
            cleanup(1_000) {
                val seen = open() ?: return@cleanup
                observed = true
                val id = seen.serverId ?: return@cleanup
                if (TripMenu.matches(id, seen.clientId, seen.ownsScreen, seen.cursorEmpty)) owned = seen.menu
            }
            currentCoroutineContext().ensureActive()
            val menu = owned ?: return false
            return withdraw(menu)
        } finally {
            try {
                if (!observed) closeLate()
                owned?.let { menu -> cleanup { close(menu) } }
            } finally {
                lock.unlock()
            }
        }
    }

    // One empty destination can take an exact request split across multiple ordinary stacks.
    internal fun plan(stock: Map<Int, Int>, count: Int): Map<Int, Int> {
        if (count <= 0) return emptyMap()
        var left = count
        val moves = mutableMapOf<Int, Int>()
        for ((slot, available) in stock) {
            val take = minOf(left, available)
            moves[slot] = take
            left -= take
            if (left == 0) return moves
        }
        return emptyMap()
    }

    // Run entirely on the client thread. Even a failed click must return the remainder before yielding.
    internal fun transfer(
        source: Int, destination: Int, available: Int, take: Int,
        carrying: () -> Boolean, click: (slot: Int, button: Int) -> Unit
    ) {
        try {
            click(source, 0)
            if (!carrying()) return
            if (take == available) click(destination, 0)
            else repeat(take) { click(destination, 1) }
        } finally {
            if (carrying()) click(source, 0)
        }
    }

    private fun ItemStack.usable(item: Identifier): Boolean {
        if (isEmpty || itemId != item) return false
        if (!isDamageableItem) return componentsPatch.isEmpty
        return maxDamage - damageValue >= 2 && componentsPatch.entrySet().all { it.key == DataComponents.DAMAGE }
    }

    suspend fun withdraw(agent: Agent, pos: BlockPos, item: Identifier, count: Int, valid: () -> Boolean): Boolean {
        if (item.namespace != "minecraft" || count <= 0) return false
        val client = agent.client
        val server = client.singleplayerServer ?: return false
        val world = client.level ?: return false
        val player = client.player ?: return false
        val game = client.gameMode ?: return false
        val context = currentCoroutineContext()
        val chest = TripChest(server, player, world)
        val target = WorldPos(pos.x, pos.y, pos.z, agent.currentDimension())
        val record = agent.memoryBank.world.containerAt(target) ?: return false
        var awaitingOpen = false
        fun sameSession() = client.singleplayerServer === server && client.level === world && client.player === player
        fun owns(menu: ChestMenu) = sameSession() && player.containerMenu === menu &&
            (client.currentScreen() as? AbstractContainerScreen<*>)?.menu === menu
        fun current() = context.isActive && sameSession() && client.gameMode === game && !client.isPaused &&
            !agent.modeRunner.isRunning && !player.isUsingItem && !player.isSecondaryUseActive &&
            !client.options.keyShift.isDown && !client.options.keyUse.isDown && !client.options.keyAttack.isDown &&
            agent.memoryBank.world.containerAt(target) == record && agent.expeditionBank.confirmedChest(agent, record)

        suspend fun open(): Candidate<ChestMenu>? {
            val opening = currentCoroutineContext()
            val sent = onMainThread {
                if (!current() || !valid() || client.currentScreen() != null || player.containerMenu !== player.inventoryMenu ||
                    !player.inventoryMenu.carried.isEmpty || (1..4).any { player.inventoryMenu.slots[it].hasItem() })
                    return@onMainThread false
                val inv = player.inventory
                val hand = (0..8).firstOrNull { inv.getItem(it).isEmpty } ?: return@onMainThread false
                val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(pos), ClipContext.Fluid.NONE)
                    ?.takeIf { it.blockPos == pos } ?: return@onMainThread false
                if (!opening.isActive || !context.isActive) return@onMainThread false
                val prior = inv.selectedSlot
                try {
                    inv.selectedSlot = hand
                    awaitingOpen = game.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()
                    awaitingOpen
                } finally {
                    inv.selectedSlot = prior
                }
            }
            if (!sent) return null
            awaitUntil(600) { onMainThread { !sameSession() || player.containerMenu !== player.inventoryMenu } }
            val id = TripMenu.confirmedId(agent, player) { client.singleplayerServer === server && chest.expected(it, pos) }
            return onMainThread {
                val menu = player.containerMenu
                if (menu === player.inventoryMenu) return@onMainThread null
                if (menu !is ChestMenu) {
                    awaitingOpen = false
                    return@onMainThread null
                }
                Candidate(menu, id, menu.containerId, menu.rowCount == 3 && owns(menu), menu.carried.isEmpty)
            }
        }

        return withConfirmedMenu(agent.inventoryOps.autoEquipLock, ::open, closeLate = {
            if (awaitingOpen && sameSession()) TripMenu.closeLate(agent, player) { chest.expected(it, pos) }
        }, close = { menu ->
            onMainThread { if (owns(menu) && menu.carried.isEmpty) player.closeContainer() }
        }) { menu ->
            if (!awaitUntil(300) { onMainThread { menu.stateId != 0 } }) return@withConfirmedMenu false
            val before = chest.contents(menu, pos) ?: return@withConfirmedMenu false
            val after = before.toMutableList()
            fun matches(stacks: List<ItemStack>) = owns(menu) && menu.carried.isEmpty && stacks.size == menu.slots.size &&
                stacks.indices.all { ItemStack.matches(stacks[it], menu.slots[it].item) }
            val sent = onMainThread {
                // Recheck the requested cache before moving. A successful transfer can change which kit is needed.
                if (!current() || !matches(before) || !valid()) return@onMainThread false
                val destination = (27 until before.size).firstOrNull { before[it].isEmpty } ?: return@onMainThread false
                val stock = (0 until 27).filter { before[it].usable(item) }.associateWith { before[it].count }
                val moves = plan(stock, count)
                if (moves.isEmpty()) return@onMainThread false
                val first = before[moves.keys.first()]
                if (count > first.maxStackSize) return@onMainThread false
                var moved = 0
                for ((source, take) in moves) {
                    if (!current() || !owns(menu) || !menu.carried.isEmpty) return@onMainThread false
                    val stack = before[source]
                    transfer(source, destination, stack.count, take, { !menu.carried.isEmpty }) { slot, button ->
                        if (owns(menu)) game.handleContainerInput(menu.containerId, slot, button, ContainerInput.PICKUP, player)
                    }
                    moved += take
                    after[source] = stack.copyWithCount(stack.count - take)
                    after[destination] = first.copyWithCount(moved)
                    if (!matches(after)) return@onMainThread false
                }
                true
            }
            if (!sent || !chest.verified(menu, pos, after)) return@withConfirmedMenu false
            onMainThread {
                if (!current() || !matches(after)) return@onMainThread false
                chest.record(agent, pos, target.dimension, after)
                true
            }
        }
    }
}
