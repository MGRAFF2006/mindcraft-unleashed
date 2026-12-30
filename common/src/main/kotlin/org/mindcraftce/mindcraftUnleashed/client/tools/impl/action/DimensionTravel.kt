package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Vec3i
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianTier
import org.mindcraftce.mindcraftUnleashed.client.skills.PortalProtection
import org.mindcraftce.mindcraftUnleashed.client.skills.RequiredDimension
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.PlaceCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import kotlin.math.abs

// portal offsets from the bottom-left inside cell along X
// buildOrder includes 4 scaffold corners so every frame block has something to place against
object PortalGeometry {
    val FRAME: List<Vec3i> = listOf(
        Vec3i(0, -1, 0), Vec3i(1, -1, 0),
        Vec3i(-1, 0, 0), Vec3i(-1, 1, 0), Vec3i(-1, 2, 0),
        Vec3i(2, 0, 0), Vec3i(2, 1, 0), Vec3i(2, 2, 0),
        Vec3i(0, 3, 0), Vec3i(1, 3, 0)
    )

    val CORNERS: List<Vec3i> = listOf(
        Vec3i(-1, -1, 0), Vec3i(2, -1, 0), Vec3i(-1, 3, 0), Vec3i(2, 3, 0)
    )

    val INTERIOR: List<Vec3i> = (0..1).flatMap { x -> (0..2).map { y -> Vec3i(x, y, 0) } }

    val GROUND: List<Vec3i> = listOf(
        Vec3i(0, -2, 0), Vec3i(1, -2, 0), Vec3i(-1, -2, 0), Vec3i(2, -2, 0)
    )

    // bottom-up order where every block has a solid neighbor (true = obsidian, false = scaffold)
    fun buildOrder(anchor: BlockPos): List<Pair<BlockPos, Boolean>> = buildList {
        add(anchor.offset(0, -1, 0) to true)
        add(anchor.offset(1, -1, 0) to true)
        add(anchor.offset(-1, -1, 0) to false)
        add(anchor.offset(2, -1, 0) to false)
        for (y in 0..2) add(anchor.offset(-1, y, 0) to true)
        for (y in 0..2) add(anchor.offset(2, y, 0) to true)
        add(anchor.offset(-1, 3, 0) to false)
        add(anchor.offset(2, 3, 0) to false)
        add(anchor.offset(0, 3, 0) to true)
        add(anchor.offset(1, 3, 0) to true)
    }

    fun interiorPositions(anchor: BlockPos): List<BlockPos> = INTERIOR.map { anchor.offset(it) }

    // clicking the top of either floor block lights the inside cell above it
    fun lightTargets(anchor: BlockPos): List<BlockPos> =
        listOf(anchor.offset(0, -1, 0), anchor.offset(1, -1, 0))

    fun isSiteValid(anchor: BlockPos, isSolid: (BlockPos) -> Boolean, isAir: (BlockPos) -> Boolean): Boolean {
        if (!GROUND.all { isSolid(anchor.offset(it)) }) return false
        if (!(FRAME + CORNERS).all { isAir(anchor.offset(it)) }) return false
        return INTERIOR.all { isAir(anchor.offset(it)) }
    }
}

object DimensionTravel {
    private const val PORTAL_SCAN_RADIUS = 96
    private const val UNLIT_SCAN_RADIUS = 32
    private const val SITE_SEARCH_RADIUS = 8
    private const val WARP_TIMEOUT_MS = 20_000L

    private val PORTAL_BLOCK = Identifier.parse("nether_portal")
    private val OBSIDIAN = Identifier.parse("obsidian")
    private val FLINT_AND_STEEL = Identifier.parse("flint_and_steel")

    fun dimensionOf(world: Level): RequiredDimension? = when (world.dimension()) {
        Level.OVERWORLD -> RequiredDimension.OVERWORLD
        Level.NETHER -> RequiredDimension.NETHER
        Level.END -> RequiredDimension.END
        else -> null
    }

