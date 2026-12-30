package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.BucketItem
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.agent.MemoryBank
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.PlaceCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacedBlocks
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacementCells
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import kotlin.math.sqrt
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldMemory

object PlaceBlockTool : TypedTool {
    override val name = "placeBlock"
    override val description = "Place a block from your inventory. Without x/y/z it goes in the nearest free spot " +
        "beside you (stepping out of a pit if needed) and the reply says where; with x/y/z it goes exactly there"
    override val parameters = listOf(
        ToolParameter("block", "string", "Block type to place, like 'cobblestone'"),
        ToolParameter("x", "integer", "X coordinate (omit x, y and z to place beside you)", required = false),
        ToolParameter("y", "integer", "Y coordinate", required = false),
        ToolParameter("z", "integer", "Z coordinate", required = false),
        ToolParameter("force", "boolean", "Place even if a crafting station or idle furnace already exists within 16 blocks (skips the 'use the existing one' guard)", required = false),
        ToolParameter("breakPlaced", "boolean", "Replace a block you placed yourself that occupies the target (default false)", required = false),
    )
    override val isAction = true

    private val OBSIDIAN = Identifier.parse("obsidian")
    private val LAVA = Identifier.parse("lava")

    // A worker can confuse the target fluid with the item to hold. Never infer a pour from either.
    internal suspend fun fluidRefusal(
        agent: Agent, id: Identifier, args: Map<String, Any?>, missingItem: Boolean = false,
    ): ToolResult? {
        if (id != OBSIDIAN && fluidBucket(id) == null) return null
        return onMainThread {
            if (!agent.inventoryOps.privateSurvivalHelper() || !agent.config.behavior.fastMacros) return@onMainThread null
            val world = agent.client.level ?: return@onMainThread null
            val target = args.coordsArg()?.let { (x, y, z) -> BlockPos(x, y, z) }
                ?.takeIf { world.isLoaded(it) && agent.worldReader.canSee(it) }
                ?.let { BuiltInRegistries.BLOCK.getKey(world.getBlockState(it).block) }
            fluidAdvice(id, target, missingItem, agent.inventoryOps::countItem) {
                ObtainTool.helperTripBlocker(agent)
            }
        }
    }

    private fun fluidBucket(id: Identifier): Identifier? {
        if (id.namespace != Identifier.DEFAULT_NAMESPACE) return null
        return when (id.path) {
            "water", "water_bucket" -> Identifier.parse("water_bucket")
            "lava", "lava_bucket" -> Identifier.parse("lava_bucket")
            else -> null
        }
    }

    internal fun fluidAdvice(
        id: Identifier, target: Identifier?, missingItem: Boolean,
        count: (Identifier) -> Int, tripBlocker: () -> String?,
    ): ToolResult? {
        val bucket = fluidBucket(id)
        val issue = when {
            id == OBSIDIAN && target == LAVA && !missingItem ->
                "Lava cannot be dug out. Placing obsidian spends a block from your inventory."
            bucket == null -> return null
            missingItem -> "useItemOnBlock needs an item ID in the item field. Specify the target with x, y, z."
            count(bucket) > 0 -> "You have ${bucket.path}. placeBlock cannot pour fluids."
            else -> "placeBlock cannot pour fluids. Pouring requires ${bucket.path}."
        }
        val next = when {
            target != null && ObtainTool.lavaDestination(target) -> {
                tripBlocker()?.let { return ToolResult.blocked("$issue $it", it, ToolCodes.BLOCKED) }
                val total = ObtainTool.obsidianTarget(count(OBSIDIAN), 1)
                "For one more obsidian, use obtain(item=\"obsidian\",count=$total). Avoid flooding the pool."
            }
            missingItem -> "To pour, specify a filled bucket and click an adjacent solid block face."
            else -> "Use useItemOnBlock(item=\"${requireNotNull(bucket).path}\",x,y,z,face=...) on an adjacent solid block."
        }
        val warning = if (bucket?.path == "water_bucket" && (target == null || !ObtainTool.lavaDestination(target))) {
            " For obsidian, avoid flooding a lava pool. Use obtain(item=\"obsidian\",count=...) instead."
        } else ""
        return ToolResult.failed("$issue $next$warning", ToolCodes.BAD_ARGS)
    }

    private val TORCH = Identifier.parse("torch")
    private val WALL_TORCH = Identifier.parse("wall_torch")

