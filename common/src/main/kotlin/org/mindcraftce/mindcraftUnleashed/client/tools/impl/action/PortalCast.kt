package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.LiquidBlockContainer
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidKind
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidLogistics
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidPool
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacementCells
import kotlin.math.abs

// rotatable flat-ground mold to cast a 10-obsidian portal in place using 1 bucket (nothing to tear down after)
// local frame from bottom-left inside anchor: +w is front (player side), +u is front.counterClockWise
// 10 back-wall blocks at w=-1 and 4 dug drain/base cells cast all 10 frame blocks across 3 water drops
internal object PortalCastGeometry {
    data class StepTarget(val pos: BlockPos, val stand: BlockPos)

    data class LavaPour(
        val target: BlockPos,
        val support: BlockPos,
        val face: Direction,
        val stand: BlockPos,
        val aim: Vec3,
    )

    data class WaterPhase(
        val waterCell: BlockPos,
        val support: BlockPos,
        val face: Direction,
        val stand: BlockPos,
        val pourAim: Vec3,
        val scoopAims: List<Vec3>,
        val pours: List<LavaPour>,
    )

    fun toWorld(anchor: BlockPos, front: Direction, u: Int, y: Int, w: Int): BlockPos {
        val right = front.counterClockWise
        return anchor.relative(right, u).above(y).relative(front, w)
    }

    fun aimWorld(anchor: BlockPos, front: Direction, du: Double, dy: Double, dw: Double): Vec3 {
        val right = front.counterClockWise
        return Vec3(
            anchor.x + 0.5 + right.stepX * du + front.stepX * dw,
            anchor.y + 0.5 + dy,
            anchor.z + 0.5 + right.stepZ * du + front.stepZ * dw,
        )
    }

    fun frameCells(anchor: BlockPos, front: Direction): List<BlockPos> = listOf(
        toWorld(anchor, front, 0, -1, 0),
        toWorld(anchor, front, 1, -1, 0),
        toWorld(anchor, front, -1, 0, 0),
        toWorld(anchor, front, -1, 1, 0),
        toWorld(anchor, front, -1, 2, 0),
        toWorld(anchor, front, 2, 0, 0),
        toWorld(anchor, front, 2, 1, 0),
        toWorld(anchor, front, 2, 2, 0),
        toWorld(anchor, front, 0, 3, 0),
        toWorld(anchor, front, 1, 3, 0),
    )

    fun interiorCells(anchor: BlockPos, front: Direction): List<BlockPos> =
        (0..1).flatMap { u -> (0..2).map { y -> toWorld(anchor, front, u, y, 0) } }

    fun lightTargets(anchor: BlockPos, front: Direction): List<Pair<BlockPos, BlockPos>> = listOf(
        toWorld(anchor, front, 0, -1, 0) to toWorld(anchor, front, 0, 0, 1),
        toWorld(anchor, front, 1, -1, 0) to toWorld(anchor, front, 1, 0, 1),
    )

    // placed before the trench so (0,0,0) and (1,0,0) keep manhattan <= 5 for M7..M10
    fun moldBlocks(anchor: BlockPos, front: Direction): List<StepTarget> {
        fun step(u: Int, y: Int, w: Int, su: Int, sw: Int) =
            StepTarget(toWorld(anchor, front, u, y, w), toWorld(anchor, front, su, 0, sw))
        return listOf(
            step(-1, 0, -1, -1, 1),
            step(-1, 1, -1, -1, 1),
            step(-1, 2, -1, -1, 1),
            step(2, 0, -1, 2, 1),
            step(2, 1, -1, 2, 1),
            step(2, 2, -1, 2, 1),
            step(1, 2, -1, 1, 0),
            step(1, 3, -1, 1, 0),
            step(0, 3, -1, 0, 0),
            step(0, 4, -1, 0, 0),
        )
    }

