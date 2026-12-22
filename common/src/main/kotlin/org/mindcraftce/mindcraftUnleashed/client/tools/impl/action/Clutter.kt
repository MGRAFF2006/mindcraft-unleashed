package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.inventory.ContainerInput
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.skills.FuelPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.playerHandlerSlot
import org.mindcraftce.mindcraftUnleashed.client.skills.yawToward
import org.mindcraftce.mindcraftUnleashed.core.agent.InventoryItemSummary
import org.mindcraftce.mindcraftUnleashed.core.agent.LoadoutPolicy

internal data class JunkStack(val slot: Int, val id: String, val count: Int)

internal data class ReserveMerge(val source: JunkStack, val destination: JunkStack, val expected: Bag)

internal data class Bag(val free: Int, val stacks: List<JunkStack>) {
    fun plan(target: Int): List<JunkStack> {
        if (free >= target) return emptyList()
        // The policy budgets items. Only an entire stack actually buys a slot.
        val items = stacks.map { InventoryItemSummary(it.id, it.count) }
        val budgets = LoadoutPolicy.computeDropJunkPlan(items, free, free + stacks.size)
        val result = mutableListOf<JunkStack>()
        for (budget in budgets) {
            var left = budget.count
            for (stack in stacks.filter { it.id == budget.itemId }.sortedBy { it.count }) {
                if (stack.count > left) break
                result += stack
                if (result.size + free >= target) return result
                left -= stack.count
            }
        }
        return result
    }

    // With no empty slots, shift-clicking a backpack stack can only top up a matching
    // hotbar stack. Only make the move if the remainder is already within the junk budget.
    fun reserveMerge(): ReserveMerge? {
        if (free != 0) return null
        for (source in stacks) {
            if (source.slot !in 9..35 || source.count !in 1..63) continue
            val destination = stacks.singleOrNull {
                it.slot in 0..8 && it.id == source.id && it.count in 1..63
            } ?: continue
            val remainder = source.count + destination.count - 64
            if (remainder <= 0) continue
            val expected = copy(stacks = stacks.map {
                when (it.slot) {
                    source.slot -> source.copy(count = remainder)
                    destination.slot -> destination.copy(count = 64)
                    else -> it
                }
            })
            if (expected.plan(1).singleOrNull()?.slot == source.slot)
                return ReserveMerge(source, destination, expected)
        }
        return null
    }

    fun plankHint(inventory: Map<String, Int>): String? {
        if (free != 0) return null
        for (stack in stacks) {
            val log = stack.id
            if (stack.count != 1 || log !in FuelPolicy.burnableLogs) continue
            val wood = log.removeSuffix("_log")
            val planks = "${wood}_planks"
            if (stacks.none { it.id == planks && it.count in 1..60 }) continue
            // Craft can choose any matching input, including named items omitted from this bag.
            if (inventory[log] != 1 || "stripped_$log" in inventory ||
                "${wood}_wood" in inventory || "stripped_${wood}_wood" in inventory) continue
            return """To free one slot, try craft(item="$planks",count=4) if you can spare your last $log."""
        }
        return null
    }

    private fun total(id: String) = stacks.filter { it.id == id }.sumOf { it.count }

    fun report(after: Bag, sent: List<JunkStack>): String {
        val lost = sent.groupBy { it.id }.mapNotNull { (id, slots) ->
            val count = minOf(total(id) - after.total(id), slots.sumOf { it.count })
            if (count > 0) "$id x$count" else null
        }
        val advice = "Avoid the pile. Stash in a chest or move to another safe spot before retrying."
        if (after.free <= free || lost.isEmpty())
            return "Error: no lasting space verified (${after.free} slots free). $advice"
        return "Cleared clutter: ${lost.joinToString()}, ${after.free} slots free. Avoid walking back through the pile."
    }
}

private fun LocalPlayer.bag(): Bag {
    var free = 0
    val stacks = mutableListOf<JunkStack>()
    for (index in 0..35) {
        val stack = inventory.getItem(index)
        if (stack.isEmpty) free++
        else if (stack.isStackable && stack.itemId.namespace == "minecraft" && stack.componentsPatch.isEmpty)
            stacks += JunkStack(index, stack.itemId.path, stack.count)
    }
    return Bag(free, stacks)
}

// A pickup filter cannot prevent vanilla collecting the pile on the walk back out.
// Leave a separate, supported exit and prefer a side pocket over a through route.
internal fun tossDirection(
    origin: BlockPos,
    ahead: Direction,
    air: (BlockPos) -> Boolean,
    walkable: (BlockPos) -> Boolean
): Direction? {
    val directions = listOf(ahead.opposite, ahead.clockWise, ahead.counterClockWise, ahead)
    fun clear(p: BlockPos) = air(p) && air(p.above())
    fun open(p: BlockPos) = clear(p) && walkable(p)
    fun hasExit(toss: Direction): Boolean {
        // Only explore the side away from the pile. A short alcove is not an exit.
        val seen = mutableSetOf(origin)
        val pending = ArrayDeque<BlockPos>()
        pending.add(origin)
        while (pending.isNotEmpty()) {
            val p = pending.removeFirst()
            for (dir in directions) {
                val next = p.relative(dir)
                val forward = (next.x - origin.x) * toss.stepX + (next.z - origin.z) * toss.stepZ
                if (forward > 0 || !seen.add(next) || !open(next)) continue
                if (next.distSqr(origin) >= 16.0) return true
                pending.add(next)
            }
        }
        return false
    }
    return directions.filter { dir ->
        (1..3).all { clear(origin.relative(dir, it)) } && hasExit(dir)
    }.minByOrNull { dir ->
        val end = origin.relative(dir, 3)
        directions.count { it != dir.opposite && open(end.relative(it)) }
    }
}