    // TorchPlaceMode can light a sealed pocket while the worker is deciding what to do.
    // A blind placeNearby retry would dig out a wall to make space for a second torch.
    internal fun shelterLight(feet: BlockPos, shelter: BlockPos?, target: BlockPos?, existing: Identifier): ToolResult? {
        if (feet != shelter || (target != null && target != feet)) return null
        if (existing != TORCH && existing != WALL_TORCH) return null
        return ToolResult.ok("A torch already lights the shelter at (${feet.x}, ${feet.y}, ${feet.z}). No block changed.")
    }

    internal fun existingPlacement(
        pos: BlockPos, requested: Identifier, actual: Identifier, storage: Boolean, own: Boolean, breakPlaced: Boolean,
    ): ToolResult? {
        val at = "(${pos.x}, ${pos.y}, ${pos.z})"
        val bulk = "For floors, walls or shells use build with shape, material, width, height, length and the NW bottom x/y/z."
        return when {
            requested == actual -> ToolResult.ok("Already $requested at $at. No block changed. $bulk")
            storage || own && !breakPlaced -> ToolResult.failed(
                "Preserved ${if (storage) "storage or station access" else "your $actual"} at $at. Pick an empty spot. $bulk",
                if (own) ToolCodes.OWN_BUILD else ToolCodes.PLACE_FAILED
            )
            else -> null
        }
    }

    // vanilla reach is ~4.5, placeBlock() enforces manhattan <= 5
    private const val REACH = 5

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val blockName = args.stringArg("block") ?: return ToolResult.failed("No block type provided", ToolCodes.BAD_ARGS)
        val world = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val blockId = ItemNames.resolve(blockName) ?: return ToolResult.failed("Invalid block id '$blockName'", ToolCodes.BAD_ARGS)
        fluidRefusal(agent, blockId, args)?.let { return it }
        BuiltInRegistries.ITEM.getOptional(blockId).orElse(null)?.let { item ->
            nonBlockRefusal(blockName, blockId.path, isBucket = item is BucketItem, isBlockItem = item is BlockItem)?.let { msg ->
                return ToolResult.failed(msg, ToolCodes.BAD_ARGS)
            }
        }
        val coords = args.coordsArg()
        if (coords == null && listOf("x", "y", "z").any { args[it] != null })
            return ToolResult.failed("Invalid coordinates (need integer x, y and z, or omit all three to place beside you)", ToolCodes.BAD_ARGS)

        if (blockId == TORCH && !args.boolArg("force") && !args.boolArg("breakPlaced")) {
            onMainThread {
                if (agent.client.level !== world || agent.client.player !== player || !agent.activeSurvivalHelper()) return@onMainThread null
                val feet = player.blockPosition()
                val shelter = agent.memoryBank.recallInDimension("shelter", agent.currentDimension())
                val target = coords?.let { (x, y, z) -> BlockPos(x, y, z) }
                shelterLight(feet, shelter, target, BuiltInRegistries.BLOCK.getKey(world.getBlockState(feet).block))
            }?.let { return it }
        }

        val assisted = coords != null && onMainThread { agent.buildAssistActive() }
        suspend fun checkTarget(pos: BlockPos): ToolResult? {
            if (agent.fairPlay && !onMainThread { agent.worldReader.canSee(pos) })
                return ToolResult.failed("Move into sight of the placement cell first.", ToolCodes.UNREACHABLE)
            if (!assisted) return null
            return onMainThread {
                if (agent.client.level !== world || agent.client.player !== player || !agent.buildAssistActive())
                    return@onMainThread ToolResult.cancelled("Placement interrupted.")
                if (!world.isLoaded(pos)) return@onMainThread null
                val state = world.getBlockState(pos)
                val storage = state.hasBlockEntity() || SurvivalBuild.blocksAccess(world, pos)
                if (state.isAir && !storage) return@onMainThread null
                existingPlacement(pos, blockId, BuiltInRegistries.BLOCK.getKey(state.block),
                    storage, agent.blockInteraction.isOwnBlock(pos),
                    args.boolArg("breakPlaced"))
            }
        }

        if (coords != null) {
            val pos = BlockPos(coords.first, coords.second, coords.third)
            checkTarget(pos)?.let { return it }
            if (PlacementCells.overlapsAny(pos, listOf(player.boundingBox))) {
                val feet = player.blockPosition()
                return ToolResult.failed("Can't place $blockName at (${pos.x}, ${pos.y}, ${pos.z}): that is where you are standing " +
                    "(your feet are at (${feet.x}, ${feet.y}, ${feet.z}), your head one above). Pick a cell beside you, " +
                    "or omit x, y and z to place it in the nearest free spot.", ToolCodes.BAD_ARGS)
            }
        }