    // dug after the mold: (0..1,-1,0) hold B0/B1, (0..1,-1,-1) drain water back off the stand strip
    fun digCells(anchor: BlockPos, front: Direction): List<StepTarget> = listOf(
        StepTarget(toWorld(anchor, front, 0, -1, 0), toWorld(anchor, front, 0, 0, 1)),
        StepTarget(toWorld(anchor, front, 0, -1, -1), toWorld(anchor, front, 0, 0, 1)),
        StepTarget(toWorld(anchor, front, 1, -1, 0), toWorld(anchor, front, 1, 0, 1)),
        StepTarget(toWorld(anchor, front, 1, -1, -1), toWorld(anchor, front, 1, 0, 1)),
    )

    fun phases(anchor: BlockPos, front: Direction): List<WaterPhase> {
        val right = front.counterClockWise
        fun backPour(u: Int, y: Int) = LavaPour(
            target = toWorld(anchor, front, u, y, 0),
            support = toWorld(anchor, front, u, y, -1),
            face = front,
            stand = toWorld(anchor, front, u, 0, 2),
            aim = aimWorld(anchor, front, u.toDouble(), y.toDouble(), -0.51),
        )
        return listOf(
            WaterPhase(
                waterCell = toWorld(anchor, front, 0, 3, 0),
                support = toWorld(anchor, front, 0, 3, -1),
                face = front,
                stand = toWorld(anchor, front, 0, 0, 2),
                pourAim = aimWorld(anchor, front, 0.0, 3.0, -0.51),
                scoopAims = listOf(
                    aimWorld(anchor, front, 0.0, 2.94, 0.0),
                    aimWorld(anchor, front, 0.0, 3.10, 0.0),
                ),
                pours = listOf(
                    backPour(-1, 2),
                    backPour(-1, 1),
                    backPour(-1, 0),
                    backPour(1, 3),
                    LavaPour(
                        target = toWorld(anchor, front, 0, -1, 0),
                        support = toWorld(anchor, front, -1, -1, 0),
                        face = right,
                        stand = toWorld(anchor, front, 1, 0, 1),
                        aim = aimWorld(anchor, front, -0.51, -0.85, 0.0),
                    ),
                ),
            ),
            WaterPhase(
                waterCell = toWorld(anchor, front, 1, 2, 0),
                support = toWorld(anchor, front, 1, 2, -1),
                face = front,
                stand = toWorld(anchor, front, 1, 0, 2),
                pourAim = aimWorld(anchor, front, 1.0, 2.0, -0.51),
                scoopAims = listOf(
                    aimWorld(anchor, front, 1.0, 1.94, 0.0),
                    aimWorld(anchor, front, 1.0, 2.10, 0.0),
                ),
                pours = listOf(
                    backPour(2, 2),
                    backPour(2, 1),
                    backPour(2, 0),
                    LavaPour(
                        target = toWorld(anchor, front, 1, -1, 0),
                        support = toWorld(anchor, front, 2, -1, 0),
                        face = right.opposite,
                        stand = toWorld(anchor, front, 0, 0, 1),
                        aim = aimWorld(anchor, front, 1.51, -0.85, 0.0),
                    ),
                ),
            ),
            WaterPhase(
                waterCell = toWorld(anchor, front, 0, 4, 0),
                support = toWorld(anchor, front, 0, 4, -1),
                face = front,
                stand = toWorld(anchor, front, 0, 0, 2),
                pourAim = aimWorld(anchor, front, 0.0, 4.0, -0.51),
                // aim at W3's upper front water so the ray clears T0 at (0,3,0)
                scoopAims = listOf(
                    aimWorld(anchor, front, 0.0, 3.95, 0.40),
                    aimWorld(anchor, front, 0.0, 4.10, 0.30),
                ),
                pours = listOf(backPour(0, 3)),
            ),
        )
    }

