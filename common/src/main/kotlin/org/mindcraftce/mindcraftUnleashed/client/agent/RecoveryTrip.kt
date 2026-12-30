package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ContainerMemory
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.DropPickup
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.RecoveryPolicy
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskRoutine
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import kotlin.math.abs

/** Hold the risk assessment from spawn even when the last few steps look flat. */
internal data class ReturnRisk(val combat: Boolean, val digging: Boolean, val avoid: Boolean) {
    companion object {
        fun assess(death: DeathRecord, spawn: WorldPos, key: String, night: Boolean): ReturnRisk {
            val cause = "$key ${death.cause}".lowercase()
            val depth = spawn.y - death.y
            val avoid = listOf("lava", "infire", "onfire", "outofworld", "fell out of", "burned", "drown",
                "explosion", "blew up", "fell into the void").any { it in cause }
            val trapped = "inwall" in cause || "suffocat" in cause || "cramming" in cause
            return ReturnRisk(death.killedByMob || night || death.killer != null || depth >= 24,
                trapped || abs(depth) >= 12, avoid)
        }

        fun withinWindow(distance: Double, now: Long, deadline: Long, departing: Boolean): Boolean =
            if (departing) timeLeft(distance, now, deadline) else now < deadline

        fun timeLeft(distance: Double, now: Long, deadline: Long): Boolean =
            deadline - now >= RecoveryPolicy.PICKUP_MARGIN_MS + (distance / RecoveryPolicy.TRAVEL_BLOCKS_PER_S * 1000).toLong()

        fun recovered(lost: Map<String, Int>, before: Map<String, Int>, after: Map<String, Int>) =
            lost.mapValues { (id, count) ->
                (after.getOrDefault(id, 0) - before.getOrDefault(id, 0)).coerceIn(0, count)
            }.filterValues { it > 0 }

        fun usableCache(entry: ContainerMemory.Entry, here: WorldPos): Boolean =
            entry.ownership == ContainerOwnership.OWN && entry.dimension == here.dimension &&
                entry.pos.distSqr(BlockPos(here.x, here.y, here.z)) <= 16.0
    }
}

