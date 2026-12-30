package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.inventory.AbstractContainerMenu
import org.mindcraftce.mindcraftUnleashed.mixin.CraftingMenuAccess
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.display.RecipeDisplayId
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.SlotDisplayContext
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.MealHold
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.playerHandlerSlot
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalTarget
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

internal class ShieldRoutine {
    companion object {
        private val trips = setOf("mine", "goToYLevel", "explore")
        private val shield = Identifier.parse("shield")
        private val table = Identifier.parse("crafting_table")

        // Leave the iron and sticks for another pick. Unknown goals may reserve either material.
        internal fun spare(goal: String, directive: TaskDirective, iron: Int, planks: Int, readyPick: Boolean = false): Boolean {
            if (iron < (if (readyPick) 1 else 4) || planks < 8) return false
            return listOf(goal, directive.objective, directive.briefing, directive.directive).all { text ->
                if (text.isBlank() || text == "Assemble enchanted diamond equipment") return@all true
                val route = SurvivalRoute.parse(text)
                if (route != null) return@all route.fullSet || route.target.startsWith("diamond")
                when (val target = GoalManager.parseTarget(text)) {
                    is GoalTarget.LocationReached -> true
                    is GoalTarget.InventoryItem -> target.itemId == "minecraft:diamond"
                    else -> false
                }
            }
        }

        internal fun shieldGrid(grid: List<String?>) = grid.size == 9 && grid[1] == "iron_ingot" &&
            grid[6] == null && grid[8] == null && listOf(0, 2, 3, 4, 5, 7).all { grid[it]?.endsWith("_planks") == true }
    }

    private var attemptedGoal: String? = null
    private var raised: MealHold? = null

    // Same tick boundary as eating. A broken or disabled shield must never turn into a main-hand click.
    fun hold(press: (Boolean) -> Unit, using: () -> Boolean) {
        raised = MealHold(press).also { it.start(using) }
    }

    fun tick() { raised?.tick() }

    fun release() {
        raised?.release()
        raised = null
    }

    private fun ItemStack.plain() = !isEmpty && componentsPatch.isEmpty && itemId.namespace == "minecraft"

    private fun supplies(player: LocalPlayer, goal: String, directive: TaskDirective): Boolean {
        var iron = 0
        var planks = 0
        var readyPick = false
        for (slot in 0..35) {
            val stack = player.inventory.getItem(slot)
            if (stack.itemId.namespace == "minecraft" && stack.itemId.path in setOf("iron_pickaxe", "diamond_pickaxe", "netherite_pickaxe") &&
                stack.maxDamage - stack.damageValue >= 64) readyPick = true
            if (!stack.plain()) continue
            if (stack.itemId.path == "iron_ingot") iron += stack.count
            if (stack.itemId.path.endsWith("_planks")) planks += stack.count
        }
        return spare(goal, directive, iron, planks, readyPick)
    }

