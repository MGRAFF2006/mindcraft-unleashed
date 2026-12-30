package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import baritone.api.BaritoneAPI
import baritone.api.schematic.ISchematic
import baritone.api.schematic.MaskSchematic
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Vec3i
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.Mirror
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists
import org.mindcraftce.mindcraftUnleashed.client.agent.privateAssists
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import net.minecraft.world.level.block.ShulkerBoxBlock
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.aimAt
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks

internal fun Agent.buildAssistActive() = privateAssists() && !recoveryInFlight && !llmPaused &&
    !client.isPaused && !BrainEventBus.isPaused.get() && client.player?.isAlive == true &&
    (currentDirective != null || goalManager.getActiveGoal() != null) && !assists.paused(SurvivalAssists.Feature.BUILD)

internal object SurvivalBuild {
    private val air = Identifier.parse("air")

    fun blocksAccess(world: Level, pos: BlockPos): Boolean {
        val below = world.getBlockState(pos.below())
        if (below.hasBlockEntity() && BuiltInRegistries.BLOCK.getKey(below.block).path.endsWith("chest")) return true
        return Direction.entries.any { side ->
            val adjacent = world.getBlockState(pos.relative(side))
            adjacent.block is ShulkerBoxBlock && adjacent.getValue(ShulkerBoxBlock.FACING) == side.opposite
        }
    }

    suspend fun run(agent: Agent, shape: String, origin: BlockPos, schematic: ISchematic, state: BlockState): String {
        if (agent.assists.paused(SurvivalAssists.Feature.BUILD)) return "Blocker: Build assistance is paused."
        val stopped = "Blocker: Build interrupted. Recheck the site and resume at (${origin.toShortString()})."
        val world = agent.client.level ?: return stopped
        val player = agent.client.player ?: return stopped
        val directive = agent.currentDirective
        val goal = agent.goalManager.getActiveGoal()?.id
        val context = currentCoroutineContext()
        fun current() = context.isActive && agent.client.level === world && agent.client.player === player &&
            agent.currentDirective === directive && agent.goalManager.getActiveGoal()?.id == goal &&
            agent.buildAssistActive() && !agent.modeRunner.isRunning && !BaritoneAPI.getSettings().buildOnlySelection.value &&
            state.block !in BaritoneAPI.getSettings().buildSkipBlocks.value

        val material = BuiltInRegistries.BLOCK.getKey(state.block)
        if ((state.block.asItem() as? BlockItem)?.block != state.block || state.hasBlockEntity() ||
            state.block is FallingBlock || StationPlacementGuard.isMemorable(material) ||
            !onMainThread { state.isCollisionShapeFullBlock(world, origin) })
            return "Blocker: Use a stable solid material like oak_planks or cobblestone for bulk construction."

        val cells = buildList {
            for (y in 0 until schematic.heightY()) for (x in 0 until schematic.widthX()) for (z in 0 until schematic.lengthZ()) {
                if (schematic.inSchematic(x, y, z, null)) add(origin.offset(x, y, z))
            }
        }
        if (cells.isEmpty() || cells.any { it.y !in world.minY..world.maxY }) return "Blocker: Check the footprint and build height."
        fun survey() = BuildSurvey(cells, material, player.inventory.nonEmptyStacks()
            .filter { it.index < 36 && it.value.itemId == material }.sumOf { it.value.count },
            blockAt = { pos ->
                if (!world.isLoaded(pos)) null else world.getBlockState(pos).let {
                    if (it.isAir) air else BuiltInRegistries.BLOCK.getKey(it.block)
                }
            },
            blocksAccess = { blocksAccess(world, it) },
            visible = { agent.worldReader.canSee(it) }
        )
        if (BaritoneAPI.getSettings().buildOnlySelection.value || state.block in BaritoneAPI.getSettings().buildSkipBlocks.value)
            return "Blocker: Baritone selection or skip settings restrict this build."
        val before = onMainThread { if (current()) survey() else null } ?: return stopped
        if (!before.ready) return before.report(shape, origin)
        val settings = BaritoneAPI.getSettings()
        if (!agent.config.behavior.baritoneAllowPlace || !settings.allowPlace.value)
            return "Blocker: Baritone placement is disabled."
        if (settings.buildRepeat.value != Vec3i.ZERO || settings.buildSchematicRotation.value != Rotation.NONE ||
            settings.buildSchematicMirror.value != Mirror.NONE || settings.schematicOrientationX.value ||
            settings.schematicOrientationY.value || settings.schematicOrientationZ.value || state.block in settings.buildSubstitutes.value)
            return "Blocker: Baritone would transform the checked footprint or substitute materials."

        val gaps = object : MaskSchematic(schematic) {
            override fun partOfMask(x: Int, y: Int, z: Int, current: BlockState?) =
                current?.isAir != false && origin.offset(x, y, z) in before.missing
        }
        var result = PathResult.CANCELLED
        var after: BuildSurvey? = null
        try {
            result = withoutDigging(agent, ::current) {
                agent.navigation.buildSchematic("$shape:$material", gaps, origin)
            }
            if (result == PathResult.SUCCESS || result == PathResult.FAILED || result == PathResult.TIMEOUT) {
                delay(150)
                finishReachable(agent, before, ::current)
            }
        } finally {
            cleanup {
                onMainThread {
                    if (world !== agent.client.level || player !== agent.client.player) return@onMainThread
                    after = survey()
                    for (pos in before.missing) {
                        if (world.isLoaded(pos) && world.getBlockState(pos).block == state.block)
                            agent.blockInteraction.notePlaced(pos)
                    }
                }
            }
        }
        if (result == PathResult.CANCELLED || !onMainThread { current() }) return stopped
        return after?.report(shape, origin) ?: stopped
    }

