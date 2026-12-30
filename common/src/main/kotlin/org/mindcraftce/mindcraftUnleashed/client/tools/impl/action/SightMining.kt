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
import net.minecraft.world.level.block.CocoaBlock
import net.minecraft.world.level.block.CropBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.NetherWartBlock
import net.minecraft.world.level.block.PitcherCropBlock
import net.minecraft.world.level.block.StemBlock
import net.minecraft.world.level.block.SweetBerryBushBlock
import net.minecraft.world.level.block.state.BlockState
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
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import kotlin.math.abs

/** Search by looking, then revealing a horizontal strip of rock one face at a time. */
internal object SightMining {
    internal const val EMPTY_BRANCH = "empty_branch"
    private const val BRANCH_LENGTH = 16
    private const val MAX_MISSES = 3
    private val rock = setOf("stone", "deepslate", "tuff", "granite", "andesite", "diorite", "calcite", "netherrack")

    internal fun depth(names: List<String>, dimension: RequiredDimension): Int? {
        val targets = names.map { it.removePrefix("minecraft:") }
        if (targets.isEmpty()) return null
        return AcquisitionRegistry.MINE_SOURCES.values.firstOrNull { source ->
            (source.dimension ?: RequiredDimension.OVERWORLD) == dimension && targets.all { it in source.blocks }
        }?.preferredY
    }

    internal data class Step(val pos: BlockPos, val dig: Boolean)

    internal class Targets(
        private val recentFailures: (BlockPos) -> Int,
        private val rememberFailure: (BlockPos) -> Unit
    ) {
        private val attempted = mutableSetOf<BlockPos>()
        private var misses = 0
        var reason: String? = null
            private set

        // goNearOutcome records failed and timed-out paths itself. A short arrival or a failed
        // attack needs the same cooldown, even when the pathfinder reported success.
        fun missedDig(pos: BlockPos) {
            rememberFailure(pos)
            missed("Could not reach and break the block. Find a clear face from another side.")
        }

        fun missed(detail: String) {
            misses++
            reason = detail
        }

        // The survey is already sight-limited. Only check faces that could beat the best so far.
        fun <T> next(
            feet: BlockPos, survey: Map<BlockPos, T>, matches: (T) -> Boolean, blocker: (BlockPos) -> String?
        ): BlockPos? {
            if (misses >= MAX_MISSES) return null
            var nearest: BlockPos? = null
            var best = Double.POSITIVE_INFINITY
            val floor = feet.below()
            for ((pos, state) in survey) {
                if (pos.distChessboard(feet) > 24 || pos in attempted || !matches(state)) continue
                val distance = pos.distSqr(feet)
                if (distance >= best) continue
                val skip = when {
                    pos == floor -> "Step onto safe ground beside the block before mining it."
                    recentFailures(pos) > 0 -> "That face recently proved unreachable. Try a different vein or approach."
                    else -> blocker(pos)
                }
                if (skip != null) {
                    if (reason == null) reason = skip
                    continue
                }
                nearest = pos
                best = distance
            }
            if (nearest != null) {
                attempted += nearest
                reason = null
            }
            return nearest
        }
    }

    // A slab or soul sand can share the feet cell. Check the full footprint, including edges.
    internal fun supportsPlayer(pos: BlockPos, bounds: AABB): Boolean =
        pos.y < bounds.minY && (bounds.intersects(AABB(pos)) || bounds.intersects(AABB(pos.above())))

    internal fun cropBlocker(age: Int, maxAge: Int): String? =
        if (age == maxAge) null else "Wait for the crop to mature or find a fully grown plant."

    private fun cropBlocker(state: BlockState): String? = when (val block = state.block) {
        is CropBlock -> cropBlocker(block.getAge(state), block.maxAge)
        is NetherWartBlock -> cropBlocker(state.getValue(NetherWartBlock.AGE), NetherWartBlock.MAX_AGE)
        is CocoaBlock -> cropBlocker(state.getValue(CocoaBlock.AGE), CocoaBlock.MAX_AGE)
        is SweetBerryBushBlock -> cropBlocker(state.getValue(SweetBerryBushBlock.AGE), SweetBerryBushBlock.MAX_AGE)
        is PitcherCropBlock -> cropBlocker(state.getValue(PitcherCropBlock.AGE), PitcherCropBlock.MAX_AGE)
        is StemBlock -> cropBlocker(state.getValue(StemBlock.AGE), StemBlock.MAX_AGE)
        else -> null
    }

