package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep

/** Fill a short lava gap from the far bank back toward us. Never step out, jump or dig. */
internal object LavaBridge {
    private val fillers = listOf("cobbled_deepslate", "cobblestone", "tuff", "andesite", "diorite", "granite", "dirt")
    private val banks = fillers + listOf("stone", "deepslate", "obsidian", "bedrock", "grass_block", "calcite")

    data class Span(val origin: BlockPos, val dir: Direction, val length: Int) {
        val bank = origin.relative(dir, length + 1)
        val floors = (length downTo 1).map { origin.relative(dir, it).below() }

        fun intact(done: Int, placed: (BlockPos) -> Boolean, lava: (BlockPos) -> Boolean) =
            floors.withIndex().all { (i, floor) -> if (i < done) placed(floor) else lava(floor) }
    }

    internal fun span(
        origin: BlockPos, dir: Direction, clear: (BlockPos) -> Boolean,
        bank: (BlockPos) -> Boolean, lava: (BlockPos) -> Boolean
    ): Span? {
        if (!clear(origin) || !bank(origin.below())) return null
        for (i in 1..4) {
            val feet = origin.relative(dir, i)
            if (!clear(feet)) return null
            if (lava(feet.below())) continue
            if (i == 1 || !bank(feet.below())) return null
            return Span(origin, dir, i - 1)
        }
        return null
    }

    internal fun material(length: Int, counts: Map<String, Int>) =
        fillers.firstOrNull { (counts[it] ?: 0) >= length }

    data class Plan(val span: Span, val block: String, val ore: String) {
        fun call() = RoutineStep.Call("bridge", mapOf(
            "block" to block, "direction" to span.dir.serializedName, "length" to span.length, "lavaOre" to ore
        ))
    }

    private fun safe(agent: Agent, origin: BlockPos): Boolean {
        val p = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        return agent.activeSurvivalHelper() && agent.config.behavior.fastMacros && agent.config.behavior.baritoneAllowPlace &&
            agent.client.level?.dimension() == Level.OVERWORLD && p.blockPosition() == origin && p.onGround() &&
            !p.isInWater && !p.isInLava && !p.isOnFire && p.health >= 14 && p.foodData.foodLevel >= 8 &&
            agent.client.currentScreen() == null && !p.isUsingItem && !p.isPassenger &&
            p.containerMenu === p.inventoryMenu && p.inventoryMenu.carried.isEmpty && p.inventory.freeSlot >= 0 &&
            !agent.modeRunner.isRunning && !agent.navigation.isPathing &&
            world.getEntitiesOfClass(LivingEntity::class.java, p.boundingBox.inflate(Threats.RANGED_RADIUS)) {
                it !== p && it.isAlive && (it.type.category == MobCategory.MONSTER || it.distanceToSqr(p) <= 16.0)
            }.isEmpty()
    }

