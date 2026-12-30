package org.mindcraftce.mindcraftUnleashed.client.agent

import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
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
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.GoToBlockTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ContainerTool
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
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
                "went up in flames", "fell into the void").any { it in cause }
            val trapped = "inwall" in cause || "suffocat" in cause || "cramming" in cause
            val blast = "explosion" in cause || "blew up" in cause
            return ReturnRisk(blast || death.killedByMob || night || death.killer != null || depth >= 24,
                trapped || abs(depth) >= 12, avoid)
        }

        fun withinWindow(distance: Double, now: Long, deadline: Long, departing: Boolean): Boolean =
            if (departing) timeLeft(distance, now, deadline) else now < deadline

        fun timeLeft(distance: Double, now: Long, deadline: Long): Boolean =
            deadline - now >= RecoveryPolicy.PICKUP_MARGIN_MS + (distance / RecoveryPolicy.TRAVEL_BLOCKS_PER_S * 1000).toLong()

        fun usableCache(entry: ContainerMemory.Entry, here: WorldPos, confirmed: Boolean): Boolean =
            confirmed && entry.ownership == ContainerOwnership.OWN && entry.dimension == here.dimension &&
                entry.pos.distSqr(BlockPos(here.x, here.y, here.z)) <= 16.0
    }
}

/** A path may itself produce cobblestone or ore. Only credit gains after seeing a matching
 * drop, capped at both the observed stack counts and the number originally lost. */
internal class RecoveryReceipts(private val lost: Map<String, Int>) {
    private val seen = mutableSetOf<Int>()
    private val initial = mutableMapOf<String, Int>()
    private val amounts = mutableMapOf<String, Int>()

    fun observe(entity: Int, id: String, count: Int, held: Int) {
        if (id !in lost || !seen.add(entity)) return
        initial.putIfAbsent(id, held)
        amounts[id] = amounts.getOrDefault(id, 0) + count
    }

    fun gains(now: Map<String, Int>) = initial.mapValues { (id, before) ->
        (now.getOrDefault(id, 0) - before).coerceIn(0, minOf(lost.getValue(id), amounts.getValue(id)))
    }.filterValues { it > 0 }
}

/** Travel restrictions expire with their assignment. A recent interruption can
 * still identify a fatal return trip when the worker has already handed back. */
internal class RecoveryWindow(private val generation: Int, private val deadline: Long) {
    @Volatile private var closed = false
    @Volatile private var interruptedAt: Long? = null

    fun retire(now: Long, interrupted: Boolean) {
        if (closed) return
        if (interrupted && interruptedAt == null) interruptedAt = now
        closed = true
    }

    fun recentlyInterrupted(now: Long) = interruptedAt?.let { now - it in 0..30_000L && now < deadline } == true
    fun current(activeGeneration: Int, now: Long) = !closed && generation == activeGeneration && now < deadline
}

internal object RecoveryScroll {
    @Volatile var token = Any()
        private set
    @JvmStatic fun changed() { token = Any() }
}