    fun isSiteValid(
        anchor: BlockPos,
        front: Direction,
        isSolidNonWaterlog: (BlockPos) -> Boolean,
        isDiggableOrAir: (BlockPos) -> Boolean,
        isAir: (BlockPos) -> Boolean,
        isBurnHazard: (BlockPos) -> Boolean = { false },
    ): Boolean {
        fun p(u: Int, y: Int, w: Int) = toWorld(anchor, front, u, y, w)

        for (u in 0..1) for (w in -1..0) {
            if (!isSolidNonWaterlog(p(u, -2, w))) return false
        }
        val fixedGround = listOf(
            p(-1, -1, -1), p(2, -1, -1),
            p(-1, -1, 0), p(2, -1, 0),
            p(0, -1, -2), p(1, -1, -2),
        )
        if (!fixedGround.all(isSolidNonWaterlog)) return false

        for (u in -1..2) for (w in 1..2) {
            if (!isSolidNonWaterlog(p(u, -1, w))) return false
        }
        if (!isSolidNonWaterlog(p(0, -1, 0)) || !isSolidNonWaterlog(p(1, -1, 0))) return false
        if (!digCells(anchor, front).all { isDiggableOrAir(it.pos) }) return false

        if (!moldBlocks(anchor, front).all { isAir(it.pos) || isSolidNonWaterlog(it.pos) }) return false

        for (y in 0..2) if (!isAir(p(0, y, -1))) return false
        for (y in 0..1) if (!isAir(p(1, y, -1))) return false

        for (u in -1..2) for (w in 0..2) for (y in 0..3) {
            if (!isAir(p(u, y, w))) return false
        }
        if (!isAir(p(0, 4, 0)) || !isAir(p(0, 4, 1))) return false

        for (u in -2..3) for (w in -1..3) for (y in -1..3) {
            if (isBurnHazard(p(u, y, w))) return false
        }
        return true
    }
}

internal object PortalCast {
    private const val SITE_SEARCH_RADIUS = 16
    private val BUCKET = Identifier.parse("minecraft:bucket")
    private val WATER_BUCKET = Identifier.parse("minecraft:water_bucket")
    private val LAVA_BUCKET = Identifier.parse("minecraft:lava_bucket")
    private val FLINT_AND_STEEL = Identifier.parse("minecraft:flint_and_steel")
    private val IRON_INGOT = Identifier.parse("minecraft:iron_ingot")
    private val COBBLESTONE = Identifier.parse("minecraft:cobblestone")

    data class Result(val anchor: BlockPos? = null, val blocker: String? = null)

