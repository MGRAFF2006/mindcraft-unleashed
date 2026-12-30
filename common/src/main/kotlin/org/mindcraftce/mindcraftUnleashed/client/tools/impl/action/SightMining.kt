package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import baritone.api.BaritoneAPI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.hasCloseHostile
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.Navigation
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianHold
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.PortalProtection
import org.mindcraftce.mindcraftUnleashed.client.skills.RequiredDimension
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import kotlin.math.abs

/** Search by looking, then revealing a horizontal strip of rock one face at a time. */
internal object SightMining {
    private const val BRANCH_LENGTH = 16
    private val rock = setOf("stone", "deepslate", "tuff", "granite", "andesite", "diorite", "calcite", "netherrack")

    internal fun depth(names: List<String>, dimension: RequiredDimension): Int? {
        val targets = names.map { it.removePrefix("minecraft:") }
        if (targets.isEmpty()) return null
        return AcquisitionRegistry.MINE_SOURCES.values.firstOrNull { source ->
            (source.dimension ?: RequiredDimension.OVERWORLD) == dimension && targets.all { it in source.blocks }
        }?.preferredY
    }

    internal data class Step(val pos: BlockPos, val dig: Boolean)

    // Consider just the next column, head before feet. Never probe for a better direction behind it.
    internal fun nextColumn(
        feet: BlockPos, heading: Direction, air: (BlockPos) -> Boolean,
        visibleRock: (BlockPos) -> Boolean, supported: (BlockPos) -> Boolean
    ): Step? {
        val next = feet.relative(heading)
        for (pos in listOf(next.above(), next)) {
            if (!air(pos)) return if (visibleRock(pos)) Step(pos, true) else null
        }
        return if (supported(next.below())) Step(next, false) else null
    }

    internal fun report(label: String, count: Int, gained: Int, explored: Int, reason: String): ToolResult {
        val progress = "Collected $gained of $count from $label. Explored $explored tunnel blocks."
        return when {
            gained >= count -> ToolResult.ok(progress)
            gained > 0 -> ToolResult.partial("$progress $reason", ToolCodes.INCOMPLETE)
            else -> ToolResult.failed("$progress $reason", ToolCodes.NOT_FOUND)
        }
    }

