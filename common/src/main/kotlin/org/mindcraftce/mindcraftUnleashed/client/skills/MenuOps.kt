package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.Slot
import net.minecraft.world.inventory.StonecutterMenu
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.world.idString

// block=true for container slots (machine/chest), false for player slots
data class MenuSlot(val index: Int, val item: Identifier?, val count: Int, val block: Boolean, val x: Int = 0, val y: Int = 0, val kind: String? = null) {
    val isEmpty: Boolean get() = item == null || count == 0
}

enum class SlotCondition { CHANGE, FILLED, EMPTY;
    companion object {
        fun parse(s: String?): SlotCondition? = when (s?.trim()?.lowercase()) {
            null, "", "change", "changed" -> CHANGE
            "filled", "fill", "full", "nonempty" -> FILLED
            "empty", "emptied" -> EMPTY
            else -> null
        }
    }
}

class MenuOps(private val client: Minecraft) {

    suspend fun slots(menu: AbstractContainerMenu): List<MenuSlot> = onMainThread { snapshot(menu) }

    // main thread
    fun snapshot(menu: AbstractContainerMenu): List<MenuSlot> = menu.slots.mapIndexed { i, slot ->
        val stack = slot.item
        MenuSlot(i, if (stack.isEmpty) null else stack.itemId, stack.count, slot.container !is Inventory, slot.x, slot.y,
            slot.javaClass.takeIf { it != Slot::class.java }?.simpleName?.ifEmpty { null })
    }

    fun menuType(menu: AbstractContainerMenu): Identifier? =
        runCatching { BuiltInRegistries.MENU.getKey(menu.type) }.getOrNull()

    fun describe(menu: AbstractContainerMenu, slots: List<MenuSlot>): String = buildString {
        append("Menu ").append(menuType(menu)?.let { idString(it) } ?: menu.javaClass.simpleName)
        val block = slots.filter { it.block }
        append(", ${block.size} block slot(s):")
        // screen coords too so callers can tell input/output slots apart in modded menus
        for (s in block) append("\n  slot ${s.index}: ").append(slotText(s)).append(" (").append(s.kind?.let { "$it, " }.orEmpty())
            .append("at ${s.x},${s.y})")
        val held = slots.filter { !it.block && !it.isEmpty }
        if (held.isNotEmpty()) {
            append("\nYour inventory in this menu: ")
            append(held.joinToString(", ") { "slot ${it.index}: ${slotText(it)}" })
        }
    }

    private fun slotText(s: MenuSlot) = if (s.isEmpty) "empty" else "${idString(s.item!!)} x${s.count}"

    private suspend fun click(menu: AbstractContainerMenu, slot: Int, button: Int, input: ContainerInput) {
        onMainThread {
            val player = client.player ?: return@onMainThread
            client.gameMode?.handleContainerInput(menu.containerId, slot, button, input, player)
        }
        delay(CLICK_GAP_MS)
    }

    suspend fun quickMove(menu: AbstractContainerMenu, slot: Int) = click(menu, slot, 0, ContainerInput.QUICK_MOVE)

    suspend fun pickup(menu: AbstractContainerMenu, slot: Int, right: Boolean = false) =
        click(menu, slot, if (right) 1 else 0, ContainerInput.PICKUP)

    private suspend fun carriedCount(menu: AbstractContainerMenu): Int = onMainThread { menu.carried.count }

    private suspend fun dropCarried(menu: AbstractContainerMenu, preferred: Int?) {
        if (carriedCount(menu) == 0) return
        if (preferred != null) pickup(menu, preferred)
        if (carriedCount(menu) == 0) return
        val free = slots(menu).firstOrNull { !it.block && it.isEmpty }?.index ?: return
        pickup(menu, free)
    }

    suspend fun move(menu: AbstractContainerMenu, from: Int, to: Int, count: Int): Int {
        val before = slots(menu)
        val src = before.getOrNull(from) ?: return 0
        val dst = before.getOrNull(to) ?: return 0
        if (src.isEmpty || count <= 0) return 0
        if (!dst.isEmpty && dst.item != src.item) return 0
        val dstBefore = dst.count
        try {
            pickup(menu, from)
            if (count >= src.count) pickup(menu, to)
            else repeat(count) { pickup(menu, to, right = true) }
        } finally {
            dropCarried(menu, from)
        }
        val after = slots(menu)[to]
        return if (after.item == src.item) (after.count - dstBefore).coerceAtLeast(0) else 0
    }