    suspend fun castPortal(
        agent: Agent,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): Result {
        val world = agent.client.level ?: return Result(blocker = "Not connected")
        if (world.dimension() == Level.NETHER) {
            return Result(blocker = "water evaporates in the Nether, so portals cannot be bucket-cast here")
        }

        // fail before crafting anything if there's no lava or water reachable
        val heldLava = agent.inventoryOps.countItem(LAVA_BUCKET)
        var pools = FluidLogistics.findPools(agent, FluidKind.LAVA, radius = 128, desiredSources = 10)
        if (totalLavaSources(pools) + heldLava < 10) {
            pools = FluidLogistics.ensureLavaPool(agent, desiredSources = 10, log = log)
        }
        if (totalLavaSources(pools) + heldLava < 10) {
            return Result(blocker = "need at least 10 reachable lava sources within 128 blocks to cast a portal (found ${totalLavaSources(pools) + heldLava})")
        }
        val hasWater = agent.inventoryOps.countItem(WATER_BUCKET) > 0 ||
            FluidLogistics.findPools(agent, FluidKind.WATER, radius = 128, desiredSources = 1).isNotEmpty()
        if (!hasWater) {
            return Result(blocker = "no reachable water source within 128 blocks to cast a portal")
        }

        // flat prereq order keeps bare-hands obtain('blaze_rod') under MAX_DEPTH
        if (agent.inventoryOps.countItem(WATER_BUCKET) == 0 && agent.inventoryOps.countItem(BUCKET) == 0) {
            ensure(agent, BUCKET, 1, log, obtainSub)?.let { return Result(blocker = it) }
        }
        if (agent.inventoryOps.countItem(WATER_BUCKET) == 0) {
            ensure(agent, WATER_BUCKET, 1, log, obtainSub)?.let { return Result(blocker = it) }
        }
        ensure(agent, FLINT_AND_STEEL, 1, log, obtainSub)?.let { return Result(blocker = it) }
        craftExtraBuckets(agent)

        val bestPool = pools.firstOrNull() ?: return Result(blocker = "no reachable lava pool found")
        val playerY = onMainThread { agent.client.player?.blockPosition()?.y } ?: 0
        if (abs(bestPool.y - playerY) > 32) {
            val lowered = FluidLogistics.ensureLavaPool(agent, desiredSources = 10, log = log)
            if (lowered.isNotEmpty()) pools = lowered
        }

        val poolOrigin = pools.firstOrNull()?.spots?.firstOrNull()?.stand
            ?: onMainThread { agent.client.player?.blockPosition() }
            ?: return Result(blocker = "Not connected")

        val site = onMainThread {
            findSite(agent, world, poolOrigin)
                ?: agent.client.player?.blockPosition()?.let { findSite(agent, world, it) }
        } ?: return Result(blocker = "no flat 4x4 dry spot within $SITE_SEARCH_RADIUS blocks of the lava pool to cast a portal")

        val (anchor, front) = site
        log += "casting portal in place at (${anchor.x}, ${anchor.y}, ${anchor.z}) facing ${front.name.lowercase()}"

        buildMoldAndTrench(agent, world, anchor, front, log, obtainSub)?.let { return Result(blocker = it) }

        var activeWater: PortalCastGeometry.WaterPhase? = null
        try {
            for (phase in PortalCastGeometry.phases(anchor, front)) {
                val pending = phase.pours.filter { onMainThread { !world.getBlockState(it.target).`is`(Blocks.OBSIDIAN) } }
                if (pending.isEmpty()) continue

                if (!onMainThread { world.getFluidState(phase.waterCell).isSource && Hazards.isWater(world, phase.waterCell) }) {
                    if (agent.inventoryOps.countItem(WATER_BUCKET) == 0) {
                        ensure(agent, WATER_BUCKET, 1, log, obtainSub)?.let { return Result(blocker = it) }
                    }
                    if (!goToStand(agent, phase.stand)) return Result(blocker = "couldn't reach portal mold water stand")
                    if (!pourWater(agent, world, phase)) return Result(blocker = "couldn't pour water at (${phase.waterCell.x}, ${phase.waterCell.y}, ${phase.waterCell.z})")
                }
                activeWater = phase

                for (idx in pending.indices) {
                    val pour = pending[idx]
                    if (onMainThread { world.getBlockState(pour.target).`is`(Blocks.OBSIDIAN) }) continue

                    if (agent.inventoryOps.countItem(LAVA_BUCKET) == 0) {
                        val remainingInPhase = pending.size - idx
                        val want = minOf(remainingInPhase, 4)
                        val got = FluidLogistics.scoop(agent, FluidKind.LAVA, count = want, desiredPoolSources = 10, knownPools = pools)
                        if (got == 0) {
                            pools = FluidLogistics.ensureLavaPool(agent, desiredSources = remainingInPhase, log = log)
                            if (pools.isEmpty() || FluidLogistics.scoop(agent, FluidKind.LAVA, count = want, desiredPoolSources = remainingInPhase, knownPools = pools) == 0) {
                                return Result(blocker = "ran out of reachable lava while casting the portal")
                            }
                        }
                    }

                    if (!onMainThread { world.getFluidState(phase.waterCell).isSource && Hazards.isWater(world, phase.waterCell) }) {
                        if (agent.inventoryOps.countItem(WATER_BUCKET) > 0 && goToStand(agent, phase.stand)) {
                            pourWater(agent, world, phase)
                        }
                        if (!onMainThread { world.getFluidState(phase.waterCell).isSource && Hazards.isWater(world, phase.waterCell) }) {
                            return Result(blocker = "mold water vanished before pouring (${pour.target.x}, ${pour.target.y}, ${pour.target.z})")
                        }
                    }

                    if (!goToStand(agent, pour.stand)) return Result(blocker = "couldn't reach stand for portal cell (${pour.target.x}, ${pour.target.y}, ${pour.target.z})")
                    val waterAdjacent = awaitUntil(2_000, 50) {
                        onMainThread {
                            Hazards.isWater(world, pour.target.above()) ||
                                Direction.Plane.HORIZONTAL.any { Hazards.isWater(world, pour.target.relative(it)) }
                        }
                    }
                    if (!waterAdjacent) {
                        return Result(blocker = "mold water didn't reach (${pour.target.x}, ${pour.target.y}, ${pour.target.z})")
                    }
                    if (!pourLava(agent, world, pour)) {
                        return Result(blocker = "lava pour failed at (${pour.target.x}, ${pour.target.y}, ${pour.target.z})")
                    }
                }

                if (goToStand(agent, phase.stand)) {
                    recoverWater(agent, world, phase)
                }
                activeWater = null
            }
        } finally {
            val stray = activeWater
            if (stray != null) {
                cleanup { recoverWater(agent, world, stray) }
            }
        }

        val interior = PortalCastGeometry.interiorCells(anchor, front)
        awaitUntil(4_500, 100) {
            onMainThread { interior.all { world.getFluidState(it).isEmpty } }
        }
        for (cell in interior) {
            val st = onMainThread { world.getBlockState(cell) }
            if (!st.isAir && st.fluidState.isEmpty) {
                if (!agent.navigation.isWithinReach(cell, 4.0)) agent.navigation.goNear(cell, 2)
                agent.inventoryOps.equipBestTool(st.block)
                agent.blockInteraction.dig(cell)
            }
        }

        for ((floorBlock, stand) in PortalCastGeometry.lightTargets(anchor, front)) {
            if (!agent.inventoryOps.equip(FLINT_AND_STEEL)) return Result(blocker = "lost the flint_and_steel")
            goToStand(agent, stand)
            agent.blockInteraction.interact(floorBlock, face = Direction.UP)
            val lit = awaitUntil(3_000, 100) {
                onMainThread { interior.any { world.getBlockState(it).`is`(Blocks.NETHER_PORTAL) } }
            }
            if (lit) {
                log += "portal cast and lit at (${anchor.x}, ${anchor.y}, ${anchor.z})"
                return Result(anchor = anchor)
            }
        }

        return Result(blocker = "cast portal frame at (${anchor.x}, ${anchor.y}, ${anchor.z}) but it didn't light")
    }

