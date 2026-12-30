package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.GameType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

class InventoryOps @JvmOverloads constructor(
    private val client: Minecraft,
    private val helper: () -> Boolean = { false }
) {

    // Enchanting temporarily removes armor, including between opening and closing menus.
    internal val autoEquipLock = Mutex()

    private fun stacks() = client.player?.inventory?.nonEmptyStacks().orEmpty()

    fun findItem(itemId: Identifier): Int? = stacks().firstOrNull { it.value.itemId == itemId }?.index

    fun countItem(itemId: Identifier): Int = stacks().filter { it.value.itemId == itemId }.sumOf { it.value.count }

    fun findFood(): Int? {
        val player = client.player ?: return null
        val foods = stacks()
            .filter { it.index < 36 }
            .mapNotNull { s ->
                s.value.get(DataComponents.FOOD)?.let { FoodPolicy.Food(s.index, s.value.itemId.path, it.nutrition()) }
            }
        return FoodPolicy.choose(foods, player.foodData.foodLevel, player.health, player.maxHealth)
    }

    fun hasGoldenApple(): Boolean = stacks().any { it.index < 36 && FoodPolicy.isPrecious(it.value.itemId.path) }

    suspend fun equipBestTool(block: Block): Boolean {
        val state = block.defaultBlockState()
        val best = stacks().filter { it.value.getDestroySpeed(state) > 1.0f }
            .maxByOrNull { it.value.getDestroySpeed(state) } ?: return false
        return equip(best.value.itemId)
    }

    fun findBestWeaponSlot(): Int? = stacks()
        .filter { it.index < 36 }
        .map { it.index to Threats.weaponScore(it.value.itemId.path) }
        .filter { it.second > 0 }
        .maxByOrNull { it.second }?.first

    fun bestWeaponScore(): Int = stacks()
        .filter { it.index < 36 }
        .maxOfOrNull { Threats.weaponScore(it.value.itemId.path) } ?: 0

    // empty hotbar slot first, else least combat-relevant (right side so slot 0 stays for weapons)
    fun tempHotbarSlot(avoidSlot: Int = -1): Int {
        val inv = client.player?.inventory ?: return 8
        for (i in 8 downTo 0) {
            if (i != avoidSlot && inv.getItem(i).isEmpty) return i
        }
        return (8 downTo 0)
            .filter { it != avoidSlot }
            .minByOrNull { Threats.weaponScore(inv.getItem(it).itemId.path) } ?: 8
    }

    suspend fun equipBestWeapon(): Boolean {
        val slot = findBestWeaponSlot() ?: return false
        val player = client.player ?: return false
        if (player.inventory.selectedSlot == slot) return true
        return selectInHotbar(slot)
    }

    internal fun privateSurvivalHelper() = helper() && client.singleplayerServer?.isPublished == false &&
        client.gameMode?.playerMode == GameType.SURVIVAL

    // A held use key can open the furnace again as soon as the last bite finishes.
    // Release on the client tick, before vanilla processes the next right click.
    private val meal = MealHold { client.options.keyUse.isDown = it }
    internal fun tickMeal() = meal.tick()
    internal fun releaseMeal() = meal.release()

    internal fun canStartMeal(): Boolean {
        val p = client.player ?: return false
        return !privateSurvivalHelper() || (!autoEquipLock.isLocked && !p.isUsingItem && !client.options.keyUse.isDown &&
            p.containerMenu === p.inventoryMenu && p.inventoryMenu.carried.isEmpty && client.currentScreen() == null)
    }

    internal suspend fun directBite(abortIf: () -> Boolean, plainFoodOnly: Boolean = false): Boolean {
        val player = client.player ?: return false
        val context = currentCoroutineContext()
        fun current() = context.isActive && player === client.player && player.isAlive && privateSurvivalHelper() &&
            !client.isPaused && client.currentScreen() == null && player.containerMenu === player.inventoryMenu &&
            player.inventoryMenu.carried.isEmpty && !abortIf()
        if (!autoEquipLock.tryLock()) return false
        var previous = -1
        var selected = -1
        try {
            val before = onMainThread {
                if (!current() || player.isUsingItem || client.options.keyUse.isDown) return@onMainThread null
                val slot = findFood() ?: return@onMainThread null
                val id = player.inventory.getItem(slot).itemId
                if (plainFoodOnly && (id.namespace != "minecraft" || FoodPolicy.isPrecious(id.path) ||
                        id.path == "rotten_flesh" || id.path == "chicken" || findItem(id) != slot ||
                        !player.inventory.getItem(slot).componentsPatch.isEmpty)) return@onMainThread null
                val count = countItem(id)
                val hunger = player.foodData.foodLevel
                previous = player.inventory.selectedSlot
                if (!selectIfReady(id, ::current)) return@onMainThread null
                selected = player.inventory.selectedSlot
                if (!current() || player.mainHandItem.get(DataComponents.FOOD) == null) return@onMainThread null
                val used = client.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
                if (used?.consumesAction() != true) return@onMainThread null
                meal.start { current() && player.isUsingItem && player.mainHandItem.itemId == id }
                Triple(id, count, hunger)
            } ?: return false
            val (id, count, hunger) = before
            var eaten = false
            awaitUntil(2_500, 50) {
                onMainThread {
                    if (player !== client.player) return@onMainThread true
                    eaten = player.foodData.foodLevel > hunger || countItem(id) < count
                    eaten || !current()
                }
            }
            return eaten
        } finally {
            try {
                cleanup {
                    onMainThread {
                        meal.release()
                        if (player === client.player && player.inventory.selectedSlot == selected &&
                            player.containerMenu === player.inventoryMenu && client.currentScreen() == null)
                            player.inventory.selectedSlot = previous
                    }
                }
            } finally {
                autoEquipLock.unlock()
            }
        }
    }

    suspend fun eatOnce(abortIf: () -> Boolean = { false }): Boolean {
        if (onMainThread { privateSurvivalHelper() }) return directBite(abortIf)
        val player = client.player ?: return false
        val slot = findFood() ?: return false
        val previous = onMainThread { player.inventory.selectedSlot }
        val beforeFood = onMainThread { player.foodData.foodLevel }
        val beforeHealth = onMainThread { player.health + player.absorptionAmount }
        val weaponSlot = findBestWeaponSlot() ?: -1
        val swapTarget = if (slot >= 9) tempHotbarSlot(avoidSlot = weaponSlot) else -1
        var swapped = false
        var aborted = false
        try {
            if (slot >= 9) {
                selectInHotbar(slot, swapTarget)
                swapped = true
            } else {
                selectInHotbar(slot)
            }
            if (onMainThread { player.mainHandItem.get(DataComponents.FOOD) == null }) return false
            onMainThread { client.options.keyUse.isDown = true }
            var startedUsing = false
            val finished = awaitUntil(2_500, 100) {
                onMainThread {
                    if (abortIf()) {
                        aborted = true
                        return@onMainThread true
                    }
                    if (player.isUsingItem) startedUsing = true
                    player.foodData.foodLevel > beforeFood ||
                        player.health + player.absorptionAmount > beforeHealth + 0.1f ||
                        (startedUsing && !player.isUsingItem)
                }
            }
            return finished && !aborted
        } finally {
            cleanup {
                onMainThread {
                    client.options.keyUse.isDown = false
                    if (swapped && player.containerMenu === player.inventoryMenu) {
                        client.gameMode?.handleContainerInput(
                            player.inventoryMenu.containerId,
                            playerHandlerSlot(slot),
                            swapTarget,
                            ContainerInput.SWAP,
                            player
                        )
                    }
                    player.inventory.selectedSlot = previous
                }
            }
        }
    }

    suspend fun eatUntilSafe(maxBites: Int = 3, stopIf: () -> Boolean = { false }): Int {
        val player = client.player ?: return 0
        var eaten = 0
        while (eaten < maxBites) {
            if (onMainThread { stopIf() }) break
            val needsMore = onMainThread {
                if (eaten == 0) true else FoodPolicy.needsMoreBites(player.foodData.foodLevel, player.health, player.maxHealth)
            }
            if (!needsMore) break
            if (!eatOnce(abortIf = stopIf)) break
            eaten++
        }
        return eaten
    }

    private val armorSlots = setOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

    suspend fun equip(itemId: Identifier, hotbarSlot: Int = 0): Boolean {
        val player = client.player ?: return false
        val slot = findItem(itemId) ?: return false
        val wearSlot = player.inventory.getItem(slot).get(DataComponents.EQUIPPABLE)?.slot?.takeIf { it in armorSlots }
        return if (wearSlot != null) equipToEquipmentSlot(slot, wearSlot) else selectInHotbar(slot, hotbarSlot)
    }

    suspend fun equipToSlot(itemId: Identifier, target: EquipmentSlot): Boolean {
        val slot = findItem(itemId) ?: return false
        return equipToEquipmentSlot(slot, target)
    }

    suspend fun equipToOffhand(itemId: Identifier): Boolean = equipToSlot(itemId, EquipmentSlot.OFFHAND)

    // Main thread only. Revalidate in the callback that acts, and never close someone else's menu.
    internal fun selectIfReady(id: Identifier, ready: () -> Boolean): Boolean {
        val player = client.player ?: return false
        val mode = client.gameMode ?: return false
        val inv = player.inventory
        val source = (0..35).firstOrNull { inv.getItem(it).itemId == id } ?: return false
        val slot = if (source < 9) source else tempHotbarSlot(inv.selectedSlot)
        if (source >= 9) {
            val stack = inv.getItem(source).copy()
            val prior = inv.getItem(slot).copy()
            if (!ready()) return false
            mode.handleContainerInput(player.inventoryMenu.containerId, source, slot, ContainerInput.SWAP, player)
            if (!ItemStack.matches(stack, inv.getItem(slot)) || !ItemStack.matches(prior, inv.getItem(source))) return false
        }
        if (!ready()) return false
        inv.selectedSlot = slot
        return player.mainHandItem.itemId == id
    }

    suspend fun selectInHotbar(slot: Int, hotbarSlot: Int = 0): Boolean {
        val player = client.player ?: return false
        onMainThread {
            if (slot < 9) {
                player.inventory.selectedSlot = slot
            } else {
                closeOtherMenu()
                client.gameMode?.handleContainerInput(
                    player.inventoryMenu.containerId, playerHandlerSlot(slot), hotbarSlot, ContainerInput.SWAP, player)
                player.inventory.selectedSlot = hotbarSlot
            }
        }
        delay(50)
        return true
    }

    // close any open container before sending inventoryMenu indices (main thread)
    private fun closeOtherMenu() {
        val player = client.player ?: return
        if (player.containerMenu !== player.inventoryMenu) player.closeContainer()
    }

    private suspend fun equipToEquipmentSlot(invSlot: Int, target: EquipmentSlot): Boolean {
        val player = client.player ?: return false
        val handlerTarget = when (target) {
            EquipmentSlot.HEAD -> 5
            EquipmentSlot.CHEST -> 6
            EquipmentSlot.LEGS -> 7
            EquipmentSlot.FEET -> 8
            EquipmentSlot.OFFHAND -> 45
            else -> return selectInHotbar(invSlot)
        }
        val handlerSource = playerHandlerSlot(invSlot)
        onMainThread {
            val im = client.gameMode ?: return@onMainThread
            closeOtherMenu()
            val handler = player.inventoryMenu
            im.handleContainerInput(handler.containerId, handlerSource, 0, ContainerInput.PICKUP, player)
            im.handleContainerInput(handler.containerId, handlerTarget, 0, ContainerInput.PICKUP, player)
            if (!handler.carried.isEmpty) im.handleContainerInput(handler.containerId, handlerSource, 0, ContainerInput.PICKUP, player)
        }
        delay(100)
        return true
    }

    suspend fun drop(itemId: Identifier, count: Int): Int {
        val player = client.player ?: return 0
        var dropped = 0
        for ((index, stack) in stacks()) {
            if (stack.itemId != itemId) continue
            repeat(minOf(count - dropped, stack.count)) {
                onMainThread {
                    closeOtherMenu()
                    client.gameMode?.handleContainerInput(
                        player.inventoryMenu.containerId, playerHandlerSlot(index), 0, ContainerInput.THROW, player)
                }
                delay(50)
                dropped++
            }
            if (dropped >= count) break
        }
        return dropped
    }
}