    private fun clear(world: Level, feet: BlockPos) =
        world.isEmptyBlock(feet) && world.isEmptyBlock(feet.above()) &&
            BlockPos.betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 1, 1)).none {
                !world.hasChunkAt(it) || Hazards.isBurnHazard(world, it)
            }

    private fun bank(world: Level, pos: BlockPos): Boolean {
        val id = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).block)
        return id.namespace == "minecraft" && id.path in banks
    }

    private fun face(agent: Agent, floor: BlockPos, dir: Direction) =
        agent.blockInteraction.clipBucket(Vec3.atCenterOf(floor.relative(dir)).relative(dir.opposite, 0.499),
            ClipContext.Fluid.NONE)?.takeIf { it.blockPos == floor.relative(dir) && it.direction == dir.opposite }

    // Only bridge toward requested ore exposed at the landing, never for a speculative search.
    fun plan(agent: Agent, names: List<String>): Plan? {
        val ores = names.map { it.removePrefix("minecraft:") }.filter { it.endsWith("_ore") }
        if (ores.isEmpty()) return null
        val world = agent.client.level ?: return null
        val player = agent.client.player ?: return null
        val origin = player.blockPosition()
        if (!safe(agent, origin) ||
            agent.navigation.hazardAborts.recentMineAbort(names, agent.currentDimension(), origin) != null) return null
        val counts = player.inventory.nonEmptyStacks().filter { it.index in 0..35 && it.value.itemId.namespace == "minecraft" }
            .groupingBy { it.value.itemId.path }.fold(0) { n, stack -> n + stack.value.count }
        return Direction.Plane.HORIZONTAL.mapNotNull { dir ->
            val gap = span(origin, dir, { clear(world, it) }, { bank(world, it) }, { Hazards.isLava(world, it) })
                ?: return@mapNotNull null
            val block = material(gap.length, counts) ?: return@mapNotNull null
            if (face(agent, gap.floors.first(), dir) == null) return@mapNotNull null
            val ore = listOf(gap.bank, gap.bank.above()).firstNotNullOfOrNull { cell ->
                Direction.Plane.HORIZONTAL.firstNotNullOfOrNull { side ->
                    val pos = cell.relative(side)
                    val id = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).block)
                    id.path.takeIf { id.namespace == "minecraft" && it in ores && !agent.blockInteraction.isOwnBlock(pos) &&
                        Direction.entries.none { d -> Hazards.isBurnHazard(world, pos.relative(d)) } }
                }
            } ?: return@mapNotNull null
            Plan(gap, block, ore)
        }.minByOrNull { it.span.length }
    }

    suspend fun build(agent: Agent, block: String, dir: Direction, length: Int, ore: String): String {
        fun stopped(n: Int) = "Blocker: Verified $n/$length lava bridge blocks. Recheck the route and supplies."
        val plan = onMainThread { plan(agent, listOf(ore)) } ?: return stopped(0)
        val gap = plan.span
        if (plan.block != block || gap.length != length || gap.dir != dir) return stopped(0)
        val player = agent.client.player ?: return stopped(0)
        val world = agent.client.level ?: return stopped(0)
        val server = agent.client.singleplayerServer ?: return stopped(0)
        val directive = agent.currentDirective
        val goal = agent.goalManager.getActiveGoal()?.id ?: return stopped(0)
        val context = currentCoroutineContext()
        val id = Identifier.parse(block)
        val serverThread = server.asCoroutineDispatcher()
        fun matches(level: Level, pos: BlockPos) = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).block) == id
        fun current(done: Int) = context.isActive && agent.currentDirective === directive &&
            agent.goalManager.getActiveGoal()?.id == goal && agent.client.player === player && agent.client.level === world &&
            safe(agent, gap.origin) && bank(world, gap.origin.below()) && bank(world, gap.bank.below()) &&
            clear(world, gap.origin) && clear(world, gap.bank) && gap.floors.all { clear(world, it.above()) } &&
            gap.intact(done, { matches(world, it) }, { Hazards.isLava(world, it) })

        for ((i, floor) in gap.floors.withIndex()) {
            val aimed = onMainThread {
                if (!current(i)) return@onMainThread false
                val hit = face(agent, floor, dir) ?: return@onMainThread false
                val mode = agent.client.gameMode ?: return@onMainThread false
                val inv = player.inventory
                val source = (0..35).firstOrNull { inv.getItem(it).itemId == id } ?: return@onMainThread false
                // Keep the guard and input in one main-thread callback. Never close another menu.
                val slot = if (source < 9) source else agent.inventoryOps.tempHotbarSlot(inv.selectedSlot)
                if (source >= 9) {
                    val stack = inv.getItem(source).copy()
                    val prior = inv.getItem(slot).copy()
                    if (!current(i)) return@onMainThread false
                    mode.handleContainerInput(player.inventoryMenu.containerId, source, slot, ContainerInput.SWAP, player)
                    if (!ItemStack.matches(stack, inv.getItem(slot)) || !ItemStack.matches(prior, inv.getItem(source)))
                        return@onMainThread false
                }
                if (!current(i)) return@onMainThread false
                inv.selectedSlot = slot
                player.aimAt(hit.location)
                true
            }
            if (!aimed) return stopped(i)
            delay(100)
            val clicked = onMainThread {
                if (!current(i) || player.mainHandItem.itemId != id) return@onMainThread false
                val hit = face(agent, floor, dir) ?: return@onMainThread false
                val mode = agent.client.gameMode ?: return@onMainThread false
                mode.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                player.swingMainHand()
                true
            }
            if (!clicked) return stopped(i)
            // The client predicts useItemOn. Check the integrated server before relying on this new support.
            val confirmed = withTimeoutOrNull(1_500) {
                awaitUntil(1_000, 50) {
                    withContext(serverThread) {
                        server.getLevel(world.dimension())?.let { matches(it, floor) } == true
                    } && onMainThread { current(i + 1) }
                }
            }
            if (confirmed != true) return stopped(i)
            onMainThread { agent.blockInteraction.notePlaced(floor) }
        }
        return "Verified $length $block blocks across lava ${dir.serializedName} toward $ore. Stayed on dry ground."
    }
}