    private fun totalLavaSources(pools: List<FluidPool>): Int = pools.sumOf { it.sourceCount }

    private suspend fun craftExtraBuckets(agent: Agent) {
        val empty = agent.inventoryOps.countItem(BUCKET)
        val lava = agent.inventoryOps.countItem(LAVA_BUCKET)
        val (_, free) = onMainThread { FluidLogistics.emptyBucketStackSizes(agent) }
        val target = minOf(4, maxOf(1, free - 2))
        val have = empty + lava
        if (have >= target) return
        val extra = minOf(target - have, agent.inventoryOps.countItem(IRON_INGOT) / 3)
        if (extra > 0) agent.crafting.craft(BUCKET, extra)
    }

    private suspend fun buildMoldAndTrench(
        agent: Agent,
        world: Level,
        anchor: BlockPos,
        front: Direction,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        val moldSteps = PortalCastGeometry.moldBlocks(anchor, front)
        val missingCount = onMainThread { moldSteps.count { world.getBlockState(it.pos).isAir } }
        var material = pickMoldBlock(agent, missingCount)
        if (missingCount > 0 && material == null) {
            ensure(agent, COBBLESTONE, missingCount, log, obtainSub)?.let { return it }
            material = pickMoldBlock(agent, missingCount)
                ?: return "need $missingCount solid non-falling blocks for the portal mold"
        }

        for (step in moldSteps) {
            if (onMainThread { !world.getBlockState(step.pos).isAir }) continue
            if (!goToStand(agent, step.stand)) return "couldn't reach stand for mold block (${step.pos.x}, ${step.pos.y}, ${step.pos.z})"
            if (onMainThread { PlacementCells.overlapsAny(step.pos, agent.blockInteraction.nearbyBodies()) }) {
                agent.navigation.goNear(step.pos, 2)
            }
            var mat = material ?: pickMoldBlock(agent, 1) ?: return "ran out of mold blocks mid-build"
            if (!agent.inventoryOps.equip(mat)) {
                mat = pickMoldBlock(agent, 1) ?: return "ran out of mold blocks mid-build"
                material = mat
                if (!agent.inventoryOps.equip(mat)) return "ran out of mold blocks mid-build"
            }
            if (!agent.blockInteraction.placeBlock(step.pos)) {
                return "couldn't place portal mold block at (${step.pos.x}, ${step.pos.y}, ${step.pos.z})"
            }
        }

        for (step in PortalCastGeometry.digCells(anchor, front)) {
            val st = onMainThread { world.getBlockState(step.pos) }
            if (st.isAir || st.`is`(Blocks.OBSIDIAN)) continue
            if (!goToStand(agent, step.stand)) return "couldn't reach stand to dig portal base (${step.pos.x}, ${step.pos.y}, ${step.pos.z})"
            agent.inventoryOps.equipBestTool(st.block)
            if (!agent.blockInteraction.dig(step.pos)) {
                return "couldn't dig portal base cell (${step.pos.x}, ${step.pos.y}, ${step.pos.z})"
            }
        }
        return null
    }

