package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import net.minecraft.core.component.DataComponents
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode

/** Main thread. Only the private integrated server can opt into these extra survival behaviors. */
internal fun Agent.activeSurvivalHelper(requireDirective: Boolean = true, approvedAction: Boolean = false): Boolean =
    config.behavior.agentMode == AgentMode.HELPER && config.behavior.brainEnabled &&
        client.singleplayerServer?.isPublished == false && client.gameMode?.playerMode == GameType.SURVIVAL &&
        !disconnected && !recoveryInFlight && !llmPaused && !client.isPaused && (approvedAction || !BrainEventBus.isPaused.get()) &&
        client.level != null && client.player?.isAlive == true && (!requireDirective || currentDirective != null) &&
        goalManager.getActiveGoal() != null

internal object TravelKit {
    private val trips = setOf("mine", "obtain", "goToYLevel", "goToBlock", "goToBlockType",
        "goToWaypoint", "explore", "huntEntity", "build")
    private val blocks = setOf("cobblestone", "cobbled_deepslate", "stone", "deepslate",
        "dirt", "granite", "diorite", "andesite", "tuff", "netherrack", "blackstone")
    private val keep = setOf("shield", "totem_of_undying", "bow", "crossbow", "golden_apple", "enchanted_golden_apple")

    data class Stack(val slot: Int, val item: String, val count: Int = 1, val nutrition: Int = 0, val remaining: Int = Int.MAX_VALUE)
    data class Swap(val source: Int, val hotbar: Int)

    fun plan(stacks: List<Stack>, selected: Int): List<Swap> {
        val bag = stacks.filter { it.slot in 0..35 }.sortedBy { it.slot }
        val food = FoodPolicy.choose(bag.filter { it.nutrition > 0 && !FoodPolicy.isPrecious(it.item) }
            .map { FoodPolicy.Food(it.slot, it.item, it.nutrition) }, FoodPolicy.HUNGRY)
        fun tool(candidates: List<Stack>) = candidates.maxWithOrNull(
            compareBy<Stack> { it.remaining >= 12 }.thenBy { Threats.weaponScore(it.item) }.thenBy { it.remaining }
        )?.slot
        val picks = bag.filter { it.item.endsWith("_pickaxe") }
        val pick = tool(picks)
        val backup = if (picks.any { it.slot == pick && it.remaining < 64 }) tool(picks.filter { it.slot != pick }) else null
        val wanted = listOfNotNull(
            tool(bag.filter { Threats.weaponScore(it.item) >= 100 }),
            pick,
            food,
            bag.firstOrNull { it.item == "water_bucket" }?.slot,
            bag.filter { it.item in blocks }.maxByOrNull { it.count }?.slot,
            bag.firstOrNull { it.item == "torch" }?.slot,
            backup
        )
        val occupied = bag.associateBy { it.slot }
        val spare = (8 downTo 0).filter { it != selected && it !in wanted && occupied[it]?.item !in keep }
            .sortedBy { it in occupied }
        return wanted.filter { it >= 9 }.zip(spare, ::Swap)
    }

    suspend fun prepare(agent: Agent, action: String) {
        if (action !in trips) return
        val directive = agent.currentDirective ?: return
        val context = currentCoroutineContext()
        // Do not wait on enchanting, interrupt another mode or take ownership of an open menu.
        onMainThread {
            if (!agent.playerHabits.enabled || !agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros ||
                agent.assists.paused(SurvivalAssists.Feature.TRIP) || !agent.config.behavior.equipGear || agent.currentDirective !== directive ||
                agent.client.currentScreen() != null || agent.modeRunner.isRunning || !context.isActive) return@onMainThread
            val player = agent.client.player ?: return@onMainThread
            val menu = player.inventoryMenu
            if (player.containerMenu !== menu || !menu.carried.isEmpty || player.isUsingItem ||
                player.isInLava || player.isOnFire || player.isUnderWater) return@onMainThread
            val game = agent.client.gameMode ?: return@onMainThread
            val lock = agent.inventoryOps.autoEquipLock
            if (!lock.tryLock()) return@onMainThread
            try {
                val inv = player.inventory
                val bag = inv.nonEmptyStacks().map { (slot, stack) ->
                    val id = stack.itemId
                    Stack(slot, if (id.namespace == "minecraft") id.path else "",
                        stack.count, stack.get(DataComponents.FOOD)?.nutrition() ?: 0,
                        if (stack.isDamageableItem) stack.maxDamage - stack.damageValue else Int.MAX_VALUE)
                }
                val ready = mutableListOf<String>()
                for ((source, hotbar) in plan(bag, inv.selectedSlot)) {
                    if (!context.isActive || agent.currentDirective !== directive || !agent.activeSurvivalHelper()) break
                    val from = inv.getItem(source).copy()
                    val to = inv.getItem(hotbar).copy()
                    // All sources are main inventory slots 9..35, identical in the player menu.
                    game.handleContainerInput(menu.containerId, source, hotbar, ContainerInput.SWAP, player)
                    if (!ItemStack.matches(from, inv.getItem(hotbar)) || !ItemStack.matches(to, inv.getItem(source))) break
                    ready += from.itemId.path
                }
                if (ready.isNotEmpty()) BrainEventBus.emit("travel_kit", mapOf("prepared" to ready.joinToString()))
            } finally {
                lock.unlock()
            }
        }
    }
}
