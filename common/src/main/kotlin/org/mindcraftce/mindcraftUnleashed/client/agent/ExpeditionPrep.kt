package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import net.minecraft.world.entity.MobCategory
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg

/** Runs inside the original action, so Stop, defense and the action timeout also cover preparation. */
internal object ExpeditionPrep {
    private val trips = setOf("explore", "goToYLevel", "mine")

    internal fun descentBlocker(drop: Int, food: Int, health: Float, pickUses: Int?): String? = when {
        drop < 16 -> null
        health < 10f -> "Recover health before a long descent."
        food < 8 -> "Eat before descending. Search for food here first."
        pickUses == null -> "Bring a pickaxe before descending."
        pickUses < 12 -> "Only $pickUses pickaxe uses left. Make or retrieve a spare before descending."
        else -> null
    }

    // Main thread. Nested obtains and scripts can also invoke the altitude tool directly.
    fun checkDescent(agent: Agent, y: Int): ToolResult? {
        if (!agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros ||
            agent.assists.paused(Feature.TRIP)) return null
        val player = agent.client.player ?: return null
        val uses = player.inventory.nonEmptyStacks().filter { (slot, stack) ->
            slot < 36 && stack.itemId.path.endsWith("_pickaxe")
        }.maxOfOrNull { (_, stack) -> stack.maxDamage - stack.damageValue }
        return descentBlocker(player.blockPosition().y - y, player.foodData.foodLevel, player.health, uses)
            ?.let { ToolResult.blocked(it, it, ToolCodes.BLOCKED) }
    }

    suspend fun prepare(agent: Agent, action: String, args: Map<String, Any?>): ToolResult? {
        if (action !in trips) return null
        if (action == "mine" && (args.listArg("block").isNullOrEmpty() || (args.intArg("count") ?: 1) <= 0)) return null
        val directive = agent.currentDirective ?: return null
        val goal = agent.goalManager.getActiveGoal() ?: return null
        val client = agent.client
        val player = client.player ?: return null
        val level = client.level ?: return null
        val context = currentCoroutineContext()
        fun current() = context.isActive && player === client.player && level === client.level &&
            agent.currentDirective === directive && agent.goalManager.getActiveGoal() === goal &&
            agent.activeSurvivalHelper() && agent.config.behavior.fastMacros
        fun clear() = current() && !agent.modeRunner.isRunning && !player.isInWater && player.onGround() &&
            !player.isOnFire && !player.isInLava && !player.isSleeping && !agent.sheltered &&
            client.currentScreen() == null && player.containerMenu === player.inventoryMenu &&
            player.inventoryMenu.carried.isEmpty && !agent.navigation.isPathing &&
            level.entitiesForRendering().none { it.isAlive && it.type.category == MobCategory.MONSTER &&
                it.distanceToSqr(player) <= Threats.RANGED_RADIUS * Threats.RANGED_RADIUS }
        fun canEat() = clear() && agent.config.behavior.autoEat && !agent.assists.paused(Feature.TRIP)
        val y = if (action == "goToYLevel") args.intArg("y") ?: return null else null
        if (!onMainThread { current() && (y == null || y < player.blockPosition().y) }) return null
        // An open menu prevents inventory work, but the read-only descent check must still run.
        val skipMenus = onMainThread {
            client.currentScreen() != null || player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty
        }
        val meal = !skipMenus && onMainThread {
            if (!canEat() || player.foodData.foodLevel >= FoodPolicy.REGEN_MIN || !agent.inventoryOps.canStartMeal())
                return@onMainThread false
            val slot = agent.inventoryOps.findFood() ?: return@onMainThread false
            val food = player.inventory.getItem(slot)
            food.itemId.namespace == "minecraft" && food.componentsPatch.isEmpty &&
                !FoodPolicy.isPrecious(food.itemId.path) && food.itemId.path !in setOf("chicken", "rotten_flesh") &&
                agent.inventoryOps.findItem(food.itemId) == slot
        }
        if (meal && agent.inventoryOps.directBite({ !canEat() }, plainFoodOnly = true)) BrainEventBus.emit("expedition_meal")

        val interrupted = ToolResult.cancelled("Trip changed during preparation. Recheck the assignment.")
        val blocker = onMainThread {
            if (!current()) return@onMainThread interrupted
            if (y == null) return@onMainThread null
            checkDescent(agent, y)
        }
        if (blocker != null || skipMenus) return blocker
        if (onMainThread { clear() && !agent.assists.paused(Feature.SHIELD) }) agent.shieldRoutine.prepare(agent, action)
        context.ensureActive()
        if (onMainThread { clear() && !agent.assists.paused(Feature.BANK) }) agent.expeditionBank.prepare(agent, action)
        return onMainThread {
            when {
                !current() -> interrupted
                player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty ->
                    ToolResult.cancelled("A container is still open. Check its contents and close it before travelling.")
                else -> null
            }
        }
    }
}