    suspend fun mine(agent: Agent, names: List<String>, count: Int, breakPlaced: Boolean): ToolResult {
        if (count < 1) return ToolResult.failed("Choose a positive count.", ToolCodes.BAD_ARGS)
        val client = agent.client
        val player = client.player ?: return ToolResult.cancelled("Player changed.")
        val world = client.level ?: return ToolResult.cancelled("World changed.")
        val directive = agent.currentDirective
        val goal = agent.goalManager.getActiveGoal()
        val context = currentCoroutineContext()
        val ids = names.map(Identifier::parse).toSet()
        val label = names.joinToString("/")
        val drops = MiningOutcome.dropsOf(names)
        val settings = BaritoneAPI.getSettings()
        val origin = player.blockPosition()
        val heading = player.direction
        val level = depth(names, when (world.dimension()) {
            Level.OVERWORLD -> RequiredDimension.OVERWORLD
            Level.NETHER -> RequiredDimension.NETHER
            else -> RequiredDimension.END
        })
        val before = onMainThread { InventorySnapshot.take(player) }
        fun gained() = MiningOutcome.targetGain(names, InventorySnapshot.diff(before, InventorySnapshot.take(player)))
        fun current() = context.isActive && agent.fairPlay && !agent.disconnected && agent.inventoryOps.privateSurvivalHelper() &&
            client.level === world && client.player === player && agent.currentDirective === directive &&
            agent.goalManager.getActiveGoal() === goal && player.isAlive && !client.isPaused &&
            !BrainEventBus.isPaused.get() && client.currentScreen() == null &&
            player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty
        fun withinLeash(pos: BlockPos) = !Navigation.beyondLeash(origin, pos, agent.navigation.maxTravelBlocks)
        fun safe() = current() && agent.config.behavior.baritoneAllowBreak && settings.allowBreak.value &&
            !player.isUsingItem && !player.isPassenger && player.onGround() && !player.isInLava &&
            !player.isOnFire && !player.isInWater && !agent.modeRunner.isRunning &&
            player.health >= 10f && player.foodData.foodLevel >= 8 && player.inventory.freeSlot >= 0 &&
            withinLeash(player.blockPosition())

        fun visibleRock(pos: BlockPos): Boolean {
            if (!agent.worldReader.canSee(pos)) return false
            val id = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).block)
            return id.namespace == "minecraft" && id.path in rock
        }

        // Adjacent fluid and falling blocks veto a dig. They never supply targets or headings.
        fun mayDig(pos: BlockPos, target: Boolean): Boolean {
            if (!safe() || agent.navigation.isPathing || !withinLeash(pos) ||
                !agent.worldReader.canSee(pos) ||
                (pos.y < player.blockPosition().y && player.boundingBox.intersects(AABB(pos.above())))) return false
            val state = world.getBlockState(pos)
            val block = state.block
            if (block == Blocks.OBSIDIAN && (Direction.entries.any { world.getBlockState(pos.relative(it)).block == Blocks.NETHER_PORTAL } ||
                    PortalProtection.isIntactPortalFrame(pos, { world.getBlockState(it).block == Blocks.OBSIDIAN }, world::isEmptyBlock)))
                return false
            val id = BuiltInRegistries.BLOCK.getKey(block)
            val matches = if (target) id in ids else id.namespace == "minecraft" && id.path in rock
            return matches && !state.isAir && state.fluidState.isEmpty && !state.hasBlockEntity() &&
                ((target && breakPlaced) || !agent.blockInteraction.isOwnBlock(pos)) &&
                block !in settings.blocksToDisallowBreaking.value && block !in settings.blocksToAvoidBreaking.value &&
                world.getBlockState(pos.above()).block !is FallingBlock &&
                Direction.entries.none { d ->
                    val neighbor = pos.relative(d)
                    !world.hasChunkAt(neighbor) || !world.getFluidState(neighbor).isEmpty || Hazards.isBurnHazard(world, neighbor)
                }
        }

        suspend fun dig(pos: BlockPos, target: Boolean): Boolean {
            val lock = agent.inventoryOps.autoEquipLock
            if (!lock.tryLock()) return false
            try {
                val state = onMainThread {
                    if (!mayDig(pos, target) || client.options.keyAttack.isDown) return@onMainThread null
                    val block = world.getBlockState(pos)
                    val tool = player.inventory.nonEmptyStacks().filter { (slot, stack) ->
                        slot in 0..35 && stack.getDestroySpeed(block) > 1f &&
                            (!block.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(block))
                    }.maxByOrNull { it.value.getDestroySpeed(block) }
                    if (tool != null && !agent.inventoryOps.selectIfReady(tool.value.itemId) { mayDig(pos, target) })
                        return@onMainThread null
                    block
                } ?: return false
                // Vanilla keeps mining only while the crosshair still hits this exact block.
                val hold = ObsidianHold(ready = {
                    mayDig(pos, target) && world.getBlockState(pos).block == state.block &&
                        (!state.requiresCorrectToolForDrops() || player.mainHandItem.isCorrectToolForDrops(state))
                }, aimed = {
                    val hit = client.hitResult
                    hit is BlockHitResult && hit.type == HitResult.Type.BLOCK && hit.blockPos == pos
                }, begin = {
                    client.gameMode?.startDestroyBlock(pos, (client.hitResult as BlockHitResult).direction) == true
                })
                try {
                    val started = onMainThread {
                        if (!hold.start()) return@onMainThread false
                        player.aimAt(Vec3.atCenterOf(pos))
                        true
                    }
                    if (!started) return false
                    if (!awaitUntil(1_000L, 50L) { onMainThread { hold.acquired || !hold.running() } }) return false
                    awaitUntil(20_000L, 50L) { onMainThread { !hold.running() } }
                    return onMainThread {
                        val broken = current() && hold.acquired && world.getBlockState(pos).isAir
                        if (broken) agent.blockInteraction.forgetPlaced(pos)
                        broken
                    }
                } finally {
                    cleanup { onMainThread { hold.release() } }
                }
            } finally {
                lock.unlock()
            }
        }

        suspend fun stopped(): ToolResult = onMainThread {
            if (!current()) return@onMainThread ToolResult.cancelled("Mining interrupted.")
            val collected = gained()
            val reason = "Reassess safety, inventory room and the route to a visible face."
            MiningOutcome.interrupted(label, collected, "$collected collected", reason)
        }
        var explored = 0
        var broken = 0
        val visited = mutableSetOf<BlockPos>()
        var reason = "Try another exposed face or start a parallel branch a few blocks away."
        var stepsLeft = 64 + BRANCH_LENGTH * 3
        while (broken < count && broken < 64 && stepsLeft-- > 0) {
            if (!onMainThread { safe() && !hasCloseHostile(agent) }) return stopped()
            val target = onMainThread {
                if (!current()) return@onMainThread null
                val feet = player.blockPosition()
                agent.worldReader.getNearbyBlocks(feet, 24).firstOrNull {
                    it.id in ids && it.pos !in visited && it.pos != feet.below() && withinLeash(it.pos) &&
                        agent.worldReader.canSee(it.pos) &&
                        agent.navigation.recentBlockHazardAbort(it.pos, feet) == null &&
                        (breakPlaced || !agent.blockInteraction.isOwnBlock(it.pos))
                }?.pos
            }
            if (target != null) {
                visited += target
                if (!agent.navigation.isWithinReach(target, 3.5)) {
                    val nav = agent.navigation.goNearOutcome(target, 2, 8_000L)
                    if (nav.result == PathResult.CANCELLED) {
                        if (nav.cause?.kind == StopKind.HAZARD)
                            agent.navigation.recordBlockHazardAbort(target, player.blockPosition(), nav.cause)
                        return MiningOutcome.interrupted(label, onMainThread { gained() }, "$broken blocks mined",
                            nav.cause?.takeIf { it.kind == StopKind.HAZARD }?.detail)
                    }
                    if (nav.result != PathResult.SUCCESS) return stopped()
                }
                if (!dig(target, true)) return stopped()
                broken++
                // Wait for a fresh observation, otherwise the per-tick survey still shows the old wall.
                val tick = player.tickCount
                awaitUntil(300L, 50L) { onMainThread { !current() || player.tickCount != tick } }
                if (onMainThread { gained() >= count }) break
                continue
            }
            if (broken > 0 || explored >= BRANCH_LENGTH) break
            if (level == null || abs(player.blockPosition().y - level) > 8) {
                reason = if (level == null) "Explore new terrain and look for exposed $label."
                    else "No exposed $label. Move safely to Y=$level, then try a horizontal branch."
                break
            }
            val step = onMainThread {
                if (!safe()) return@onMainThread null
                nextColumn(player.blockPosition(), heading,
                    { agent.worldReader.canSee(it) && world.isEmptyBlock(it) }, ::visibleRock) { floor ->
                    if (!agent.worldReader.canSee(floor)) return@nextColumn false
                    val state = world.getBlockState(floor)
                    state.fluidState.isEmpty && state.isFaceSturdy(world, floor, Direction.UP) && !Hazards.isBurnHazard(world, floor)
                }?.takeIf { withinLeash(it.pos) }
            } ?: break
            if (step.dig) {
                if (!dig(step.pos, false)) return stopped()
            } else {
                val move = agent.navigation.goToOutcome(step.pos, 3_000L)
                if (move.result == PathResult.CANCELLED) return ToolResult.cancelled("Tunnel walk interrupted.")
                if (player.blockPosition() != step.pos) break
                explored++
            }
        }

        if (!onMainThread { current() }) return ToolResult.cancelled("Mining interrupted.")
        val pickup = if (broken > 0 && drops.isNotEmpty() && onMainThread { gained() < count && safe() })
            DropPickup.afterSettling(agent, 8.0, targets = drops, match = { current() && agent.worldReader.canSee(it) }).result else null
        val got = onMainThread { gained() }
        MiningOutcome.pickupStop(label, got, "$got collected", pickup)?.let { return it }
        return report(label, count, got, explored, reason)
    }
}