    private suspend fun goToStand(agent: Agent, stand: BlockPos): Boolean {
        if (onMainThread { agent.client.player?.blockPosition() } != stand) {
            val res = agent.navigation.preservingFluids { agent.navigation.goTo(stand, 25_000) }
            if (res != PathResult.SUCCESS && onMainThread { agent.client.player?.blockPosition() } != stand) {
                return false
            }
        }
        agent.building.centerOn(stand)
        return true
    }

    private suspend fun pourWater(agent: Agent, world: Level, phase: PortalCastGeometry.WaterPhase): Boolean {
        if (!agent.inventoryOps.equip(WATER_BUCKET)) return false
        val ok = agent.blockInteraction.useBucketAt(WATER_BUCKET, phase.pourAim, ClipContext.Fluid.NONE) { hit ->
            hit.blockPos == phase.support && hit.direction == phase.face &&
                world.getBlockState(hit.blockPos).block !is LiquidBlockContainer
        }
        if (!ok) return false
        return awaitUntil(1_200, 50) {
            onMainThread { world.getFluidState(phase.waterCell).isSource && Hazards.isWater(world, phase.waterCell) }
        }
    }

    private suspend fun pourLava(agent: Agent, world: Level, pour: PortalCastGeometry.LavaPour): Boolean {
        if (!agent.inventoryOps.equip(LAVA_BUCKET)) return false
        val ok = agent.blockInteraction.useBucketAt(LAVA_BUCKET, pour.aim, ClipContext.Fluid.NONE) { hit ->
            hit.blockPos == pour.support && hit.direction == pour.face &&
                world.getBlockState(hit.blockPos).block !is LiquidBlockContainer
        }
        if (!ok) return false
        if (awaitUntil(1_500, 50) { onMainThread { world.getBlockState(pour.target).`is`(Blocks.OBSIDIAN) } }) {
            return true
        }
        // lava didn't touch water, scoop it back right away so it can't spill
        if (onMainThread { world.getFluidState(pour.target).isSource && Hazards.isLava(world, pour.target) } &&
            agent.inventoryOps.equip(BUCKET)
        ) {
            agent.blockInteraction.useBucketAt(BUCKET, Vec3.atCenterOf(pour.target), ClipContext.Fluid.SOURCE_ONLY) {
                it.blockPos == pour.target
            }
        }
        return false
    }

