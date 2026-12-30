package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

object DropPickup {
    private const val SETTLE_MS = 600L
    private const val IDLE_MS = 4_000L
    private const val MAX_DROPS = 6
    private val offhandCandidates = setOf("stick", "feather", "flint", "bone")

    suspend fun collect(agent: Agent, radius: Double, center: Vec3? = null, match: (ItemEntity) -> Boolean = { true }): Int =
        afterSettling(agent, radius, center, match = match).picked

    internal suspend fun afterSettling(
        agent: Agent, radius: Double, center: Vec3? = null,
        targets: Set<Identifier> = emptySet(), match: (ItemEntity) -> Boolean = { true }
    ): Report {
        delay(SETTLE_MS)
        return sweep(agent, radius, center, targets = targets, match = match)
    }

    private data class Scan(
        val origin: Vec3,
        val before: Map<Identifier, Int>,
        val items: List<ItemEntity>,
        val firstSeen: BlockPos?,
        val dropIds: Set<Identifier>,
        val scanNote: String?
    )

    private data class Approach(val target: BlockPos, val id: Identifier, val count: Int)

    internal data class Report(val result: ToolResult, val picked: Int = 0)

    internal fun wanted(id: Identifier, targets: Set<Identifier>, discarded: Boolean): Boolean =
        if (targets.isEmpty()) !discarded else id in targets

    internal suspend fun sweep(
        agent: Agent, radius: Double, center: Vec3? = null,
        automatic: Boolean = false, targets: Set<Identifier> = emptySet(),
        observe: ((visible: Boolean) -> String?)? = null,
        pickupHint: (Map<Identifier, Int>) -> String = { "" },
        recoveryReady: (() -> Boolean)? = null,
        match: (ItemEntity) -> Boolean = { true }
    ): Report {
        val disconnected = Report(ToolResult.cancelled("Collection interrupted by player or world change.", ToolCodes.NOT_CONNECTED))
        val player = agent.client.player ?: return disconnected
        val world = agent.client.level ?: return disconnected
        fun connected() = agent.client.player === player && agent.client.level === world && player.isAlive
        val (origin, before, items, firstSeen, ids, note) = onMainThread {
            if (!connected()) return@onMainThread null
            val point = center ?: player.position()
            val visible = world.entitiesForRendering().filterIsInstance<ItemEntity>()
                .filter { !it.isRemoved && it.position().distanceToSqr(point) <= radius * radius }
                .filter { agent.worldReader.canSee(it) && match(it) }
            val nearby = visible
                .filter {
                    val id = it.item.itemId
                    wanted(id, targets, agent.pickups.recentDump(it.blockPosition(), idString(id)))
                }
                .sortedBy { it.distanceToSqr(player) }
            Scan(point, InventorySnapshot.take(player), nearby, nearby.firstOrNull()?.blockPosition(),
                nearby.mapTo(mutableSetOf()) { it.item.itemId }, observe?.invoke(visible.isNotEmpty()))
        } ?: return disconnected
        if (firstSeen == null) {
            val result = note?.let { ToolResult.failed(it, ToolCodes.NOT_FOUND) } ?: noDrops(radius.toInt(), agent.fairPlay)
            return Report(result)
        }
        val remaining = items.iterator()
        var picked = 0
        var attempted = 0
        var missed = 0
        var hazard: String? = null
        val limit = if (automatic) 1 else MAX_DROPS
        while (attempted < limit && missed < 2) {
            // Recheck the next candidate after every trip. Several stacks may share a failed route.
            val (target, id, count) = onMainThread {
                if (!connected()) return@onMainThread null
                if (automatic && (agent.isProcessing || agent.actionManager.isBusy || agent.navigation.isPathing))
                    return@onMainThread null
                while (remaining.hasNext()) {
                    val item = remaining.next()
                    if (item.isRemoved || item.position().distanceToSqr(origin) > radius * radius) continue
                    if (recoveryReady != null && !match(item)) continue
                    if (!agent.worldReader.canSee(item) || !agent.pickups.canApproach(item.blockPosition())) continue
                    if (!PickupRoutes.hasRoom(player, item.item)) continue
                    val id = item.item.itemId
                    return@onMainThread Approach(item.blockPosition(), id, agent.inventoryOps.countItem(id))
                }
                null
            } ?: break
            attempted++
            val nav = try {
                if (recoveryReady == null) agent.navigation.goToOutcome(target, IDLE_MS)
                else agent.navigation.finishApproach(target, timeoutMs = IDLE_MS, ready = recoveryReady)
            } catch (cancelled: CancellationException) {
                // A higher-priority mode can preempt auto-collection before navigation reports the stop.
                if (automatic) agent.client.execute { if (connected()) agent.pickups.missed(target) }
                throw cancelled
            }
            if (!connected()) return disconnected
            if (nav.result == PathResult.CANCELLED) {
                val cause = nav.cause
                if (cause?.kind != StopKind.HAZARD) return Report(ToolResult.cancelled("Collection interrupted."), picked)
                agent.navigation.recordBlockHazardAbort(target, player.blockPosition(), cause)
                hazard = cause.detail
                break
            }

            // Disappearance alone can mean despawn, merging, or another player getting the item.
            val waitMs = if (nav.result == PathResult.SUCCESS) 1_500L else 0L
            val gained = awaitUntil(waitMs, 100L) { onMainThread { !connected() || agent.inventoryOps.countItem(id) > count } }
            if (!connected()) return disconnected
            if (gained) {
                picked++
            } else {
                missed++
                onMainThread { if (connected()) agent.pickups.missed(target) }
            }
        }

        return onMainThread {
            if (!connected()) return@onMainThread disconnected
            val after = InventorySnapshot.take(player)
            // One walk can fill the last slot and exhaust the attempt budget. Recheck the
            // original, filtered pile now, including stacks the loop never reached.
            val noRoom = items.asSequence()
                .filter { !it.isRemoved && !it.item.isEmpty && it.position().distanceToSqr(origin) <= radius * radius }
                .filter { agent.worldReader.canSee(it) }
                .filterNot { PickupRoutes.hasRoom(player, it.item) }
                .map { it.item.itemId }.toSet()
            val spare = if (noRoom.isNotEmpty() && player.offhandItem.isEmpty) {
                after.keys.firstOrNull { idString(it) in offhandCandidates }
            } else null
            val diff = InventorySnapshot.diff(before, after)
            val nearest = if (agent.fairPlay) firstSeen else items.first().blockPosition()
            val result = outcome(diff, ids, nearest, attempted, noRoom, hazard, spare, pickupHint)
            Report(result, picked)
        }
    }