internal suspend fun clearClutter(agent: Agent, target: Int): String {
    val client = agent.client
    val interrupted = "Error: cleanup interrupted. Check inventory before retrying."
    val player = client.player ?: return interrupted
    val world = client.level ?: return interrupted
    val context = currentCoroutineContext()
    fun connected() = client.player === player && client.level === world && player.isAlive
    fun ready() = connected() && player.containerMenu === player.inventoryMenu &&
        player.inventoryMenu.carried.isEmpty && client.gameMode != null && !player.isSpectator

    suspend fun refuse(reason: String) = onMainThread {
        val hint = if (ready() && agent.activeSurvivalHelper())
            player.bag().plankHint(InventorySnapshot.furnaceInventory(player)) else null
        if (hint == null) "Error: $reason" else "Error: $hint ${reason.replaceFirstChar { it.uppercase() }}"
    }

    val before = onMainThread { if (ready()) player.bag() else null } ?: return interrupted
    if (before.free >= target) return "Already have ${before.free} free slots."
    val direct = before.plan(target)
    val merge = if (direct.isEmpty() && onMainThread { agent.activeSurvivalHelper() }) before.reserveMerge() else null
    if (direct.isEmpty() && merge == null) return refuse("no safe whole stacks to drop. Stash supplies in a chest.")

    // Toss down an open lane, preferably behind us. A wall bounces the pile back into pickup range.
    fun lane(origin: BlockPos, dir: Direction) = (1..3).all {
        val feet = origin.relative(dir, it)
        world.isEmptyBlock(feet) && world.isEmptyBlock(feet.above())
    }
    fun choose(origin: BlockPos, ahead: Direction, helper: Boolean): Direction? {
        if (helper) return tossDirection(origin, ahead, world::isEmptyBlock) {
            PickupRoutes.hasStandingRoom(world, it) && world.getFluidState(it.below()).isEmpty
        }
        return listOf(ahead.opposite, ahead.clockWise, ahead.counterClockWise, ahead)
            .firstOrNull { lane(origin, it) }
    }
    data class Aim(val origin: BlockPos, val ahead: Direction, val dir: Direction, val helper: Boolean,
                   val yaw: Float, val pitch: Float) {
        val facing = yawToward(dir.stepX.toDouble(), dir.stepZ.toDouble())
        fun unchanged() = player.yRot == facing && player.xRot == 0f
    }
    val aim = onMainThread {
        if (!ready()) return@onMainThread null
        val origin = player.blockPosition()
        if (agent.pickups.recentDump(origin)) return@onMainThread null
        val ahead = player.direction
        val helper = agent.activeSurvivalHelper()
        val dir = choose(origin, ahead, helper) ?: return@onMainThread null
        Aim(origin, ahead, dir, helper, player.yRot, player.xRot)
    } ?: return refuse("stash or relocate to a fresh spot with three clear blocks to toss and a separate exit.")

    val sent = mutableListOf<JunkStack>()
    val tick = try {
        val turned = onMainThread {
            context.ensureActive()
            if (!ready() || player.yRot != aim.yaw || player.xRot != aim.pitch) return@onMainThread null
            player.yRot = aim.facing
            player.xRot = 0f
            player.tickCount
        } ?: return interrupted
        // Give normal movement packets a chance to send the new look before the inventory clicks.
        awaitUntil(750, 50) { onMainThread { !connected() || player.tickCount >= turned + 2 } }
        fun canToss(expected: Bag) = ready() && aim.unchanged() && player.tickCount >= turned + 2 &&
            player.blockPosition() == aim.origin && agent.activeSurvivalHelper() == aim.helper &&
            choose(aim.origin, aim.ahead, aim.helper) == aim.dir && player.bag() == expected
        if (merge != null) {
            val moved = onMainThread {
                context.ensureActive()
                if (!aim.helper || !canToss(before) || client.currentScreen() != null ||
                    player.inventory.getItem(merge.source.slot).maxStackSize != 64 ||
                    player.inventory.getItem(merge.destination.slot).maxStackSize != 64) return@onMainThread null
                client.gameMode!!.handleContainerInput(player.inventoryMenu.containerId,
                    playerHandlerSlot(merge.source.slot), 0, ContainerInput.QUICK_MOVE, player)
                player.tickCount
            } ?: return interrupted
            if (!awaitUntil(750, 50) { onMainThread { !connected() || player.tickCount >= moved + 2 } })
                return interrupted
        }
        onMainThread {
            if (!canToss(merge?.expected ?: before) || (merge != null && client.currentScreen() != null))
                return@onMainThread null
            val plan = if (merge == null) direct else player.bag().plan(1)
            for (stack in plan) {
                context.ensureActive()
                if (!ready() || stack !in player.bag().stacks) break
                client.gameMode!!.handleContainerInput(
                    player.inventoryMenu.containerId, playerHandlerSlot(stack.slot), 1, ContainerInput.THROW, player
                )
                if (!player.inventory.getItem(stack.slot).isEmpty) break
                sent += stack
                agent.pickups.discarded(aim.origin, stack.id, aim.helper)
            }
            player.tickCount
        }
    } finally {
        cleanup {
            onMainThread {
                if (connected() && aim.unchanged()) {
                    player.yRot = aim.yaw
                    player.xRot = aim.pitch
                }
            }
        }
    } ?: return interrupted
    if (sent.isEmpty()) return interrupted
    // Vanilla player throws cannot be picked up for 40 ticks. Include that window in verification.
    awaitUntil(3500, 100) { onMainThread { !connected() || player.tickCount >= tick + 45 } }
    return onMainThread {
        if (connected() && player.tickCount >= tick + 45) before.report(player.bag(), sent) else interrupted
    }
}