/** A short private survival route. Only the normal task tools may act. */
internal class RecoveryTrip(
    private val agent: Agent, private val goal: Goal, private val death: DeathRecord,
    private val deadline: Long, private val risk: ReturnRisk
) {
    private val player = requireNotNull(agent.client.player)
    private val world = requireNotNull(agent.client.level)
    private val generation = agent.brain.currentGeneration()
    val site = BlockPos(death.x, death.y, death.z)
    private val lost = death.itemsLost
    private var preparations = 0
    private var previous: Call? = null
    private var beforePickup: Map<String, Int>? = null
    private var sweeps = 0
    private var lastPickup: Map<String, Int>? = null
    private var leftSpawn = false
    @Volatile var status = "Checking the route and available equipment."
        private set

    private fun distance() = death.distanceTo(player.blockX, player.blockY, player.blockZ)
    private fun night() = !RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()) || world.isThundering

    private fun unsafe(): String? = when {
        !agent.privateAssists() || agent.brain.currentGeneration() != generation ||
            agent.client.level !== world || agent.client.player !== player || !player.isAlive ||
            agent.goalManager.getActiveGoal() !== goal || agent.llmPaused || agent.taskLoop.stopRequested ||
            agent.currentDimension() != death.dimension -> "Recovery context changed."
        risk.avoid -> "The death site may still be lethal. Stay clear and replace the gear."
        player.health < 14 || player.foodData.foodLevel < 8 || player.isInLava || player.isOnFire ||
            player.isInWater || player.isInWall || agent.modeRunner.isRunning ||
            ShelterTool.nearestHostile(agent, 10.0) != null -> "Get clear of danger and restore health and food first."
        !leftSpawn && !ReturnRisk.timeLeft(distance(), System.currentTimeMillis(), deadline) ->
            "Too little time for a safe trip. Replace missing gear."
        System.currentTimeMillis() >= deadline -> "Recovery window ended. Reassess before any further travel."
        else -> null
    }

    private fun cache(): ContainerMemory.Entry? {
        val here = agent.currentWorldPos() ?: return null
        return agent.containerMemory.snapshot().asSequence().filter {
            ReturnRisk.usableCache(it, here) && agent.worldReader.inSight(it.pos)
        }.minByOrNull { it.pos.distSqr(player.blockPosition()) }
    }

    private fun kit(cache: ContainerMemory.Entry?): RoutineStep? {
        val bag = mutableMapOf<String, Int>()
        val worn = mutableSetOf<String>()
        for ((slot, stack) in player.inventory.nonEmptyStacks()) {
            val id = stack.itemId
            if (id.namespace != "minecraft" || (stack.isDamageableItem && stack.maxDamage - stack.damageValue < 2)) continue
            if (slot in 0..35) bag[id.path] = bag.getOrDefault(id.path, 0) + stack.count
            if (slot in 36..39) worn += id.path
        }
        val hand = player.mainHandItem
        val offhand = player.offhandItem
        val state = RecoveryKit.State(bag,
            hand.itemId.path.takeIf { hand.itemId.namespace == "minecraft" &&
                (!hand.isDamageableItem || hand.maxDamage - hand.damageValue >= 2) } ?: "air",
            offhand.itemId.path.takeIf { offhand.itemId.namespace == "minecraft" &&
                (!offhand.isDamageableItem || offhand.maxDamage - offhand.damageValue >= 2) } ?: "air", worn,
            player.armorValue, cache?.counts.orEmpty().filterKeys { it.namespace == "minecraft" }.mapKeys { it.key.path })
        val plan = RecoveryKit.next(state, risk.combat || night(), risk.digging)
        if (plan is Call && plan.name == "craft") {
            val table = agent.worldReader.findNearestBlock(Identifier.parse("crafting_table"), 16)
            if (table != null && (table.distSqr(player.blockPosition()) > 16.0 || !agent.worldReader.inSight(table)))
                return RoutineStep.Blocked("Move to a safe visible crafting table before preparing gear.")
            if (table == null && !bag.containsKey("crafting_table"))
                return RoutineStep.Blocked("Prepare a crafting table locally before making recovery equipment.")
        }
        if (plan !is Call || plan.name != "container") return plan
        val pos = cache?.pos ?: return RoutineStep.Blocked("No owned supplies in reach.")
        return Call("container", plan.args + coords(pos))
    }

    // A replacement worker may retry the coordinates after a failed preparation.
    fun travelRefusal(target: BlockPos): String? {
        if (agent.client.level !== world || goal !== agent.goalManager.getActiveGoal() ||
            target.distSqr(site) > 16.0 || System.currentTimeMillis() >= deadline) return null
        unsafe()?.let { return it }
        return if (kit(null) != null) "Equip the recovery kit before returning to the death site." else null
    }

    // Run after the action lock and safety wait. Preserve the regular task pipeline,
    // including dashboard intervention, inventory deltas and cancellation.
    fun guard(delegate: Tool): Tool = object : Tool by delegate {
        override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
            val reason = onMainThread {
                if (agent.deathWatcher.activeTrip() !== this@RecoveryTrip) "Recovery was replaced."
                else beforeAction(delegate.name, args)
            }
            if (reason != null) return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
            if (delegate.name != "collect") return delegate.perform(agent, args)
            return DropPickup.sweep(agent, 8.0, match = ::wantedDrop).result
        }
    }

    private fun coords(pos: BlockPos) = mapOf("x" to pos.x, "y" to pos.y, "z" to pos.z)

    // Check again when a dashboard approval or a safety action delayed execution.
    internal fun beforeAction(action: String, args: Map<String, Any?>): String? {
        unsafe()?.let { return it }
        if (agent.client.currentScreen() != null || player.containerMenu !== player.inventoryMenu ||
            !player.inventoryMenu.carried.isEmpty || player.isUsingItem || player.inventory.freeSlot < 0)
            return "Check inventory space and close menus before recovery."
        val expected = previous ?: return "No recovery action pending."
        if (action != expected.name || args != expected.args) return "Recovery action changed. Reassess."
        if (!ReturnRisk.withinWindow(distance(), System.currentTimeMillis(), deadline, action == "goToBlock"))
            return "Too little time left to begin the trip."
        if (action == "goToBlock" || action == "collect") {
            if (action == "collect" && distance() > 9.0) return "Moved away from the drops."
            if (kit(null) != null) return "Check equipment before approaching the drops."
        } else if (kit(cache()) != expected) return "Equipment or supplies changed."
        return null
    }

    fun tick() {
        if (!leftSpawn || agent.actionManager.currentAction !in setOf("goToBlock", "collect")) return
        if (beforePickup == null && distance() <= 10.0) beforePickup = InventorySnapshot.takeByPath(player)
        val reason = unsafe() ?: if (!risk.combat && night() && kit(null) != null)
            "Conditions changed. Equip protection before continuing." else return
        status = reason
        agent.actionManager.interrupt()
    }

    private fun wantedDrop(item: ItemEntity) = !item.isRemoved && item.distanceToSqr(player) <= 64 &&
        item.blockPosition().distSqr(site) <= 64 && player.hasLineOfSight(item) &&
        agent.worldReader.canSee(item) && item.item.itemId.path in lost &&
        !Hazards.isBurnHazard(world, item.blockPosition()) && !Hazards.isBurnHazard(world, item.blockPosition().below())

    private fun visibleDrops(): Boolean = world.entitiesForRendering().filterIsInstance<ItemEntity>().any(::wantedDrop)

    private fun next(): RoutineStep {
        unsafe()?.let { return RoutineStep.Blocked(it) }
        val near = distance() <= (if (sweeps > 0) 9.0 else 5.0)
        if (leftSpawn && !near) return RoutineStep.Blocked("Did not reach the drops. Do not retry the same route.")
        if (!leftSpawn) {
            val prep = kit(cache())
            if (prep != null) {
                if (prep == previous || ++preparations > 8)
                    return RoutineStep.Blocked("Recovery kit is incomplete. Prepare safely before returning.")
                return prep
            }
            leftSpawn = true
            if (!near) return Call("goToBlock", coords(site))
        }

        // Do not count the kit, mined blocks en route or items already kept on death as loot.
        val now = InventorySnapshot.takeByPath(player)
        if (beforePickup == null) beforePickup = now
        val gained = ReturnRisk.recovered(lost, requireNotNull(beforePickup), now)
        if (sweeps >= 2 || !visibleDrops() || lastPickup == now) {
            if (gained.isEmpty()) return RoutineStep.Blocked("No confirmed pickups at the site. Check live inventory before replacing gear.")
            val missing = lost.mapValues { (id, n) -> n - gained.getOrDefault(id, 0) }.filterValues { it > 0 }
            return RoutineStep.Done("Recovered ${DeathRecord.formatItems(gained)}. " +
                if (missing.isEmpty()) "All lost counts accounted for." else "Still unverified: ${DeathRecord.formatItems(missing)}.")
        }
        leftSpawn = true
        lastPickup = now
        sweeps++
        return Call("collect", mapOf("radius" to 8))
    }

    fun bind(directive: TaskDirective) = TaskRoutine(directive, goal.id, recheck = { action ->
        onMainThread { beforeAction(action, previous?.args.orEmpty()) }
    }) {
        onMainThread {
            val step = next()
            previous = step as? Call
            status = when (step) {
                is Call -> when (step.name) {
                    "goToBlock" -> "Approaching the drop site."
                    "collect" -> "Checking the dropped items."
                    else -> "Preparing equipment before returning."
                }
                is RoutineStep.Done -> step.summary
                is RoutineStep.Blocked -> step.reason
                else -> "Reassess the route."
            }
            step
        }
    }
}