    // returns null on arrival, or a blocker message on failure
    suspend fun travelTo(
        agent: Agent,
        target: RequiredDimension,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String
    ): String? {
        val world = agent.client.level ?: return "Not connected"
        val current = dimensionOf(world)
        if (current == target) return null
        if (target == RequiredDimension.END || current == RequiredDimension.END) {
            return "End travel isn't automated: find the stronghold's end portal (eyes of ender) manually"
        }
        if (!agent.navigation.isAvailable) return "dimension travel needs Baritone"

        var interior = agent.worldReader.findBlocksFast(PORTAL_BLOCK, 4, PORTAL_SCAN_RADIUS)
            .minByOrNull { it.distSqr(agent.client.player?.blockPosition() ?: it) }
        if (interior != null) {
            log += "found an existing portal at (${interior.x}, ${interior.y}, ${interior.z})"
        } else {
            interior = relightNearbyPortal(agent, world, log, obtainSub)
                ?: buildPortal(agent, current, log, obtainSub)
                ?: return lastBuildBlocker
        }

        if (current != null) {
            agent.memoryBank.remember(
                "portal_${current.name.lowercase()}_side",
                interior,
                dimension = agent.currentDimension(),
                category = PlaceCategory.PORTAL
            )
            agent.memoryBank.world.noteStationNearHome("nether_portal", WorldPos(interior.x, interior.y, interior.z, agent.currentDimension()))
        }

        // walk in and stand still, vanilla warps after ~4s (instant only in creative)
        // the world object gets replaced on arrival so read it fresh each time
        val enter = agent.navigation.goTo(interior)
        log += "entering the portal: $enter"
        val arrived = awaitUntil(WARP_TIMEOUT_MS, intervalMs = 250) {
            agent.client.level?.let { dimensionOf(it) } == target
        }
        if (!arrived) {
            return "stood in the portal but the dimension never changed (the portal may be " +
                "unlit/broken, or the server blocks nether travel)"
        }

        // let the new world settle (chunks, position) before pathing
        awaitUntil(10_000) { agent.client.player != null && agent.client.level != null }
        delay(1_500)
        agent.client.player?.blockPosition()?.let { pos ->
            agent.memoryBank.remember(
                "portal_${target.name.lowercase()}_side",
                pos,
                dimension = agent.currentDimension(),
                category = PlaceCategory.PORTAL
            )
            log += "arrived in the ${target.name.lowercase()} at (${pos.x}, ${pos.y}, ${pos.z})"
        }
        return null
    }

    private var lastBuildBlocker: String = "couldn't build a portal"

    private suspend fun relightNearbyPortal(
        agent: Agent,
        world: Level,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): BlockPos? {
        val nearby = agent.worldReader.findBlocksFast(OBSIDIAN, 64, UNLIT_SCAN_RADIUS)
        if (nearby.isEmpty()) return null
        val unlit = onMainThread {
            PortalProtection.findUnlitPortal(
                candidates = nearby,
                isObsidian = { world.getBlockState(it).`is`(Blocks.OBSIDIAN) && agent.worldReader.canSee(it) },
                isAir = { world.getBlockState(it).isAir },
            )
        } ?: return null

        ensure(agent, FLINT_AND_STEEL, 1, log, obtainSub)?.let {
            lastBuildBlocker = it
            return null
        }
        val right = if (unlit.axis == Direction.Axis.X) Direction.EAST else Direction.SOUTH
        val checks = (0 until unlit.floor.size).map { unlit.anchor.relative(right, it) }
        for (floorBlock in unlit.floor) {
            if (!agent.inventoryOps.equip(FLINT_AND_STEEL)) return null
            if (!agent.navigation.isWithinReach(floorBlock, 4.0)) agent.navigation.goNear(floorBlock, 3)
            agent.blockInteraction.interact(floorBlock, face = Direction.UP)
            val lit = awaitUntil(3_000, 100) {
                onMainThread { checks.any { world.getBlockState(it).`is`(Blocks.NETHER_PORTAL) } }
            }
            if (lit) {
                log += "relit an existing portal at (${unlit.anchor.x}, ${unlit.anchor.y}, ${unlit.anchor.z})"
                return unlit.anchor
            }
        }
        return null
    }

    private suspend fun buildPortal(
        agent: Agent,
        current: RequiredDimension?,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String
    ): BlockPos? {
        val world = agent.client.level ?: return fail("Not connected")
        if (current != RequiredDimension.NETHER) {
            val heldObsidian = agent.inventoryOps.countItem(OBSIDIAN)
            if (heldObsidian >= 10) {
                return buildFromObsidian(agent, world, "cobblestone", log, obtainSub)
            }
            val hasDiamondPick = MiningRequirements.check(agent, "obsidian").requiredTool == null
            if (hasDiamondPick && heldObsidian >= 4) {
                ObsidianCasting.mineExistingSafe(
                    agent, 10 - heldObsidian,
                    setOf(ObsidianTier.DRY_SOLID, ObsidianTier.SHALLOW_DROP), log,
                )?.let { return fail(it) }
                if (agent.inventoryOps.countItem(OBSIDIAN) >= 10) {
                    return buildFromObsidian(agent, world, "cobblestone", log, obtainSub)
                }
            }
            val cast = PortalCast.castPortal(agent, log, obtainSub)
            if (cast.anchor != null) return cast.anchor
            if (hasDiamondPick) {
                log += "in-place portal casting skipped (${cast.blocker}); falling back to obsidian frame"
                return buildFromObsidian(agent, world, "cobblestone", log, obtainSub)
            }
            return fail(cast.blocker ?: "couldn't cast a portal")
        }

        return buildFromObsidian(agent, world, "netherrack", log, obtainSub)
    }