    internal fun noDrops(radius: Int, sightOnly: Boolean = false): ToolResult {
        if (sightOnly) return ToolResult.failed("No loose drops in sight. Move to a new vantage point before collecting again.", ToolCodes.NOT_FOUND)
        val advice = if (radius < 16) "Use collect() for a wider search if loose drops are visible."
            else "Gather fresh resources instead of repeating collect."
        return ToolResult.failed("No loose drops within $radius blocks. $advice", ToolCodes.NOT_FOUND)
    }

    internal fun outcome(
        diff: Map<Identifier, Int>, dropIds: Set<Identifier>, nearest: BlockPos, attempted: Int,
        noRoom: Set<Identifier>, hazard: String? = null, spare: Identifier? = null,
        pickupHint: (Map<Identifier, Int>) -> String = { "" }
    ): ToolResult {
        val gains = diff.filter { (id, count) -> id in dropIds && count > 0 }
        val collected = "Collected: ${InventorySnapshot.formatGains(gains)}"
        if (hazard != null) {
            if (gains.isNotEmpty()) return ToolResult.partial("$collected. Stopped for safety: $hazard", ToolCodes.BLOCKED)
            return ToolResult.blocked("Collection stopped for safety: $hazard", hazard, ToolCodes.BLOCKED)
        }
        if (noRoom.isNotEmpty()) {
            val left = noRoom.joinToString(limit = 6, transform = ::idString)
            val reason = "No inventory space for loose drops ($left)."
            val advice = if (spare == null) {
                "Stash excess supplies or wear spare armor in empty slots."
            } else {
                "Free one slot with equip(item=\"${spare.path}\", slot=\"offhand\")."
            }
            val message = "$reason $advice Check inventory before leaving."
            if (gains.isNotEmpty()) return ToolResult.partial("$collected. $message", ToolCodes.INCOMPLETE)
            return ToolResult.blocked(message, reason, ToolCodes.NO_PROGRESS)
        }
        if (gains.isNotEmpty()) return ToolResult.ok(collected + pickupHint(gains))
        val at = "(${nearest.x}, ${nearest.y}, ${nearest.z})"
        val reason = if (attempted > 0) {
            "Picked up nothing. Nearest observed drop at $at."
        } else {
            "No available pickup route. Nearest drop at $at may be inside a block, unsafe or recently unreachable."
        }
        val advice = " Move to new ground or gather fresh resources. Do not retry the same pile."
        return ToolResult.blocked(reason + advice, reason, ToolCodes.NO_PROGRESS)
    }
}