    private enum class Dig { BROKEN, MISSED, STOP }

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
            explored == BRANCH_LENGTH -> ToolResult.failed("$progress $reason", EMPTY_BRANCH)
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
            client.currentScreen() == null &&
            player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty
        fun withinLeash(pos: BlockPos) = !Navigation.beyondLeash(origin, pos, agent.navigation.maxTravelBlocks)
        fun safe() = current() && agent.config.behavior.baritoneAllowBreak && settings.allowBreak.value &&
            !player.isUsingItem && !player.isPassenger && player.onGround() && !player.isInLava &&
            !player.isOnFire && !player.isInWater && !agent.modeRunner.isRunning &&
            player.health >= 10f && player.foodData.foodLevel >= 8 && player.inventory.freeSlot >= 0 &&
            withinLeash(player.blockPosition())
        fun ready() = safe() && !agent.navigation.isPathing && !client.options.keyAttack.isDown && !hasCloseHostile(agent)

        fun visibleRock(pos: BlockPos): Boolean {
            if (!agent.worldReader.canSee(pos)) return false
            val id = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).block)
            return id.namespace == "minecraft" && id.path in rock
        }

        // Adjacent fluid and falling blocks veto a dig. They never supply targets or headings.
        fun digBlocker(pos: BlockPos, target: Boolean): String? {
            if (!withinLeash(pos) || !agent.worldReader.canSee(pos))
                return "Move closer to a clearly exposed face."
            if (supportsPlayer(pos, player.boundingBox))
                return "Step onto safe ground beside the block before mining it."
            val state = world.getBlockState(pos)
            val block = state.block
            val id = BuiltInRegistries.BLOCK.getKey(block)
            val matches = if (target) id in ids else id.namespace == "minecraft" && id.path in rock
            if (!matches || state.isAir) return "The face changed. Look for another exposed block."
            cropBlocker(state)?.let { return it }
            if (state.getDestroySpeed(world, pos) < 0f) return "This block is unbreakable. Choose another resource."
            if (!(target && breakPlaced) && agent.blockInteraction.isOwnBlock(pos))
                return "Leave your build intact and look for a natural source."
            if (!state.fluidState.isEmpty || state.hasBlockEntity() ||
                block in settings.blocksToDisallowBreaking.value || block in settings.blocksToAvoidBreaking.value)
                return "This block is protected or unsafe to break. Choose another source."
            if (block == Blocks.OBSIDIAN && (Direction.entries.any { world.getBlockState(pos.relative(it)).block == Blocks.NETHER_PORTAL } ||
                    PortalProtection.isIntactPortalFrame(pos, { world.getBlockState(it).block == Blocks.OBSIDIAN }, world::isEmptyBlock)))
                return "Leave portal frames intact. Find other obsidian."
            if (world.getBlockState(pos.above()).block is FallingBlock ||
                Direction.entries.any { d ->
                    val neighbor = pos.relative(d)
                    !world.hasChunkAt(neighbor) || !world.getFluidState(neighbor).isEmpty || Hazards.isBurnHazard(world, neighbor)
                }) return "Unsafe to dig here. Find another exposed face away from fluids and falling blocks."
            return null
        }

        fun mayDig(pos: BlockPos, target: Boolean) =
            safe() && !agent.navigation.isPathing && digBlocker(pos, target) == null

        suspend fun dig(pos: BlockPos, target: Boolean): Dig {
            val lock = agent.inventoryOps.autoEquipLock
            if (!lock.tryLock()) return Dig.STOP
            try {
                var failure = Dig.STOP
                val state = onMainThread {
                    if (!ready()) return@onMainThread null
                    if (!agent.navigation.isWithinReach(pos, 3.5) || digBlocker(pos, target) != null) {
                        failure = Dig.MISSED
                        return@onMainThread null
                    }
                    val block = world.getBlockState(pos)
                    val tool = player.inventory.nonEmptyStacks().filter { (slot, stack) ->
                        slot in 0..35 && stack.getDestroySpeed(block) > 1f &&
                            (!block.requiresCorrectToolForDrops() || stack.isCorrectToolForDrops(block))
                    }.maxByOrNull { it.value.getDestroySpeed(block) }
                    if (tool != null && !agent.inventoryOps.selectIfReady(tool.value.itemId) { mayDig(pos, target) })
                        return@onMainThread null
                    block
                } ?: return failure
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
                    if (!started) return Dig.STOP
                    if (!awaitUntil(1_000L, 50L) { onMainThread { hold.acquired || !hold.running() } }) return Dig.MISSED
                    awaitUntil(20_000L, 50L) { onMainThread { !hold.running() } }
                    return onMainThread {
                        val broken = current() && hold.acquired && world.getBlockState(pos).isAir
                        if (broken) agent.blockInteraction.forgetPlaced(pos)
                        if (broken) Dig.BROKEN else Dig.MISSED
                    }
                } finally {
                    cleanup { onMainThread { hold.release() } }
                }
            } finally {
                lock.unlock()
            }
        }

        suspend fun stopped(reason: String = "Reassess safety, inventory room and the route to a visible face."): ToolResult = onMainThread {
            if (!current()) return@onMainThread ToolResult.cancelled("Mining interrupted.")
            val collected = gained()
            MiningOutcome.interrupted(label, collected, "$collected collected", reason)
        }
        var explored = 0
        var broken = 0
        val targets = Targets(agent.navigation::recentFailCount) { agent.navigation.recordTargetResult(it, PathResult.FAILED) }
        var reason = "Try another exposed face or start a parallel branch a few blocks away."
        var stepsLeft = 64 + BRANCH_LENGTH * 3
        while (broken < count && broken < 64 && stepsLeft-- > 0) {
            if (!onMainThread { ready() }) return stopped()
            val target = onMainThread {
                if (!current()) return@onMainThread null
                val feet = player.blockPosition()
                targets.next(feet, agent.worldReader.visibleBlocks(), { BuiltInRegistries.BLOCK.getKey(it.block) in ids }) { pos ->
                    if (agent.navigation.recentBlockHazardAbort(pos, feet) != null)
                        "A recent hazard blocked this approach. Move away and choose a different route."
                    else digBlocker(pos, true)
                }
            }
            if (target != null) {
                if (!agent.navigation.isWithinReach(target, 3.5)) {
                    val nav = agent.navigation.goNearOutcome(target, 2, 8_000L)
                    if (nav.result == PathResult.CANCELLED) {
                        if (nav.cause?.kind == StopKind.HAZARD)
                            agent.navigation.recordBlockHazardAbort(target, player.blockPosition(), nav.cause)
                        return MiningOutcome.interrupted(label, onMainThread { gained() }, "$broken blocks mined",
                            nav.cause?.takeIf { it.kind == StopKind.HAZARD }?.detail)
                    }
                    if (nav.result != PathResult.SUCCESS) {
                        val detail = agent.navigation.describeFailure(nav.result, label, nav.cause)
                        if (nav.result != PathResult.FAILED && nav.result != PathResult.TIMEOUT) return stopped(detail)
                        targets.missed(detail)
                        continue
                    }
                }
                when (dig(target, true)) {
                    Dig.STOP -> return stopped()
                    Dig.MISSED -> {
                        if (!onMainThread { ready() }) return stopped()
                        targets.missedDig(target)
                        continue
                    }
                    Dig.BROKEN -> broken++
                }
                // Wait for a fresh observation, otherwise the per-tick survey still shows the old wall.
                val tick = player.tickCount
                awaitUntil(300L, 50L) { onMainThread { !current() || player.tickCount != tick } }
                if (onMainThread { gained() >= count }) break
                continue
            }
            if (targets.reason != null || broken > 0 || explored >= BRANCH_LENGTH) break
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
            if (agent.navigation.recentFailCount(step.pos) > 0 ||
                agent.navigation.recentBlockHazardAbort(step.pos, player.blockPosition()) != null)
                return stopped("This tunnel recently stalled here. Start a different branch.")
            if (step.dig) {
                val result = dig(step.pos, false)
                if (result == Dig.MISSED && onMainThread { ready() }) targets.missedDig(step.pos)
                if (result != Dig.BROKEN) return stopped("Cannot dig ahead safely. Try another branch.")
            } else {
                val move = agent.navigation.goToOutcome(step.pos, 3_000L)
                if (move.result == PathResult.CANCELLED) {
                    if (move.cause?.kind == StopKind.HAZARD)
                        agent.navigation.recordBlockHazardAbort(step.pos, player.blockPosition(), move.cause)
                    return ToolResult.cancelled("Tunnel walk interrupted.")
                }
                if (player.blockPosition() != step.pos) {
                    if (move.result == PathResult.SUCCESS) agent.navigation.recordTargetResult(step.pos, PathResult.FAILED)
                    return stopped("Could not advance safely. Try a different branch.")
                }
                explored++
            }
        }

        if (!onMainThread { current() }) return ToolResult.cancelled("Mining interrupted.")
        val pickup = if (broken > 0 && drops.isNotEmpty() && onMainThread { gained() < count && safe() })
            DropPickup.afterSettling(agent, 8.0, targets = drops, match = { current() && agent.worldReader.canSee(it) }).result else null
        val got = onMainThread { gained() }
        MiningOutcome.pickupStop(label, got, "$got collected", pickup)?.let { return it }
        if (got < count && targets.reason != null)
            return MiningOutcome.interrupted(label, got, "$got collected", targets.reason)
        return report(label, count, got, explored, reason)
    }
}
