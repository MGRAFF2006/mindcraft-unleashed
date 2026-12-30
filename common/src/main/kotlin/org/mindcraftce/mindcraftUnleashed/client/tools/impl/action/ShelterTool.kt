package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.Difficulty
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.MemoryBank
import org.mindcraftce.mindcraftUnleashed.core.agent.RecoveryPolicy
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacementCells
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Cell
import org.mindcraftce.mindcraftUnleashed.client.skills.ShelterPlanner.Plan
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.skills.releaseMovementKeys
import org.mindcraftce.mindcraftUnleashed.client.skills.yawToward
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg

private const val MAX_DIG_HARDNESS = 5f
private const val HOSTILE_CLEARANCE = 5.0

object ShelterTool : Tool {
    override val name = "shelter"
    override val description = "Wall yourself in for the night where you stand: dig a pocket into a hillside " +
        "or 3 blocks down and seal it, or on open ground place walls and a roof (needs up to 9 blocks). " +
        "Then stays inside until morning; any new action leaves it. Use it at night without a bed."
    override val parameters = listOf(
        ToolParameter("stay", "boolean", "Stay inside until morning (default true); false just builds it", required = false)
    )
    override val isAction = true
    // a whole night plus building
    override val timeoutMs = 660_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>) =
        shelter(agent, args.boolArg("stay", default = true), null)

    internal class QuickBuild(val plan: Plan, val ready: () -> Boolean)

    internal suspend fun shelter(agent: Agent, stay: Boolean, quick: QuickBuild?): String {
        val player = agent.client.player ?: return "Not connected"
        val world = agent.client.level ?: return "Not connected"
        if (player.isPassenger) return "Can't build a shelter while riding something"
        if (stay) {
            val skip = onMainThread {
                when {
                    player.isCreative || player.isSpectator -> "No shelter needed in ${agent.client.gameMode?.playerMode?.name?.lowercase() ?: "creative"} mode."
                    world.difficulty == Difficulty.PEACEFUL -> "No shelter needed on peaceful difficulty (no hostile mobs spawn)."
                    else -> null
                }
            }
            if (skip != null) return skip
        }
        nearestHostile(agent)?.let { (type, dist) ->
            if (agent.fairPlay) return "Shelter not started: check for nearby threats and find a safe place to dig."
            return "Shelter not started: a $type is ${dist.toInt()} blocks away and would hit you while you dig. " +
                "Fight it (huntEntity) or flee first, then shelter."
        }

        val built = try {
            build(agent, quick)
        } finally {
            cleanup {
                onMainThread {
                    agent.client.options.releaseMovementKeys()
                    agent.client.options.keyShift.isDown = false
                }
            }
        }
        if (built.startsWith("No shelter") || built.startsWith("Shelter failed")) return built
        val feet = onMainThread {
            if (agent.client.level !== world || agent.client.player !== player) return@onMainThread null
            val pos = player.blockPosition()
            if (quick != null && (!quick.ready() || !ShelterPlanner.enclosed(pos) { classify(agent, it, true) }))
                return@onMainThread null
            val dimension = if (agent.inventoryOps.privateSurvivalHelper()) agent.currentDimension() else WorldPos.OVERWORLD
            rememberShelter(agent.memoryBank, pos, dimension)
            pos
        } ?: return "Shelter failed: enclosure or player changed."
        val where = "(${feet.x}, ${feet.y}, ${feet.z})"
        if (!stay) return "$built Shelter at $where."
        val safeDay = onMainThread { RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()) && !world.isThundering }
        if (safeDay) return "$built Shelter at $where; it is daytime, so not staying in."

        agent.sheltered = true
        try {
            var lastHealth = onMainThread { player.health }
            while (true) {
                val exit = onMainThread {
                    if (quick != null && !quick.ready()) return@onMainThread "Night cover ended by control change."
                    val p = agent.client.player ?: return@onMainThread "Disconnected while sheltering at $where."
                    val w = agent.client.level ?: return@onMainThread "Disconnected while sheltering at $where."
                    val tookDamage = p.health < lastHealth - 0.01f
                    lastHealth = p.health
                    val hostileInside = w.entitiesForRendering().asSequence().filterIsInstance<Monster>()
                        .any { m ->
                            m.isAlive && !m.isDeadOrDying && m.distanceToSqr(p) <= 16.0 && p.hasLineOfSight(m) &&
                                Threats.threatens(Threats.Seen(EntityType.getKey(m.type).path, m.distanceTo(p).toDouble(), aggressive = m.isAggressive || p.lastHurtByMob === m))
                        }
                    stayExitReason(
                        isDay = RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()),
                        isThundering = w.isThundering,
                        isPeaceful = w.difficulty == Difficulty.PEACEFUL,
                        isCreativeOrSpectator = p.isCreative || p.isSpectator,
                        movedOut = p.blockPosition().distSqr(feet) > 9.0,
                        breached = tookDamage || hostileInside,
                    )
                }
                if (exit != null) return "$built $exit"
                delay(500)
            }
        } finally {
            agent.sheltered = false
        }
    }

    internal fun rememberShelter(memory: MemoryBank, feet: BlockPos, dimension: String) {
        memory.remember("shelter", feet, MemoryBank.MemoryGrade.TEMPORARY, dimension = dimension)
    }

    internal fun stayExitReason(
        isDay: Boolean,
        isThundering: Boolean,
        isPeaceful: Boolean,
        isCreativeOrSpectator: Boolean,
        movedOut: Boolean,
        breached: Boolean,
    ): String? = when {
        breached -> "Shelter breached by a hostile; leaving shelter to defend."
        isCreativeOrSpectator -> "Left shelter early: creative/spectator mode does not need shelter."
        isPeaceful -> "Left shelter early: peaceful difficulty does not spawn hostiles."
        movedOut -> "Left the shelter position."
        isDay && !isThundering -> "Stayed in the shelter until morning. Walking anywhere digs you out."
        else -> null
    }

    fun nearestHostile(agent: Agent, radius: Double = HOSTILE_CLEARANCE, visibleOnly: Boolean = false): Pair<String, Double>? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        return world.entitiesForRendering().asSequence().filterIsInstance<Monster>()
            .filter { it.isAlive && it.distanceTo(player) <= radius && (!visibleOnly || agent.worldReader.canSee(it)) }
            .map { EntityType.getKey(it.type).path to it.distanceTo(player).toDouble() }
            .filter { (type, d) -> Threats.threatens(Threats.Seen(type, d)) }
            .minByOrNull { it.second }
    }

    private val filler = setOf("dirt", "coarse_dirt", "grass_block", "cobblestone", "cobbled_deepslate",
        "stone", "deepslate", "tuff", "granite", "diorite", "andesite", "netherrack")

    internal fun expendable(path: String) = path in filler || path.endsWith("_planks")

    internal fun selectable(slot: Int, id: Identifier) =
        slot in 0..35 && id.namespace == "minecraft" && expendable(id.path)

    private fun blocks(agent: Agent, quick: Boolean): List<Pair<Identifier, Int>> {
        if (!quick) return agent.building.shelterBlocks()
        val inv = agent.client.player?.inventory ?: return emptyList()
        return inv.nonEmptyStacks().mapNotNull { (slot, stack) ->
            val id = stack.itemId
            if (selectable(slot, id)) id to stack.count else null
        }.sortedBy { it.first.path.endsWith("_planks") }
    }

    internal fun quickStock(agent: Agent) = blocks(agent, true).sumOf { it.second }

    private fun classify(agent: Agent, pos: BlockPos, quick: Boolean): Cell {
        val world = agent.client.level ?: return Cell.OTHER
        val st = world.getBlockState(pos)
        if (!st.fluidState.isEmpty) return Cell.FLUID
        if (quick && (Hazards.isBurnHazard(world, pos) || st.block == Blocks.MAGMA_BLOCK ||
                st.block == Blocks.POWDER_SNOW || st.block == Blocks.CACTUS || st.hasBlockEntity())) return Cell.OTHER
        if (st.isAir || (!quick && st.canBeReplaced())) return Cell.AIR
        if (!st.isCollisionShapeFullBlock(world, pos)) return Cell.OTHER
        if (st.block is FallingBlock) return if (quick) Cell.OTHER else Cell.FALLING
        if (quick) {
            // A short automatic dig should only cut natural soil. A house wall can provide cover.
            return if ((st.block == Blocks.DIRT || st.block == Blocks.GRASS_BLOCK || st.block == Blocks.COARSE_DIRT) &&
                !agent.blockInteraction.isOwnBlock(pos)) Cell.SOLID else Cell.HARD
        }
        val hardness = st.getDestroySpeed(world, pos)
        return if (hardness < 0f || hardness > MAX_DIG_HARDNESS) Cell.HARD else Cell.SOLID
    }

    // Main thread. Don't interrupt the worker just to discover there is nowhere to shelter.
    internal fun quickPlan(agent: Agent): Plan? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        val cfg = agent.config.behavior
        if (!cfg.baritoneAllowPlace) return null
        val stock = quickStock(agent)
        val dig = cfg.baritoneAllowBreak && !agent.fairPlay
        return ShelterPlanner.quick(player.blockPosition(), { classify(agent, it, true) }, stock,
            minY = world.minY, dig = dig)
    }

    // Use the ordinary shelter planner for both the dusk preflight and the build.
    private fun planHere(agent: Agent, feet: BlockPos, carried: Int): Plan? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        fun drops(pos: BlockPos): Boolean {
            val st = world.getBlockState(pos)
            return !st.requiresCorrectToolForDrops() || player.inventory.nonEmptyStacks().any { it.value.isCorrectToolForDrops(st) }
        }

        return ShelterPlanner.plan(feet, { classify(agent, it, false) }, carried, ::drops, world.minY)
    }

    internal fun canBuildHere(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        if (player.isPassenger || nearestHostile(agent) != null) return false
        return planHere(agent, player.blockPosition(), agent.building.shelterBlocks().sumOf { it.second }) != null
    }

    private suspend fun build(agent: Agent, quick: QuickBuild?): String {
        val player = agent.client.player ?: return "Shelter failed: not connected"
        val world = agent.client.level ?: return "Shelter failed: not connected"
        val carried = if (quick == null) agent.building.shelterBlocks().sumOf { it.second } else 0
        fun classify(pos: BlockPos) = classify(agent, pos, false)
        val feet = onMainThread { player.blockPosition() }
        val plan = if (quick != null) {
            if (!onMainThread { quick.ready() && quickPlan(agent) == quick.plan }) return "Shelter failed: site changed."
            quick.plan
        } else onMainThread { planHere(agent, feet, carried) }
            ?: return onMainThread {
                val need = ShelterPlanner.wallsNeeded(feet, ::classify)
                if (need == null) "No shelter possible here: no dry, diggable ground and no flat floor to wall in. Move to open ground or a hillside and retry."
                else "No shelter possible here: the ground can't be dug in and walling in needs $need blocks; you carry $carried. Gather dirt or cobblestone."
            }

        return when (plan) {
            Plan.Enclosed -> "Already enclosed here."
            is Plan.Walls -> buildWalls(agent, plan, feet, quick)
            is Plan.Pocket -> {
                val pocket = buildPocket(agent, plan, feet, quick)
                if (pocket.done) return pocket.text
                if (quick != null) return "Shelter failed: ${pocket.text}"
                val here = onMainThread { player.blockPosition() }
                val stock = agent.building.shelterBlocks().sumOf { it.second }
                when (val walls = onMainThread { ShelterPlanner.plan(here, ::classify, stock, minY = world.minY, allowDig = false) }) {
                    Plan.Enclosed -> "Couldn't finish the ${plan.kind} pocket (${pocket.text}), but it is enclosed already."
                    is Plan.Walls -> {
                        val walled = buildWalls(agent, walls, here)
                        if (walled.startsWith("Shelter failed")) "Shelter failed: ${pocket.text}, and walling in failed too"
                        else "Couldn't finish the ${plan.kind} pocket (${pocket.text}); ${walled.replaceFirstChar { it.lowercase() }}"
                    }
                    else -> "Shelter failed: ${pocket.text}"
                }
            }
        }
    }

    private data class Pocket(val done: Boolean, val text: String)

    private suspend fun buildPocket(agent: Agent, plan: Plan.Pocket, feet: BlockPos, quick: QuickBuild?): Pocket {
        val player = agent.client.player ?: return Pocket(true, "Shelter failed: not connected")
        val world = agent.client.level ?: return Pocket(true, "Shelter failed: not connected")
        if (!centerOn(agent, feet, quick)) return Pocket(false, "control changed")
        for (cell in plan.dig) {
            if (quick == null) agent.inventoryOps.equipBestTool(world.getBlockState(cell).block)
            // Below the surface the fastest exit from danger is finishing the shallow cap.
            fun abort() = quick != null && (!quick.ready() || agent.client.player !== player || agent.client.level !== world ||
                classify(agent, cell, true) != Cell.SOLID ||
                (player.blockY >= feet.y && nearestHostile(agent, visibleOnly = true) != null))
            if (!agent.blockInteraction.dig(cell, abortIf = ::abort)) return Pocket(false, "could not dig (${cell.x}, ${cell.y}, ${cell.z})")
            if (cell.y < feet.y && !awaitUntil(1_500, 50) { player.blockPosition().y <= cell.y })
                return Pocket(false, "did not drop into the dug cell (${cell.x}, ${cell.y}, ${cell.z})")
        }
        if (plan.stand != feet && (quick == null || plan.kind == "hillside")) stepInto(agent, plan.stand, plan.seal, quick)
        if (player.blockPosition() != plan.stand) return Pocket(false, "could not get into the pocket")
        val placed = placeAll(agent, plan.seal, quick)
            ?: return Pocket(true, "Shelter failed: could not seal the ${plan.kind} pocket (no block placed)")
        return Pocket(true, "Dug a ${plan.kind} pocket and sealed it with $placed.")
    }

    private suspend fun buildWalls(agent: Agent, plan: Plan.Walls, feet: BlockPos, quick: QuickBuild? = null): String {
        if (!centerOn(agent, feet, quick)) return "Shelter failed: control changed."
        val placed = placeAll(agent, plan.place, quick) ?: return "Shelter failed: could not place the walls"
        return "Walled in on open ground with $placed."
    }

    private suspend fun placeAll(agent: Agent, cells: List<BlockPos>, quick: QuickBuild?): String? {
        val world = agent.client.level ?: return null
        val used = mutableMapOf<String, Int>()
        for (cell in cells) {
            if (!world.getBlockState(cell).let { it.isAir || it.canBeReplaced() }) continue
            val block = onMainThread { blocks(agent, quick != null).firstOrNull()?.first } ?: return null
            if (quick == null) {
                if (!agent.inventoryOps.equip(block)) return null
            } else if (!onMainThread {
                    val lock = agent.inventoryOps.autoEquipLock
                    if (!quick.ready() || !lock.tryLock()) return@onMainThread false
                    try { agent.inventoryOps.selectIfReady(block, quick.ready) } finally { lock.unlock() }
                }) return null
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline &&
                onMainThread { PlacementCells.overlapsAny(cell, agent.blockInteraction.nearbyBodies()) }) delay(100)
            if (!agent.blockInteraction.placeIfReady(cell) {
                    quick == null || (quick.ready() && agent.client.player?.mainHandItem?.itemId == block &&
                        world.getBlockState(cell).isAir)
                }) return null
            used.merge(block.path, 1, Int::plus)
        }
        return used.entries.joinToString(", ") { "${it.value} ${it.key}" }.ifEmpty { "nothing new" }
    }

    // sneak while centering so we don't step off an edge
    private suspend fun centerOn(agent: Agent, cell: BlockPos, quick: QuickBuild?): Boolean {
        val player = agent.client.player ?: return false
        val target = Vec3.atBottomCenterOf(cell)
        val deadline = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < deadline) {
            val dx = target.x - player.x
            val dz = target.z - player.z
            if (dx * dx + dz * dz < 0.15 * 0.15) break
            if (!onMainThread {
                if (quick != null && !quick.ready()) return@onMainThread false
                player.yRot = yawToward(dx, dz)
                agent.client.options.keyShift.isDown = true
                agent.client.options.keyUp.isDown = true
                true
            }) return false
            delay(50)
        }
        onMainThread {
            agent.client.options.releaseMovementKeys()
            agent.client.options.keyShift.isDown = false
        }
        return quick == null || onMainThread { quick.ready() && player.blockPosition() == cell &&
            player.position().distanceToSqr(target) < 0.04 }
    }

    private suspend fun stepInto(agent: Agent, stand: BlockPos, opening: List<BlockPos>, quick: QuickBuild?) {
        val player = agent.client.player ?: return
        val target = Vec3.atBottomCenterOf(stand)
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline) {
            val clear = player.blockPosition() == stand && opening.none { PlacementCells.overlapsAny(it, listOf(player.boundingBox)) }
            if (clear) break
            if (!onMainThread {
                if (quick != null && !quick.ready()) return@onMainThread false
                player.yRot = yawToward(target.x - player.x, target.z - player.z)
                agent.client.options.keyUp.isDown = true
                true
            }) return
            delay(50)
        }
        onMainThread { agent.client.options.releaseMovementKeys() }
        delay(100)
    }
}