    private suspend fun recoverWater(agent: Agent, world: Level, phase: PortalCastGeometry.WaterPhase) {
        if (!onMainThread { world.getFluidState(phase.waterCell).isSource && Hazards.isWater(world, phase.waterCell) }) return
        if (agent.inventoryOps.countItem(BUCKET) == 0) return
        if (onMainThread { agent.client.player?.blockPosition() } != phase.stand) {
            agent.navigation.preservingFluids { agent.navigation.goTo(phase.stand, 15_000) }
            agent.building.centerOn(phase.stand)
        }
        if (!agent.inventoryOps.equip(BUCKET)) return
        val before = agent.inventoryOps.countItem(WATER_BUCKET)
        for (aim in phase.scoopAims) {
            val ok = agent.blockInteraction.useBucketAt(BUCKET, aim, ClipContext.Fluid.SOURCE_ONLY) {
                it.blockPos == phase.waterCell
            }
            if (ok && awaitUntil(700, 50) { agent.inventoryOps.countItem(WATER_BUCKET) > before }) return
        }
        delay(100)
    }

    private fun pickMoldBlock(agent: Agent, need: Int): Identifier? =
        agent.building.shelterBlocks()
            .firstOrNull { (id, count) ->
                count >= need && BuiltInRegistries.BLOCK.getValue(id).let {
                    it !is LiquidBlockContainer && it !== Blocks.OBSIDIAN
                }
            }?.first

    private fun findSite(agent: Agent, world: Level, origin: BlockPos): Pair<BlockPos, Direction>? {
        val isSolid = { p: BlockPos ->
            val st = world.getBlockState(p)
            st.isFaceSturdy(world, p, Direction.UP) && st.block !is LiquidBlockContainer
        }
        val isAir = { p: BlockPos -> world.getBlockState(p).isAir }
        val isDiggable = { p: BlockPos ->
            val st = world.getBlockState(p)
            st.isAir || (st.fluidState.isEmpty && !agent.blockInteraction.isOwnBlock(p) &&
                st.getDestroySpeed(world, p) in 0f..5f && world.getBlockState(p.above()).block !is FallingBlock)
        }
        val isBurn = { p: BlockPos -> Hazards.isBurnHazard(world, p) }

        for (r in 2..SITE_SEARCH_RADIUS) {
            for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dz)) != r) continue
                val groundY = groundAt(world, origin.x + dx, origin.y, origin.z + dz) ?: continue
                val anchor = BlockPos(origin.x + dx, groundY + 1, origin.z + dz)
                for (front in Direction.Plane.HORIZONTAL) {
                    if (PortalCastGeometry.isSiteValid(anchor, front, isSolid, isDiggable, isAir, isBurn)) {
                        return anchor to front
                    }
                }
            }
        }
        return null
    }

    private fun groundAt(world: Level, x: Int, yAround: Int, z: Int): Int? {
        for (y in yAround + 3 downTo yAround - 4) {
            val pos = BlockPos(x, y, z)
            val state = world.getBlockState(pos)
            if (state.isAir || !state.fluidState.isEmpty) continue
            if (world.getBlockState(pos.above()).isAir) return y
        }
        return null
    }

    private suspend fun ensure(
        agent: Agent,
        id: Identifier,
        count: Int,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): String? {
        val short = count - agent.inventoryOps.countItem(id)
        if (short <= 0) return null
        val r = obtainSub(id, short)
        log += "gather ${id.path} x$short (for the portal): ${r.lineSequence().first().trim()}"
        return if (agent.inventoryOps.countItem(id) >= count) null
        else "need $count ${id.path} for the portal and obtaining more failed: " +
            (r.lineSequence().lastOrNull()?.trim() ?: "")
    }
}