    private suspend fun buildFromObsidian(
        agent: Agent,
        world: Level,
        scaffold: String,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String,
    ): BlockPos? {
        ensure(agent, OBSIDIAN, 10, log, obtainSub)?.let { return fail(it) }
        ensure(agent, FLINT_AND_STEEL, 1, log, obtainSub)?.let { return fail(it) }
        ensure(agent, Identifier.parse(scaffold), 4, log, obtainSub)?.let { return fail(it) }

        val anchor = findSite(agent, world)
            ?: return fail("no flat spot within $SITE_SEARCH_RADIUS blocks for a portal frame; " +
                "move to open, level ground")

        for ((pos, isObsidian) in PortalGeometry.buildOrder(anchor)) {
            if (!world.getBlockState(pos).isAir) continue
            val material = if (isObsidian) OBSIDIAN else Identifier.parse(scaffold)
            if (!agent.inventoryOps.equip(material)) return fail("ran out of ${material.path} mid-build")
            if (!agent.navigation.isWithinReach(pos, 4.0)) agent.navigation.goNear(pos, 3)
            if (!agent.blockInteraction.placeBlock(pos)) {
                agent.navigation.goNear(pos, 2)
                agent.inventoryOps.equip(material)
                if (!agent.blockInteraction.placeBlock(pos)) {
                    return fail("couldn't place a frame block at (${pos.x}, ${pos.y}, ${pos.z})")
                }
            }
        }
        log += "portal frame built at (${anchor.x}, ${anchor.y}, ${anchor.z})"

        for (floorBlock in PortalGeometry.lightTargets(anchor)) {
            if (!agent.inventoryOps.equip(FLINT_AND_STEEL)) return fail("lost the flint_and_steel")
            if (!agent.navigation.isWithinReach(floorBlock, 4.0)) agent.navigation.goNear(floorBlock, 3)
            agent.blockInteraction.interact(floorBlock)
            val lit = awaitUntil(3_000) {
                PortalGeometry.interiorPositions(anchor).any {
                    world.getBlockState(it).block === Blocks.NETHER_PORTAL
                }
            }
            if (lit) {
                log += "portal lit"
                return anchor
            }
        }
        return fail("frame built but the portal didn't light (a frame block may be missing or obstructed)")
    }

    private fun fail(reason: String): Nothing? {
        lastBuildBlocker = reason
        return null
    }

    private suspend fun ensure(
        agent: Agent,
        id: Identifier,
        count: Int,
        log: MutableList<String>,
        obtainSub: suspend (Identifier, Int) -> String
    ): String? {
        val short = count - agent.inventoryOps.countItem(id)
        if (short <= 0) return null
        val r = obtainSub(id, short)
        log += "gather ${id.path} x$short (for the portal): ${r.lineSequence().first().trim()}"
        return if (agent.inventoryOps.countItem(id) >= count) null
        else "need $count ${id.path} for the portal and obtaining more failed: " +
            (r.lineSequence().lastOrNull()?.trim() ?: "")
    }

    private fun findSite(agent: Agent, world: Level): BlockPos? {
        val base = agent.client.player?.blockPosition() ?: return null
        fun isSolid(p: BlockPos) = !world.getBlockState(p).isAir && world.getBlockState(p).fluidState.isEmpty
        fun isAir(p: BlockPos) = world.getBlockState(p).isAir
        for (r in 2..SITE_SEARCH_RADIUS) {
            for (dx in -r..r) for (dz in -r..r) {
                if (maxOf(abs(dx), abs(dz)) != r) continue
                val groundY = groundAt(world, base.x + dx, base.y, base.z + dz) ?: continue
                val anchor = BlockPos(base.x + dx, groundY + 2, base.z + dz)
                if (PortalGeometry.isSiteValid(anchor, ::isSolid, ::isAir)) return anchor
            }
        }
        return null
    }

    private fun groundAt(world: Level, x: Int, yAround: Int, z: Int): Int? {
        for (y in yAround + 2 downTo yAround - 4) {
            val pos = BlockPos(x, y, z)
            val state = world.getBlockState(pos)
            if (state.isAir || !state.fluidState.isEmpty) continue
            if (world.getBlockState(pos.above()).isAir) return y
        }
        return null
    }
}

object TravelToDimensionTool : Tool {
    override val name = "travelToDimension"
    override val description = "Travel to the overworld or nether: enters or relights a nearby portal, " +
        "bucket-casts a portal in place from lava + water + flint_and_steel in the overworld (no diamond pickaxe needed), " +
        "or builds from obsidian, then goes through. Remembers the arrival portal as a waypoint. End travel is NOT automated."
    override val parameters = listOf(
        ToolParameter("dimension", "string", "Where to go", enum = listOf("overworld", "nether"))
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val target = when (args.stringArg("dimension")?.lowercase()) {
            "overworld" -> RequiredDimension.OVERWORLD
            "nether" -> RequiredDimension.NETHER
            "end" -> return "End travel isn't automated: find the stronghold's end portal (eyes of ender)"
            else -> return "Unknown dimension: use 'overworld' or 'nether'"
        }
        val log = mutableListOf<String>()
        val blocker = DimensionTravel.travelTo(agent, target, log) { id, n ->
            ObtainTool.execute(agent, mapOf("item" to id.path, "count" to n))
        }
        val steps = if (log.isEmpty()) "" else "\nSteps:\n" + log.joinToString("\n") { "  - $it" }
        return if (blocker == null) "Arrived in the ${target.name.lowercase()}.$steps"
        else "Travel to the ${target.name.lowercase()} failed: $blocker$steps"
    }
}
