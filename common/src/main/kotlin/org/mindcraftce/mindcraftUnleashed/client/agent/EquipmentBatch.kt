package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.item.crafting.display.SlotDisplayContext
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.mixin.CraftingMenuAccess

/** One bounded, explicitly requested set of missing pieces. Never keep a station across actions. */
internal object EquipmentBatch {
    internal fun recipeReady(target: String, result: String?, inputs: List<String>): Boolean {
        val piece = listOf(target)
        return result == target && inputs.all { it == "diamond" || it == "stick" } &&
            inputs.count { it == "diamond" } == SurvivalRoute.diamondsFor(piece) &&
            inputs.count { it == "stick" } == SurvivalRoute.sticksFor(piece)
    }

    private fun blocked(reason: String) = ToolResult.blocked(reason, reason, ToolCodes.INCOMPLETE)

    suspend fun obtain(agent: Agent, items: List<String>): ToolResult {
        val client = agent.client
        val player = client.player ?: return blocked("No player")
        val world = client.level ?: return blocked("No world")
        val server = client.singleplayerServer ?: return blocked("Batch crafting needs private survival.")
        val goal = agent.goalManager.getActiveGoal() ?: return blocked("No equipment goal")
        if (SurvivalRoute.parse(goal.description)?.fullSet != true) return blocked("Obtain a single item for this goal.")
        val directive = agent.currentDirective ?: return blocked("No equipment task")
        val context = currentCoroutineContext()
        // Run once authorizes this dispatched action and leaves the next-call pause set.
        val approved = agent.currentAction == "obtain" && BrainEventBus.isPaused.get()
        fun safe() = context.isActive && agent.activeSurvivalHelper(approvedAction = approved) && agent.config.behavior.fastMacros &&
            client.singleplayerServer === server && client.player === player && client.level === world &&
            agent.currentDirective === directive &&
            agent.goalManager.getActiveGoal() === goal && player.health >= 14 && player.foodData.foodLevel >= 8 &&
            !player.isInLava && !player.isOnFire && !player.isUsingItem && !agent.modeRunner.isRunning
        fun idle() = safe() && player.containerMenu === player.inventoryMenu &&
            player.inventoryMenu.carried.isEmpty && client.currentScreen() == null
        val ids = items.map(Identifier::parse)
        val ops = agent.inventoryOps
        val stick = Identifier.parse("stick")
        val need = SurvivalRoute.sticksFor(items)
        val table = Identifier.parse("crafting_table")
        val diamond = Identifier.parse("diamond")
        fun usable(id: Identifier) = (0..35).sumOf { slot ->
            val stack = player.inventory.getItem(slot)
            if (stack.itemId == id && stack.componentsPatch.isEmpty) stack.count else 0
        }
        val lock = ops.autoEquipLock
        if (!lock.tryLock()) return blocked("Inventory busy. Recheck equipment.")
        try {
            val deficit = onMainThread {
                if (!idle() || ids.any { ops.countItem(it) > 0 } ||
                    usable(diamond) < SurvivalRoute.diamondsFor(items) ||
                    usable(table) == 0 || usable(table) != ops.countItem(table) ||
                    (0..35).count { player.inventory.getItem(it).isEmpty } <= items.size ||
                    (1..4).any { player.inventoryMenu.slots[it].hasItem() }) return@onMainThread null
                need - usable(stick)
            } ?: return blocked("Equipment or supplies changed. Recheck inventory before crafting.")
            if (deficit > 0) {
                val made = agent.crafting.craft(stick, deficit)
                if (!made.success) return blocked(made.message)
            }
            if (!onMainThread { idle() && usable(stick) >= need && usable(table) > 0 }) return blocked("Cannot start the equipment batch.")
            return agent.crafting.withEquipmentTable(::idle) { pos ->
                fun expected(menu: AbstractContainerMenu): Boolean {
                    if (menu !is CraftingMenu || menu !is CraftingMenuAccess) return false
                    return menu.`mindcraftUnleashed$tableAccess`().evaluate({ level, at ->
                        level.dimension() == world.dimension() && at == pos
                    }, false)
                }
                var opened: CraftingMenu? = null
                try {
                    val sentOpen = onMainThread {
                        if (!idle() || player.isSecondaryUseActive) return@onMainThread false
                        val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(pos), ClipContext.Fluid.NONE)
                        hit?.blockPos == pos && client.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)?.consumesAction() == true
                    }
                    if (!sentOpen) return@withEquipmentTable blocked("Cannot safely open the table.")
                    awaitUntil(1500) { onMainThread { player.containerMenu !== player.inventoryMenu } }
                    val candidate = onMainThread { player.containerMenu as? CraftingMenu }
                        ?: return@withEquipmentTable blocked("Could not open the crafting table.")
                    val id = TripMenu.confirmedId(agent, player, ::expected)
                    fun owns() = client.player === player && client.level === world && player.containerMenu === candidate &&
                        (client.currentScreen() as? AbstractContainerScreen<*>)?.menu === candidate
                    if (id == null || !onMainThread { TripMenu.matches(id, candidate.containerId, owns(), candidate.carried.isEmpty) })
                        return@withEquipmentTable blocked("Could not confirm the crafting table.")
                    opened = candidate
                    fun ready() = safe() && owns() && candidate.carried.isEmpty &&
                        world.getBlockState(pos).block == Blocks.CRAFTING_TABLE
                    val game = client.gameMode ?: return@withEquipmentTable blocked("No game mode")
                    // Server acknowledgement prevents a predicted shift click from advancing the batch.
                    suspend fun confirmed(target: Identifier) = withContext(server.asCoroutineDispatcher()) {
                        val owner = server.playerList.getPlayer(player.uuid) ?: return@withContext false
                        owner.containerMenu.containerId == id && expected(owner.containerMenu) &&
                            (0..35).any { owner.inventory.getItem(it).itemId == target }
                    }
                    val crafted = mutableListOf<String>()
                    for (target in ids) {
                        val sent = onMainThread {
                            if (!ready() || player.inventory.freeSlot < 0 || ops.countItem(target) != 0 ||
                                (0..9).any { candidate.slots[it].hasItem() }) return@onMainThread false
                            val params = SlotDisplayContext.fromLevel(world)
                            val recipe = player.recipeBook.collections.asSequence().flatMap { it.recipes.asSequence() }
                                .firstOrNull { entry -> entry.display().result().resolveForStacks(params).any {
                                    it.itemId == target && it.count == 1
                                } } ?: return@onMainThread false
                            game.handlePlaceRecipe(id, recipe.id(), false)
                            true
                        }
                        if (!sent) break
                        // The result packet can precede the ingredient slots by a server tick.
                        fun matches(): Boolean {
                            val result = candidate.slots[0].item
                            if (result.itemId != target || result.count != 1) return false
                            val inputs = (1..9).map { candidate.slots[it].item }.filterNot { it.isEmpty }
                            if (inputs.any { it.count != 1 || !it.componentsPatch.isEmpty ||
                                    (it.itemId != diamond && it.itemId != stick) }) return false
                            return recipeReady(target.path, result.itemId.path, inputs.map { it.itemId.path })
                        }
                        awaitUntil(1000) { onMainThread { !ready() || matches() } }
                        val taken = onMainThread {
                            if (!ready() || player.inventory.freeSlot < 0 || !matches()) return@onMainThread false
                            game.handleContainerInput(id, 0, 0, ContainerInput.QUICK_MOVE, player)
                            ops.countItem(target) > 0
                        }
                        if (!taken || !awaitUntil(1000) { confirmed(target) }) break
                        if (!onMainThread { ready() && ops.countItem(target) > 0 }) break
                        crafted += target.path
                    }
                    val message = "Crafted ${crafted.size}/${items.size} at one table: ${crafted.joinToString()}"
                    if (crafted.size == items.size) ToolResult.ok(message)
                    else blocked("$message. Recheck inventory and obtain ${items[crafted.size]} separately.")
                } finally {
                    val grid = opened
                    if (grid == null) TripMenu.closeLate(agent, player, ::expected)
                    else cleanup { onMainThread {
                        if (client.player === player && client.level === world && player.containerMenu === grid &&
                            (client.currentScreen() as? AbstractContainerScreen<*>)?.menu === grid && grid.carried.isEmpty)
                            player.closeContainer()
                    } }
                }
            }
        } finally {
            lock.unlock()
        }
    }
}