    // targets null = shift-click and let the menu route (splits partial stacks through a free slot)
    suspend fun deposit(menu: AbstractContainerMenu, item: Identifier, count: Int, targets: List<Int>? = null): Int {
        var moved = 0
        var guard = 0
        while (moved < count && guard++ < MAX_STACK_OPS) {
            val snap = slots(menu)
            val src = snap.firstOrNull { !it.block && it.item == item } ?: break
            val want = count - moved
            if (targets != null) {
                val target = targets.mapNotNull { snap.getOrNull(it) }
                    .firstOrNull { it.block && (it.isEmpty || it.item == item) && roomIn(menu, it.index) > 0 }
                    ?: break
                val n = move(menu, src.index, target.index, minOf(want, src.count, roomIn(menu, target.index)))
                if (n == 0) break
                moved += n
                continue
            }
            val n = quickMoveCount(menu, src, want, toBlock = true)
            if (n == 0) break
            moved += n
        }
        return moved
    }

    suspend fun withdraw(menu: AbstractContainerMenu, item: Identifier?, count: Int, sources: List<Int>? = null): Int {
        var moved = 0
        var guard = 0
        while (moved < count && guard++ < MAX_STACK_OPS) {
            val snap = slots(menu)
            val pool = sources?.mapNotNull { snap.getOrNull(it) } ?: snap
            val src = pool.firstOrNull { it.block && !it.isEmpty && (item == null || it.item == item) } ?: break
            val n = quickMoveCount(menu, src, count - moved, toBlock = false)
            if (n == 0) break
            moved += n
        }
        return moved
    }

    // measure the delta on the player side since shift-clicking a result can yield more than one stack
    private suspend fun quickMoveCount(menu: AbstractContainerMenu, src: MenuSlot, want: Int, toBlock: Boolean): Int {
        val item = src.item ?: return 0
        val heldBefore = countHeld(slots(menu), item)
        if (want >= src.count) {
            quickMove(menu, src.index)
        } else {
            val parking = slots(menu).firstOrNull { !it.block && it.isEmpty }?.index
            if (toBlock && parking != null) {
                if (move(menu, src.index, parking, want) == 0) return 0
                quickMove(menu, parking)
            } else if (!toBlock && parking != null) {
                return move(menu, src.index, parking, want)
            } else {
                quickMove(menu, src.index)
            }
        }
        delay(SYNC_MS)
        val heldAfter = countHeld(slots(menu), item)
        return (if (toBlock) heldBefore - heldAfter else heldAfter - heldBefore).coerceAtLeast(0)
    }

    private fun countHeld(slots: List<MenuSlot>, item: Identifier) =
        slots.filter { !it.block && it.item == item }.sumOf { it.count }

    private suspend fun roomIn(menu: AbstractContainerMenu, slot: Int): Int = onMainThread {
        val s = menu.slots.getOrNull(slot) ?: return@onMainThread 0
        val stack = s.item
        if (stack.isEmpty) s.maxStackSize else (s.getMaxStackSize(stack) - stack.count).coerceAtLeast(0)
    }

    suspend fun clickButton(menu: AbstractContainerMenu, id: Int): Boolean {
        val sent = onMainThread {
            val player = client.player ?: return@onMainThread false
            val gameMode = client.gameMode ?: return@onMainThread false
            if (!menu.clickMenuButton(player, id)) return@onMainThread false
            gameMode.handleInventoryButtonClick(menu.containerId, id)
            true
        }
        delay(CLICK_GAP_MS)
        return sent
    }

    suspend fun selectOutputByButton(menu: AbstractContainerMenu, target: Identifier, outputs: List<Int>, maxButtons: Int = MAX_BUTTONS): Int? {
        val limit = onMainThread { (menu as? StonecutterMenu)?.numberOfVisibleRecipes } ?: maxButtons
        for (id in 0 until limit.coerceAtMost(maxButtons)) {
            if (!clickButton(menu, id)) continue
            val shown = awaitUntil(BUTTON_SYNC_MS, 50) {
                val s = menu.slots
                outputs.any { s.getOrNull(it)?.item?.let { st -> !st.isEmpty && st.itemId == target } == true }
            }
            if (shown) return id
        }
        return null
    }

    suspend fun waitSlot(menu: AbstractContainerMenu, slot: Int, condition: SlotCondition, timeoutMs: Long): MenuSlot? {
        val start = slots(menu).getOrNull(slot) ?: return null
        val player = client.player
        val met = awaitUntil(timeoutMs, 100) {
            if (player == null || player.containerMenu !== menu) return@awaitUntil true
            val s = menu.slots.getOrNull(slot)?.item ?: return@awaitUntil false
            when (condition) {
                SlotCondition.FILLED -> !s.isEmpty
                SlotCondition.EMPTY -> s.isEmpty
                SlotCondition.CHANGE -> (if (s.isEmpty) null else s.itemId) != start.item || s.count != start.count
            }
        }
        if (!met || player?.containerMenu !== menu) return null
        return slots(menu).getOrNull(slot)
    }

    companion object {
        private const val CLICK_GAP_MS = 60L
        private const val SYNC_MS = 120L
        private const val BUTTON_SYNC_MS = 600L
        private const val MAX_STACK_OPS = 40
        const val MAX_BUTTONS = 64
    }
}
