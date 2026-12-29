package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

/** Observe the agent's hand during use. Only the client tick may act on a recent depletion. */
internal class HotbarRefill {
    private var owner: LocalPlayer? = null
    private var directive: TaskDirective? = null
    private var last: LastUse? = null
    private var nextAttempt = 0

    private data class LastUse(val slot: Int, val item: String, val tick: Int)

    internal data class Supply(val item: String, val count: Int = 1, val nutrition: Int = 0, val uses: Int? = null) {
        fun lastUse(): Boolean {
            if (count != 1) return false
            if (uses != null) return uses in 1..2 && item.substringAfterLast('_') in tools
            if (nutrition > 0) return !FoodPolicy.isPrecious(item) &&
                FoodPolicy.choose(listOf(FoodPolicy.Food(0, item, nutrition)), FoodPolicy.HUNGRY) != null
            return item in supplies || item.endsWith("_planks")
        }

        companion object {
            private val tools = setOf("pickaxe", "axe", "shovel", "hoe", "sword", "shears")
            private val supplies = setOf("torch", "cobblestone", "cobbled_deepslate", "stone", "deepslate",
                "dirt", "granite", "diorite", "andesite", "tuff", "netherrack", "blackstone")
        }
    }

    private fun ItemStack.supply(): Supply? {
        if (isEmpty || itemId.namespace != "minecraft") return null
        // Never borrow named, enchanted or otherwise customized stacks. Tool wear alone is expected.
        val patch = componentsPatch
        if (!patch.isEmpty && (!isDamageableItem || patch.entrySet().any { it.key != DataComponents.DAMAGE })) return null
        return Supply(itemId.path, count, get(DataComponents.FOOD)?.nutrition() ?: 0,
            if (isDamageableItem) maxDamage - damageValue else null)
    }

    @Synchronized fun reset() {
        owner = null
        directive = null
        last = null
        nextAttempt = 0
    }

    internal fun plan(
        tick: Int, activeSlot: Int?, idle: Boolean, empty: (Int) -> Boolean, stack: (Int) -> Supply?
    ): TravelKit.Swap? {
        val prior = last
        // A meal can restore the old selection before this tick. Check the original slot.
        if (prior != null && tick - prior.tick in 1..40 && empty(prior.slot)) {
            if (!idle || tick < nextAttempt) return null
            last = null // One attempt, including a missing spare or a rejected swap.
            val source = (9..35).firstOrNull { slot ->
                val spare = stack(slot)
                spare != null && spare.item == prior.item && (spare.uses == null || spare.uses > 2)
            } ?: return null
            nextAttempt = tick + 10
            return TravelKit.Swap(source, prior.slot)
        }
        val held = activeSlot?.let(stack)
        last = if (activeSlot != null && held?.lastUse() == true) LastUse(activeSlot, held.item, tick) else null
        return null
    }

    @Synchronized fun tick(agent: Agent) {
        val client = agent.client
        val player = client.player ?: return reset()
        val game = client.gameMode ?: return reset()
        val behavior = agent.config.behavior
        val menu = player.inventoryMenu
        val keys = client.options
        if (!behavior.fastMacros || !behavior.equipGear || !agent.activeSurvivalHelper() ||
            client.currentScreen() != null || player.containerMenu !== menu || !menu.carried.isEmpty ||
            player.isSleeping || agent.actionManager.currentAction == "drop" ||
            keys.keyDrop.isDown || keys.keySwapOffhand.isDown || keys.keyPickItem.isDown ||
            keys.keyInventory.isDown || keys.keyHotbarSlots.any { it.isDown }) return reset()

        val current = agent.currentDirective ?: return reset()
        if (owner !== player || directive !== current) reset()
        owner = player
        directive = current
        val inv = player.inventory
        val lock = agent.inventoryOps.autoEquipLock
        fun occupied() = agent.actionManager.isBusy || agent.actionManager.currentAction != null ||
            agent.modeRunner.isRunning || agent.navigation.isPathing
        val busy = occupied()
        val idle = !busy && !lock.isLocked && !player.isUsingItem && !player.isOnFire && !player.isInLava &&
            !player.isUnderWater && !keys.keyAttack.isDown && !keys.keyUse.isDown && !keys.keyShift.isDown &&
            !keys.keyUp.isDown && !keys.keyDown.isDown && !keys.keyLeft.isDown && !keys.keyRight.isDown &&
            !keys.keyJump.isDown && !keys.keySprint.isDown
        val (source, hotbar) = plan(player.tickCount, inv.selectedSlot.takeIf { busy }, idle,
            { inv.getItem(it).isEmpty }, { inv.getItem(it).supply() }) ?: return
        if (!lock.tryLock()) return
        try {
            if (occupied() || !agent.activeSurvivalHelper() || agent.currentDirective !== current ||
                !inv.getItem(hotbar).isEmpty) return
            val from = inv.getItem(source).copy()
            game.handleContainerInput(menu.containerId, source, hotbar, ContainerInput.SWAP, player)
            if (inv.getItem(source).isEmpty && ItemStack.matches(from, inv.getItem(hotbar)))
                BrainEventBus.emit("hotbar_refill", mapOf("item" to from.itemId.path, "slot" to hotbar.toString()))
        } finally {
            lock.unlock()
        }
    }
}