        if (!args.boolArg("force")) StationPlacementGuard.check(agent, blockId)?.let { return ToolResult.failed(it, ToolCodes.STATION_EXISTS) }

        if (!agent.inventoryOps.equip(blockId)) {
            return ToolResult.failed("No '$blockName' in inventory to place. Check your items or craft/obtain it first.", ToolCodes.MISSING_ITEM)
        }

        if (coords == null) {
            val landed = agent.building.placeNearby(blockId)
                ?: return ToolResult.failed("Couldn't place $blockName beside you: no free spot (air with solid ground under it, clear of " +
                    "you and other mobs) and digging a side pocket or pillaring up didn't open one. Move onto open, solid ground and try again.",
                    ToolCodes.PLACE_FAILED)
            rememberPlacement(agent, blockId, landed)
            return ToolResult.ok("Placed $blockName at (${landed.x}, ${landed.y}, ${landed.z}), the nearest free spot beside you")
        }
        val (x, y, z) = coords
        val pos = BlockPos(x, y, z)

        val nav = agent.navigation.goNearOutcome(pos, 2)
        if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            return ToolResult.cancelled("Could not place $blockName at ($x, $y, $z): ${nav.cause.detail}. Move away from the hazard first.")
        }
        val navResult = nav.result
        val pp = player.blockPosition()
        val manhattan = pp.distManhattan(pos)
        val dist = sqrt(pp.distSqr(pos))
        val reason = if (manhattan > REACH) when (navResult) {
            PathResult.SUCCESS -> null
            PathResult.TIMEOUT -> "pathfinding timed out"
            PathResult.FAILED -> "no path to the target could be found"
            PathResult.CANCELLED -> "navigation was interrupted (another action may have taken over)"
            PathResult.TOO_FAR -> "target is beyond the travel limit"
            PathResult.NO_BARITONE -> "Baritone navigation is unavailable"
        } else null

        if (reason != null) {
            return ToolResult.ofPath(navResult, buildString {
                append("Could not place $blockName at ($x, $y, $z): $reason. ")
                append("You are at (${pp.x}, ${pp.y}, ${pp.z}), ~${dist.fixed(0)} blocks away (need to be within $REACH). ")
                when {
                    dist > 64 ->
                        append("That target is far away; travel closer first (like goToBlock near it) before placing.")
                    else ->
                        append("The target may be enclosed, unsupported, or floating in air. " +
                            "To place a block right next to you, use coordinates adjacent to your feet such as " +
                            "(${pp.x + 1}, ${pp.y}, ${pp.z}), (${pp.x}, ${pp.y}, ${pp.z + 1}), or (${pp.x}, ${pp.y - 1}, ${pp.z}), " +
                            "and make sure there is a solid block beside or beneath that spot to place against.")
                }
            })
        }

        // Walking can load the target chunk or change its occupant.
        checkTarget(pos)?.let { return it }
        val isStation = StationPlacementGuard.isStation(blockId)

        // clear what's in the target, a station can still use a neighbor if it won't clear
        val occupant = world.getBlockState(pos)
        if (!occupant.isAir) {
            // Travel can load the target chunk or allow lava to flow into the cell.
            if (blockId == OBSIDIAN) fluidRefusal(agent, blockId, args)?.let { return it }
            if (!args.boolArg("breakPlaced") && agent.blockInteraction.isOwnBlock(pos))
                return ToolResult.failed(PlacedBlocks.refusal("the target ($x, $y, $z) holds ${occupant.block.name.string}, which was"), ToolCodes.OWN_BUILD)
            val broken = agent.blockInteraction.dig(pos)
            if (!broken && !isStation) {
                val label = occupant.block.name.string
                return ToolResult.failed("The target ($x, $y, $z) is occupied by $label and couldn't be cleared. " +
                    "Pick an empty location, or break the existing block first.", ToolCodes.PLACE_FAILED)
            }
        }

        if (isStation) {
            val landed = agent.blockInteraction.placeWithNeighbourFallback(pos)
            return when {
                landed == null -> ToolResult.failed(
                    "Couldn't place $blockName at or next to ($x, $y, $z): placing does not work here. " +
                        "The spot and its neighbors are all blocked, unsupported, or open air. " +
                        "Move onto clear, solid ground and try again.", ToolCodes.PLACE_FAILED)
                landed == pos -> {
                    rememberPlacement(agent, blockId, pos)
                    ToolResult.ok("Placed $blockName at ($x, $y, $z)")
                }
                else -> {
                    rememberPlacement(agent, blockId, landed)
                    ToolResult.ok("Couldn't place $blockName exactly at ($x, $y, $z) (blocked/unsupported), so placed it " +
                        "at the nearest free neighbor (${landed.x}, ${landed.y}, ${landed.z}) instead.")
                }
            }
        }

        val hasSurface = Direction.entries.any {
            val s = world.getBlockState(pos.relative(it))
            !s.isAir && s.fluidState.isEmpty
        }
        if (!hasSurface) {
            return ToolResult.failed("Cannot place $blockName at ($x, $y, $z): the spot is floating in air with no adjacent block to place against. " +
                "Place it next to or on top of an existing block, or build a support block first.", ToolCodes.PLACE_FAILED)
        }

        val success = agent.blockInteraction.placeBlock(pos)
        val placed = !world.getBlockState(pos).isAir
        if (success && placed) {
            rememberPlacement(agent, blockId, pos)
            return ToolResult.ok("Placed $blockName at ($x, $y, $z)")
        }

        val nowDist = player.blockPosition().distManhattan(pos)
        return ToolResult.failed("Tried to place $blockName at ($x, $y, $z) but it didn't appear. " +
            "Likely causes: out of reach (you are $nowDist blocks away, need <= $REACH), the placement face was obstructed, " +
            "or you couldn't aim at a clickable surface. Move directly adjacent to the spot and retry.", ToolCodes.PLACE_FAILED)
    }

    private suspend fun rememberPlacement(agent: Agent, blockId: Identifier, pos: BlockPos) {
        if (!StationPlacementGuard.isMemorable(blockId)) return
        val type = blockId.path
        val dim = agent.currentDimension()
        val worldPos = WorldPos(pos.x, pos.y, pos.z, dim)
        val home = agent.memoryBank.world.home()
        val nearHome = home != null && home.pos.sameDimension(worldPos) && home.pos.horizontalDist(worldPos) <= WorldMemory.HOME_RADIUS
        if (type in setOf("chest", "trapped_chest", "barrel", "ender_chest") || type.endsWith("shulker_box")) {
            agent.containerMemory.record(
                pos = pos,
                counts = emptyMap(),
                dimension = dim,
                blockType = type,
                ownership = ContainerOwnership.OWN,
                freeSlots = 27
            )
            if (blockId.toString() == "minecraft:chest") onMainThread {
                agent.expeditionBank.noteOwnership(agent, pos, ContainerOwnership.OWN)
            }
        }
        agent.memoryBank.world.noteStationNearHome(type, worldPos)
        val grade = if (nearHome || type in setOf("chest", "barrel", "respawn_anchor", "lodestone")) {
            MemoryBank.MemoryGrade.PERMANENT
        } else {
            MemoryBank.MemoryGrade.TEMPORARY
        }
        val category = when {
            type in setOf("chest", "trapped_chest", "barrel") || type.endsWith("shulker_box") -> PlaceCategory.CHEST
            else -> PlaceCategory.WAYPOINT
        }
        agent.memoryBank.remember("placed_${type}_${pos.x}_${pos.y}_${pos.z}", pos, grade, type, dimension = dim, category = category, owner = "self")
    }

    internal fun nonBlockRefusal(blockName: String, itemPath: String, isBucket: Boolean, isBlockItem: Boolean): String? = when {
        isBucket && itemPath == "bucket" ->
            "'$blockName' is an empty bucket, not a placeable block. Use useItemOnBlock(item=\"bucket\", x, y, z) on a water or lava source block to scoop fluid, or obtain(\"water_bucket\") / obtain(\"lava_bucket\")."
        isBucket && itemPath == "water_bucket" ->
            "'$blockName' is a fluid bucket, not a placeable block. Use useItemOnBlock(item=\"water_bucket\", x, y, z, face=...) against a solid block to pour water; to make obsidian, call obtain(item=\"obsidian\", count=...) instead of flooding a lava pool."
        isBucket ->
            "'$blockName' is a fluid bucket, not a placeable block. Use useItemOnBlock(item=\"$blockName\", x, y, z, face=...) against a solid block to pour it."
        !isBlockItem ->
            "'$blockName' is an item, not a placeable block. Use useItemOnBlock to use it on a block, or pick a placeable block from your inventory."
        else -> null
    }
}
