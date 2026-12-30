package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.hasCloseHostile
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

// Eligibility for the old mode must not depend on the very switches that turn lighting off.
internal fun Agent.privateHelperWorld() =
    client.singleplayerServer?.isPublished == false && config.behavior.agentMode == AgentMode.HELPER

/** Operator switch for this connection. The individual behavior settings still apply. */
internal class PlayerHabits {
    @Volatile var enabled = true
    fun lightingEnabled(behavior: BehaviorConfig) =
        enabled && behavior.torchPlace && behavior.baritoneAllowPlace && behavior.fastMacros && behavior.brainEnabled

    // Reference identity only. A portal or respawn can replace the player and restart the tick counter.
    private var owner: Any? = null
    private var lastAttempt: BlockPos? = null
    private var nextTick = 0L

    fun bindTrail(player: Any?) {
        if (owner === player) return
        owner = player
        lastAttempt = null
        nextTick = 0
    }

    fun reservesTorches(goal: Goal): Boolean =
        (goal.status == GoalStatus.ACTIVE || goal.status == GoalStatus.PAUSED) &&
            (goal.description.contains("torch", ignoreCase = true) || goal.subGoals.any(::reservesTorches))

    fun needsLight(action: String?, light: Int, feet: BlockPos, tick: Int): Boolean =
        enabled && light < 7 && (action == null || action in travel) &&
            tick >= nextTick && (lastAttempt?.distSqr(feet) ?: Double.MAX_VALUE) >= 36.0

    fun attempted(feet: BlockPos, tick: Int, cooldownMs: Long) {
        lastAttempt = feet
        nextTick = tick + (cooldownMs / 50).coerceAtLeast(40L)
    }

    // One ordinary use on the client thread. Never aim, hold use, or suspend with a torch selected.
    fun lightTrail(agent: Agent) {
        val client = agent.client
        val player = client.player ?: return
        val world = client.level ?: return
        val game = client.gameMode ?: return
        val tick = player.tickCount
        val behavior = agent.config.behavior
        if (!lightingEnabled(behavior) || !agent.activeSurvivalHelper()) {
            bindTrail(null)
            return
        }
        bindTrail(player)
        if (tick % behavior.modeCheckIntervalTicks.coerceAtLeast(1) != 0 || tick < nextTick) return
        val feet = player.blockPosition()
        val action = agent.currentAction
        if (!needsLight(action, agent.worldReader.getLightLevel(feet), feet, tick)) return
        val keys = client.options
        val menu = player.inventoryMenu
        if (agent.modeRunner.isRunning || agent.sheltered || client.currentScreen() != null ||
            player.containerMenu !== menu || !menu.carried.isEmpty || player.isUsingItem || player.isSleeping ||
            !player.onGround() || player.isInWater || player.isInLava || player.isOnFire || game.isDestroying ||
            keys.keyUse.isDown || keys.keyAttack.isDown || keys.keyShift.isDown || keys.keyDrop.isDown ||
            keys.keySwapOffhand.isDown || keys.keyHotbarSlots.any { it.isDown }) return
        val inv = player.inventory
        val source = agent.inventoryOps.findItem(torch) ?: return
        if (source !in 0..35 || !inv.getItem(source).componentsPatch.isEmpty) return
        // Never displace a prepared tool in the middle of a trip.
        if (source >= 9 && !inv.getItem(agent.inventoryOps.tempHotbarSlot(inv.selectedSlot)).isEmpty) return
        if (hasCloseHostile(agent, Threats.RANGED_RADIUS)) return
        val goal = agent.goalManager.getActiveGoal() ?: return
        val directive = agent.currentDirective ?: return
        if (agent.goalManager.getAllGoals().any { it.status == GoalStatus.ACTIVE && reservesTorches(it) }) return

        // Use predictable, solid terrain only. Never right-click a container or replace a plant or fluid.
        val floor = feet.below()
        if (!world.getBlockState(feet).isAir || world.getBlockState(floor).block !in terrain) return
        val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(floor), ClipContext.Fluid.NONE) ?: return
        if (hit.blockPos != floor || hit.direction != Direction.UP) return
        val lock = agent.inventoryOps.autoEquipLock
        if (!lock.tryLock()) return
        val selected = inv.selectedSlot
        try {
            fun ready() = lightingEnabled(agent.config.behavior) && client.player === player && client.level === world &&
                client.currentScreen() == null && player.blockPosition() == feet && world.getBlockState(feet).isAir &&
                agent.currentDirective === directive && agent.goalManager.getActiveGoal() === goal &&
                agent.activeSurvivalHelper() && agent.currentAction == action && !agent.modeRunner.isRunning &&
                player.containerMenu === menu && menu.carried.isEmpty && !player.isUsingItem && !game.isDestroying
            if (!ready()) return
            attempted(feet, tick, behavior.modeCooldownMs)
            if (!agent.inventoryOps.selectIfReady(torch, ::ready) || !ready() ||
                player.mainHandItem.itemId != torch || !player.mainHandItem.componentsPatch.isEmpty) return
            if (game.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) {
                player.swingMainHand()
                if (world.getBlockState(feet).block == Blocks.TORCH) {
                    agent.blockInteraction.notePlaced(feet)
                    BrainEventBus.emit("mode_triggered", mapOf("mode_name" to "torchPlace"))
                }
            }
        } finally {
            inv.selectedSlot = selected
            lock.unlock()
        }
    }

    private companion object {
        val travel = setOf("mine", "goToYLevel", "goToBlock", "goToBlockType", "goToWaypoint", "explore")
        val torch by lazy { Identifier.parse("torch") }
        val terrain by lazy {
            setOf(Blocks.STONE, Blocks.DEEPSLATE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.TUFF,
                Blocks.COBBLESTONE, Blocks.COBBLED_DEEPSLATE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.NETHERRACK)
        }
    }
}