    // One stationary pass over any gaps Baritone missed. Recheck the face after aiming.
    private suspend fun finishReachable(agent: Agent, before: BuildSurvey, current: () -> Boolean) {
        val player = agent.client.player ?: return
        val world = agent.client.level ?: return
        val feet = player.blockPosition()
        fun safe() = current() && agent.config.behavior.baritoneAllowPlace && BaritoneAPI.getSettings().allowPlace.value &&
            !agent.navigation.isPathing && player.blockPosition() == feet && player.onGround() && !player.isUsingItem &&
            agent.client.currentScreen() == null && player.containerMenu === player.inventoryMenu && player.inventoryMenu.carried.isEmpty
        fun face(pos: BlockPos) = Direction.entries.firstNotNullOfOrNull { side ->
            val support = pos.relative(side)
            val state = world.getBlockState(support)
            if (state.hasBlockEntity() || state.canBeReplaced() || !state.isFaceSturdy(world, support, side.opposite) ||
                StationPlacementGuard.isStation(BuiltInRegistries.BLOCK.getKey(state.block))) return@firstNotNullOfOrNull null
            val aim = Vec3.atCenterOf(support).relative(side.opposite, 0.499)
            agent.blockInteraction.clipBucket(aim, ClipContext.Fluid.NONE)?.takeIf {
                it.blockPos == support && it.direction == side.opposite
            }
        }
        fun open(pos: BlockPos) = safe() && world.isLoaded(pos) && world.isEmptyBlock(pos) && !blocksAccess(world, pos)
        val nearby = onMainThread {
            if (!safe()) emptyList() else before.missing.filter { feet.distManhattan(it) <= 5 && world.isEmptyBlock(it) }.take(8)
        }
        for (pos in nearby) {
            val aim = onMainThread {
                if (!open(pos)) return@onMainThread null
                val hit = face(pos) ?: return@onMainThread null
                if (!agent.inventoryOps.selectIfReady(before.material) { open(pos) }) return@onMainThread null
                player.aimAt(hit.location)
                hit
            } ?: continue
            delay(100)
            val clicked = onMainThread {
                if (!open(pos) || player.mainHandItem.itemId != before.material) return@onMainThread false
                val hit = face(pos) ?: return@onMainThread false
                if (hit.blockPos != aim.blockPos || hit.direction != aim.direction) return@onMainThread false
                agent.client.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                player.swingMainHand()
                true
            }
            if (clicked) delay(150)
        }
    }

    // The mask protects target cells. Pathfinding must also leave surrounding work intact.
    private suspend fun withoutDigging(agent: Agent, current: () -> Boolean, build: suspend () -> PathResult): PathResult =
        coroutineScope {
            val settings = BaritoneAPI.getSettings()
            val allowBreak = settings.allowBreak.value
            val exceptions = settings.allowBreakAnyway.value
            val scaffold = settings.acceptableThrowawayItems.value
            fun allowed() = current() && agent.config.behavior.baritoneAllowPlace && settings.allowPlace.value
            val guard = launch {
                while (isActive) {
                    delay(100)
                    if (!onMainThread {
                            val valid = allowed() && !settings.allowBreak.value && settings.allowBreakAnyway.value.isEmpty()
                            if (!valid) agent.navigation.baritone?.builderProcess?.takeIf { it.isActive }?.onLostControl()
                            valid
                        }) break
                }
            }
            try {
                val started = onMainThread {
                    if (!allowed()) return@onMainThread false
                    settings.allowBreak.value = false
                    settings.allowBreakAnyway.value = mutableListOf()
                    settings.acceptableThrowawayItems.value = mutableListOf()
                    true
                }
                if (started) build() else PathResult.CANCELLED
            } finally {
                guard.cancel()
                cleanup {
                    onMainThread {
                        agent.navigation.baritone?.builderProcess?.takeIf { it.isActive }?.onLostControl()
                        settings.allowBreak.value = allowBreak && agent.config.behavior.baritoneAllowBreak
                        settings.allowBreakAnyway.value = exceptions
                        settings.acceptableThrowawayItems.value = scaffold
                    }
                }
            }
        }
}