    suspend fun prepare(agent: Agent, action: String) {
        if (action !in trips) return
        val directive = agent.currentDirective ?: return
        val goal = agent.goalManager.getActiveGoal() ?: return
        val client = agent.client
        val player = client.player ?: return
        val world = client.level ?: return
        val game = client.gameMode ?: return
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        fun safe() = context.isActive && client.player === player && client.level === world && client.gameMode === game &&
            agent.brain.currentGeneration() == generation && agent.currentDirective === directive &&
            agent.goalManager.getActiveGoal() === goal && agent.activeSurvivalHelper() && agent.config.behavior.fastMacros &&
            agent.config.behavior.equipGear && agent.config.behavior.selfDefense && !agent.assists.paused(Feature.SHIELD) &&
            !agent.modeRunner.isRunning && !agent.navigation.isPathing && !agent.sheltered &&
            player.isAlive && player.health >= 14f && player.foodData.foodLevel >= 8 && player.onGround() &&
            !player.isInWater && !player.isInLava && !player.isOnFire && !player.isSleeping && !player.isUsingItem &&
            !player.isSecondaryUseActive && !client.options.keyUse.isDown && !client.options.keyAttack.isDown &&
            player.offhandItem.isEmpty && player.containerMenu.carried.isEmpty &&
            world.entitiesForRendering().none { it.isAlive && it.type.category == MobCategory.MONSTER &&
                it.distanceTo(player) <= Threats.RANGED_RADIUS }

        fun owns(grid: CraftingMenu) = client.player === player && client.level === world &&
            player.containerMenu === grid && (client.currentScreen() as? AbstractContainerScreen<*>)?.menu === grid
        val lock = agent.inventoryOps.autoEquipLock
        if (!lock.tryLock()) return
        var opened: CraftingMenu? = null
        var attempted: BlockPos? = null
        fun expected(menu: AbstractContainerMenu): Boolean {
            val table = attempted ?: return false
            if (menu !is CraftingMenu || menu !is CraftingMenuAccess) return false
            return menu.`mindcraftUnleashed$tableAccess`().evaluate({ level, pos ->
                level.dimension() == world.dimension() && pos == table
            }, false)
        }
        try {
            // Crafting.craft may make a station or gather wood. Request one unlocked recipe in reach instead.
            var recipe: RecipeDisplayId? = null
            // Identify our menu even if cancelled after the click, before the server's open packet.
            cleanup(1_000) {
                val opening = currentCoroutineContext()
                recipe = onMainThread {
                    if (!opening.isActive || !safe() || client.currentScreen() != null || player.containerMenu !== player.inventoryMenu ||
                        (1..4).any { player.inventoryMenu.slots[it].hasItem() } || agent.inventoryOps.findItem(shield) != null ||
                        attemptedGoal == goal.id || goal.subGoals.isNotEmpty() || player.inventory.freeSlot < 0 ||
                        !supplies(player, goal.description, directive)) return@onMainThread null
                    val inv = player.inventory
                    val hand = (0..8).firstOrNull {
                        val stack = inv.getItem(it)
                        stack.isEmpty || (stack.plain() && stack.itemId.path == "iron_ingot")
                    } ?: return@onMainThread null
                    val pos = agent.worldReader.findNearestBlock(table, 4) ?: return@onMainThread null
                    val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(pos), ClipContext.Fluid.NONE)
                        ?.takeIf { it.blockPos == pos } ?: return@onMainThread null
                    val params = SlotDisplayContext.fromLevel(world)
                    val entry = player.recipeBook.collections.asSequence().flatMap { it.recipes.asSequence() }.firstOrNull {
                        val display = it.display()
                        display is ShapedCraftingRecipeDisplay && display.width() == 3 && display.height() == 3 &&
                            display.result().resolveForStacks(params).any { item -> item.itemId == shield }
                    } ?: return@onMainThread null
                    if (!safe()) return@onMainThread null
                    attemptedGoal = goal.id
                    val prior = inv.selectedSlot
                    try {
                        inv.selectedSlot = hand
                        player.aimAt(hit.location)
                        if (game.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) attempted = pos
                    } finally {
                        inv.selectedSlot = prior
                    }
                    entry.id().takeIf { attempted != null }
                } ?: return@cleanup
                awaitUntil(600) { onMainThread { client.player !== player || player.containerMenu !== player.inventoryMenu } }
                val id = TripMenu.confirmedId(agent, player, ::expected) ?: return@cleanup
                opened = onMainThread {
                    (player.containerMenu as? CraftingMenu)?.takeIf {
                        TripMenu.matches(id, it.containerId, owns(it), it.carried.isEmpty)
                    }
                }
                opened?.let { grid -> awaitUntil(200) { onMainThread { grid.stateId != 0 } } }
            }
            val grid = opened ?: return
            val id = recipe ?: return
            val placed = onMainThread {
                if (!safe() || !owns(grid) || grid.stateId == 0 || !supplies(player, goal.description, directive) ||
                    (0..9).any { grid.slots[it].hasItem() }) return@onMainThread false
                game.handlePlaceRecipe(grid.containerId, id, false)
                true
            }
            if (!placed) return
            awaitUntil(750) { onMainThread { !safe() || !owns(grid) || grid.slots[0].hasItem() } }
            onMainThread {
                if (!safe() || !owns(grid) || player.inventory.freeSlot < 0) return@onMainThread
                val output = grid.slots[0].item
                if (output.itemId != shield || output.count != 1 || !output.plain()) return@onMainThread
                val inputs = (1..9).map { slot ->
                    val stack = grid.slots[slot].item
                    if (stack.isEmpty) null else if (stack.plain() && stack.count == 1) stack.itemId.path
                    else return@onMainThread
                }
                if (!shieldGrid(inputs)) return@onMainThread
                game.handleContainerInput(grid.containerId, 0, 0, ContainerInput.QUICK_MOVE, player)
                val slot = agent.inventoryOps.findItem(shield) ?: return@onMainThread
                player.closeContainer()
                if (safe() && player.containerMenu === player.inventoryMenu && slot in 0..35) {
                    game.handleContainerInput(player.inventoryMenu.containerId, playerHandlerSlot(slot),
                        Inventory.SLOT_OFFHAND, ContainerInput.SWAP, player)
                    if (player.offhandItem.itemId == shield) BrainEventBus.emit("shield_prepared")
                }
            }
        } finally {
            try {
                if (attempted != null && opened == null) TripMenu.closeLate(agent, player, ::expected)
                opened?.let { grid -> cleanup { onMainThread { if (owns(grid)) player.closeContainer() } } }
            } finally {
                lock.unlock()
            }
        }
    }
}