/** A short private survival route. Only the normal task tools may act. */
internal class RecoveryTrip(
    private val agent: Agent, private val goal: Goal, private val death: DeathRecord,
    private val deadline: Long, private val risk: ReturnRisk
) {
    private val scroll = RecoveryScroll.token
    private val player = requireNotNull(agent.client.player)
    private val world = requireNotNull(agent.client.level)
    private val generation = agent.brain.currentGeneration()
    val site = BlockPos(death.x, death.y, death.z)
    private val lost = death.itemsLost
    private var preparations = 0
    private var previous: Call? = null
    private val receipts = RecoveryReceipts(lost)
    private var sweeps = 0
    private var lastPickup: Map<String, Int>? = null
    @Volatile private var leftSpawn = false
    val window = RecoveryWindow(generation, deadline)
    fun stillRelevant() = window.current(agent.brain.currentGeneration(), System.currentTimeMillis()) &&
        agent.goalManager.getActiveGoal() === goal && agent.client.level === world && agent.client.player === player

    @Volatile var status = "Checking the route and available equipment."
        private set

    private fun distance() = death.distanceTo(player.blockX, player.blockY, player.blockZ)
    private fun night() = !RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()) || world.isThundering

    private fun unsafe(): String? = when {
        scroll !== RecoveryScroll.token -> "Manual hotbar change during recovery."
        !agent.privateAssists() || agent.brain.currentGeneration() != generation ||
            agent.client.level !== world || agent.client.player !== player || !player.isAlive ||
            agent.goalManager.getActiveGoal() !== goal || agent.llmPaused || agent.taskLoop.stopRequested ||
            agent.currentDimension() != death.dimension -> "Recovery context changed."
        risk.avoid -> "The death site may still be lethal. Stay clear and replace the gear."
        player.health < 14 || player.foodData.foodLevel < 8 || player.isInLava || player.isOnFire ||
            player.isUnderWater || player.isInWall ||
            ShelterTool.nearestHostile(agent, 10.0) != null -> "Get clear of danger and restore health and food first."
        !leftSpawn && !ReturnRisk.timeLeft(distance(), System.currentTimeMillis(), deadline) ->
            "Too little time for a safe trip. Replace missing gear."
        System.currentTimeMillis() >= deadline -> "Recovery window ended. Reassess before any further travel."
        else -> null
    }

    private fun cache(): ContainerMemory.Entry? {
        val here = agent.currentWorldPos() ?: return null
        if (agent.assists.paused(SurvivalAssists.Feature.BANK)) return null
        return agent.containerMemory.snapshot().asSequence().filter { entry ->
            val p = entry.pos
            if (p.distSqr(player.blockPosition()) > 16.0 || entry.dimension != here.dimension) return@filter false
            val record = agent.memoryBank.world.containerAt(WorldPos(p.x, p.y, p.z, here.dimension)) ?: return@filter false
            ReturnRisk.usableCache(entry, here, agent.expeditionBank.confirmedChest(agent, record)) &&
                agent.worldReader.inSight(p)
        }.sortedBy { it.pos.distSqr(player.blockPosition()) }
            .firstOrNull { entry -> entry.counts.isNotEmpty() && kit(entry) is Call }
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
        if (plan !is Call || plan.name != "container") return plan
        val pos = cache?.pos ?: return RoutineStep.Blocked("No owned supplies in reach.")
        return Call("container", plan.args + coords(pos))
    }

    // A replacement worker may retry the coordinates after a failed preparation.
    fun travelRefusal(target: BlockPos): String? {
        if (!stillRelevant() || target.distSqr(site) > 16.0 || distance() <= 4.0) return null
        unsafe()?.let { return it }
        return if (kit(null) != null) "Equip the recovery kit before returning to the death site." else null
    }

    // Run after the action lock and safety wait. Preserve the regular task pipeline,
    // including dashboard intervention, inventory deltas and cancellation.
    private fun guard(delegate: Tool): Tool = object : Tool by delegate {
        override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
            val reason = onMainThread {
                if (agent.deathWatcher.activeTrip() !== this@RecoveryTrip) "Recovery was replaced."
                else beforeAction(delegate.name, args)
            }
            if (reason != null) return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
            if (delegate.name == "equip") return RecoveryEquip.equip(agent, args) {
                agent.deathWatcher.activeTrip() === this@RecoveryTrip && beforeAction(delegate.name, args) == null
            }
            if (delegate.name == "container") {
                val pos = BlockPos(args["x"] as Int, args["y"] as Int, args["z"] as Int)
                val item = Identifier.parse(args["item"] as String)
                return ContainerTool.recoveryWithdrawal(agent, pos, item, args["count"] as Int) {
                    agent.deathWatcher.activeTrip() === this@RecoveryTrip && unsafe() == null && cache()?.pos == pos
                }
            }
            val context = currentCoroutineContext()
            fun ready() = context.isActive && agent.deathWatcher.activeTrip() === this@RecoveryTrip &&
                beforeAction(delegate.name, args) == null && !physicalInput()
            // Never use the fallback walker. It writes movement keys and releases them on exit.
            return when (delegate.name) {
                "goToBlock" -> GoToBlockTool.approach(agent, args, ::ready)
                "collect" -> DropPickup.sweep(agent, 8.0, recoveryReady = ::ready, match = ::wantedDrop).result
                else -> ToolResult.cancelled("Unexpected recovery action.")
            }
        }
    }

    private fun coords(pos: BlockPos) = mapOf("x" to pos.x, "y" to pos.y, "z" to pos.z)

    // Check again when a dashboard approval or a safety action delayed execution.
    internal fun beforeAction(action: String, args: Map<String, Any?>): String? {
        unsafe()?.let { return it }
        if (RecoveryEquip.manualInput(agent.client.options)) return "Manual control during recovery."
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

    // Baritone can set the game's key flags while pathing. Check bound physical controls
    // during travel so our own walking does not look like the player taking over.
    private fun physicalInput(): Boolean {
        val window = agent.client.window
        val k = agent.client.options
        return (listOf(k.keyUp, k.keyDown, k.keyLeft, k.keyRight, k.keyJump, k.keySprint, k.keyShift,
            k.keyUse, k.keyAttack, k.keyDrop, k.keySwapOffhand, k.keyPickItem, k.keyInventory) + k.keyHotbarSlots)
            .any { mapping ->
                if (mapping.isUnbound) return@any false
                val key = InputConstants.getKey(mapping.saveString())
                when (key.type) {
                    InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(window, key.value)
                    InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(window.handle(), key.value) == GLFW.GLFW_PRESS
                    else -> mapping.isDown
                }
            }
    }

    fun tick() {
        if (!leftSpawn || agent.actionManager.currentAction !in setOf("goToBlock", "collect")) return
        if (distance() <= 10.0 && player.tickCount % 3 == 0) observeDrops()
        val reason = when {
            agent.client.currentScreen() != null || player.containerMenu !== player.inventoryMenu || physicalInput() ->
                "Manual control during recovery."
            !risk.combat && night() && kit(null) != null -> "Conditions changed. Equip protection before continuing."
            else -> unsafe() ?: return
        }
        status = reason
        agent.actionManager.interrupt()
    }

    private fun wantedDrop(item: ItemEntity) = !item.isRemoved && item.distanceToSqr(player) <= 64 &&
        item.blockPosition().distSqr(site) <= 64 && player.hasLineOfSight(item) &&
        agent.worldReader.canSee(item) && idString(item.item.itemId) in lost &&
        !Hazards.isBurnHazard(world, item.blockPosition()) && !Hazards.isBurnHazard(world, item.blockPosition().below())

    private fun observeDrops(): Boolean {
        var visible = false
        for (item in world.entitiesForRendering()) {
            if (item !is ItemEntity || !wantedDrop(item)) continue
            val id = item.item.itemId
            receipts.observe(item.id, idString(id), item.item.count, agent.inventoryOps.countItem(id))
            visible = true
        }
        return visible
    }

    private fun next(): RoutineStep {
        unsafe()?.let { return RoutineStep.Blocked(it) }
        val near = distance() <= (if (sweeps > 0) 9.0 else 5.0)
        if (leftSpawn && !near) return RoutineStep.Blocked("Did not reach the drops. Do not retry the same route.")
        // Mining on the way can select a pickaxe. Restore the weapon at the site
        // before collecting, without opening storage or crafting away from spawn.
        val prep = kit(if (leftSpawn) null else cache())
        if (prep != null) {
            if (prep is RoutineStep.Blocked) return prep
            if (prep == previous || ++preparations > 14 || (leftSpawn && (prep as? Call)?.name != "equip"))
                return RoutineStep.Blocked("Recovery kit is incomplete. Prepare safely before returning.")
            return prep
        }
        leftSpawn = true
        if (!near) return Call("goToBlock", coords(site))

        // Do not count the kit, mined blocks en route or items already kept on death as loot.
        val now = InventorySnapshot.take(player).mapKeys { idString(it.key) }
        val visible = observeDrops()
        val gained = receipts.gains(now)
        if (sweeps >= 2 || !visible || lastPickup == now) {
            if (gained.isEmpty()) return RoutineStep.Blocked("No confirmed pickups at the site. Check live inventory before replacing gear.")
            val missing = lost.mapValues { (id, n) -> n - gained.getOrDefault(id, 0) }.filterValues { it > 0 }
            return RoutineStep.Done("Recovered ${DeathRecord.formatItems(gained)}. " +
                if (missing.isEmpty()) "All lost counts accounted for." else "Still unverified: ${DeathRecord.formatItems(missing)}.")
        }
        lastPickup = now
        sweeps++
        return Call("collect", mapOf("radius" to 8))
    }

    fun bind(directive: TaskDirective) = TaskRoutine(directive, goal.id, close = {
        if (leftSpawn) window.retire(System.currentTimeMillis(), interrupted = true)
    }, dispatch = { tool, args ->
        if (tool !is Tool || agent.deathWatcher.activeTrip() !== this)
            ToolResult.cancelled("Recovery was replaced.")
        else agent.runTool(guard(tool), args)
    }, recheck = { action ->
        onMainThread { beforeAction(action, previous?.args.orEmpty()) }
    }) {
        // Let ordinary equipment and food actions finish, then inspect the resulting kit.
        awaitUntil(4_000L, 50L) { !agent.modeRunner.isRunning }
        onMainThread {
            val step = if (agent.modeRunner.isRunning) RoutineStep.Blocked("Wait for safety actions to finish.") else next()
            if (step is RoutineStep.Done) window.retire(System.currentTimeMillis(), interrupted = false)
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
