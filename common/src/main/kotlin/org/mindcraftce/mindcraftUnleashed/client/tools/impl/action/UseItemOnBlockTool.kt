package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.BucketItem
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.AbstractCauldronBlock
import net.minecraft.world.level.block.BucketPickup
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidKind
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidLogistics
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object UseItemOnBlockTool : TypedTool {
    override val name = "useItemOnBlock"
    override val description =
        "Equip an item and right-click it on a block. Use for: bonemeal on crops/grass, " +
        "filling/emptying a bucket on water or lava, flint_and_steel to ignite, planting " +
        "saplings/seeds, placing water/lava, or attaching an item to one side of a block (face: like a part " +
        "that mounts on a cable). Navigates to the block first and says whether the block changed."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to use, like 'bone_meal', 'water_bucket', 'flint_and_steel'"),
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
        ToolParameter("face", "string", "Side of the block to click (default up): up, down, north, south, east, west", required = false,
            enum = listOf("up", "down", "north", "south", "east", "west")),
        ToolParameter("sneak", "boolean", "Sneak while clicking (default false)", required = false),
    )
    override val isAction = true

    private val EMPTY_BUCKET_ID = Identifier.parse("minecraft:bucket")
    private val WATER_BUCKET_ID = Identifier.parse("minecraft:water_bucket")
    private val LAVA_BUCKET_ID = Identifier.parse("minecraft:lava_bucket")

    // empty buckets stack to 16 so scooping shrinks count without changing held item id
    private fun bucketInventoryChanged(agent: Agent, player: LocalPlayer, pre: PreUse): Boolean {
        val heldNow = if (player.mainHandItem.isEmpty) null else player.mainHandItem.itemId
        return heldNow != pre.heldBefore || agent.inventoryOps.countItem(EMPTY_BUCKET_ID) != pre.emptyBefore
    }

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val itemName = args.stringArg("item") ?: run {
            args.stringArg("block")?.let(Identifier::tryParse)?.let { block ->
                PlaceBlockTool.fluidRefusal(agent, block, args, missingItem = true)?.let { return it }
            }
            return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
        }
        val (x, y, z) = args.coordsArg() ?: return ToolResult.failed("Invalid coordinates (need integer x, y, z)", ToolCodes.BAD_ARGS)
        val pos = BlockPos(x, y, z)
        val faceArg = args.stringArg("face")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val face = faceArg?.let { f -> Direction.entries.firstOrNull { it.serializedName == f }
            ?: return ToolResult.failed("Unknown face '$f' (up, down, north, south, east, west)", ToolCodes.BAD_ARGS) }
            ?: Direction.UP

        val itemId = ItemNames.resolve(itemName) ?: return ToolResult.failed("Invalid item id '$itemName'", ToolCodes.BAD_ARGS)
        val resolvedItem = BuiltInRegistries.ITEM.getOptional(itemId).orElse(null)
        val isBucket = resolvedItem is BucketItem
        val isEmptyBucket = resolvedItem === Items.BUCKET
        val isWaterBucket = resolvedItem === Items.WATER_BUCKET

        if (!onMainThread { agent.worldReader.canSee(pos) })
            return ToolResult.failed("Move into sight of the block first.", ToolCodes.UNREACHABLE)
        if (!agent.inventoryOps.equip(itemId)) {
            val emptyHint = if (isBucket && !isEmptyBucket && agent.inventoryOps.countItem(EMPTY_BUCKET_ID) > 0)
                " (you only have an empty 'bucket'; fill it from a fluid source first, or call obtain(\"$itemName\"))"
            else ""
            return ToolResult.failed("No '$itemName' in inventory$emptyHint", ToolCodes.MISSING_ITEM)
        }

        val nav = if (isEmptyBucket && onMainThread { agent.client.level?.let { Hazards.isLava(it, pos) } == true }) {
            ObtainTool.lavaTravelBlocker(agent, Identifier.parse("lava"))?.let { return it }
            val safeSpot = onMainThread { FluidLogistics.findScoopSpotFor(agent, pos, FluidKind.LAVA) }
            if (safeSpot != null) agent.navigation.preservingFluids { agent.navigation.goToOutcome(safeSpot.stand) }
            else agent.navigation.preservingFluids { agent.navigation.goNearOutcome(pos, 2) }
        } else {
            agent.navigation.goNearOutcome(pos, 2)
        }
        if (nav.result == PathResult.CANCELLED && nav.cause?.kind == StopKind.HAZARD) {
            return ToolResult.cancelled("Stopped before using $itemName at ($x, $y, $z): ${nav.cause.detail}. Move away from the hazard first.")
        }

        val world = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val beside = pos.relative(face)
        fun observed(cell: BlockPos) =
            if (agent.worldReader.canSee(cell)) BlockStates.read(world, cell).describe() else "out of sight"
        val pre = onMainThread {
            if (!agent.worldReader.canSee(pos)) return@onMainThread null
            val posState = world.getBlockState(pos)
            val besideState = world.getBlockState(beside)
            fun visibleLava(cell: BlockPos) = Hazards.isLava(world, cell) && agent.worldReader.canSee(cell)
            val lavaNearby = visibleLava(pos) || visibleLava(beside) ||
                Direction.entries.any { visibleLava(beside.relative(it)) }
            PreUse(
                posDesc = observed(pos),
                besideDesc = observed(beside),
                posState = posState,
                besideState = besideState,
                posIsAir = posState.isAir,
                posIsFluid = !posState.fluidState.isEmpty,
                posIsLava = Hazards.isLava(world, pos),
                posCanScoop = !posState.fluidState.isEmpty || posState.block is BucketPickup ||
                    posState.block is AbstractCauldronBlock || posState.hasBlockEntity(),
                lavaNearby = lavaNearby,
                heldBefore = if (player.mainHandItem.isEmpty) null else player.mainHandItem.itemId,
                emptyBefore = agent.inventoryOps.countItem(EMPTY_BUCKET_ID),
                waterBefore = agent.inventoryOps.countItem(WATER_BUCKET_ID),
                lavaBefore = agent.inventoryOps.countItem(LAVA_BUCKET_ID),
            )
        } ?: return ToolResult.failed("The block is no longer visible.", ToolCodes.UNREACHABLE)

        if (isBucket) {
            bucketPreCheck(itemName, pos, pre.posDesc, isEmptyBucket, isWaterBucket, pre.posIsAir, pre.posIsFluid, pre.posIsLava, pre.posCanScoop)
                ?.let { return ToolResult.failed(it, ToolCodes.BAD_ARGS) }
        }

        // buckets use Item.use() eye raycast instead of useOn, except cauldrons/block entities
        val ok = if (isBucket && pre.posState.block !is AbstractCauldronBlock && !pre.posState.hasBlockEntity()) {
            // aim near fluid top (0.74) so the rim doesn't clip the ray
            val aim = if (isEmptyBucket && pre.posIsFluid) Vec3(pos.x + 0.5, pos.y + 0.74, pos.z + 0.5)
            else Vec3.atCenterOf(pos).relative(face, 0.5)
            agent.blockInteraction.useHeldItemLookingAt(aim)
        } else {
            agent.blockInteraction.interact(pos, args.boolArg("sneak"), face)
        }
        if (!ok) return ToolResult.failed("Could not reach ($x, $y, $z) to use $itemName", ToolCodes.UNREACHABLE)

        awaitUntil(600, 50) {
            world.getBlockState(pos) !== pre.posState ||
                world.getBlockState(beside) !== pre.besideState ||
                (isBucket && bucketInventoryChanged(agent, player, pre))
        }
        val after = onMainThread {
            val heldAfter = if (player.mainHandItem.isEmpty) null else player.mainHandItem.itemId
            val changed = bucketInventoryChanged(agent, player, pre)
            val acquired = when {
                agent.inventoryOps.countItem(WATER_BUCKET_ID) > pre.waterBefore -> "water_bucket"
                agent.inventoryOps.countItem(LAVA_BUCKET_ID) > pre.lavaBefore -> "lava_bucket"
                heldAfter != null -> idString(heldAfter)
                else -> "empty hand"
            }
            PostUse(
                posDesc = observed(pos),
                besideDesc = observed(beside),
                bucketChanged = changed,
                acquiredLabel = acquired,
            )
        }

        if (isBucket) {
            return formatBucketOutcome(
                itemName = itemName,
                pos = pos,
                beside = beside,
                face = face,
                isEmptyBucket = isEmptyBucket,
                isWaterBucket = isWaterBucket,
                beforePos = pre.posDesc,
                beforeBeside = pre.besideDesc,
                afterPos = after.posDesc,
                afterBeside = after.besideDesc,
                heldChanged = after.bucketChanged,
                heldAfterName = after.acquiredLabel,
                lavaNearby = pre.lavaNearby,
            )
        }

        val used = "Used $itemName on the ${face.serializedName} face of the block at ($x, $y, $z)"
        return ToolResult.ok(when {
            after.posDesc != pre.posDesc -> "$used; it is now ${after.posDesc} (was ${pre.posDesc})"
            after.besideDesc != pre.besideDesc -> "$used; the ${face.serializedName} neighbor (${beside.x}, ${beside.y}, ${beside.z}) is now ${after.besideDesc} (was ${pre.besideDesc})"
            else -> "$used; its block state did not change (a part added to a cable or a machine's contents would not show " +
                "there; check with blockInfo or by opening it)"
        })
    }

    internal fun bucketPreCheck(
        itemName: String,
        pos: BlockPos,
        posDesc: String,
        isEmptyBucket: Boolean,
        isWaterBucket: Boolean,
        posIsAir: Boolean,
        posIsFluid: Boolean,
        posIsLava: Boolean,
        posCanScoop: Boolean,
    ): String? {
        val at = "(${pos.x}, ${pos.y}, ${pos.z})"
        if (isEmptyBucket) {
            if (!posCanScoop) {
                return "Cannot use an empty '$itemName' on $posDesc at $at: an empty bucket only scoops still fluid source blocks " +
                    "(water or lava), not solid blocks or air. Target a fluid source block to fill it, or pass item=\"water_bucket\" if you meant to pour water."
            }
            return null
        }
        if (isWaterBucket && posIsLava) {
            return "Cannot pour $itemName directly onto lava at $at: filled buckets raycast through fluids and require a solid block face, " +
                "and pouring water over a lava pool often turns flowing lava into cobblestone. To get obsidian safely, call obtain(item=\"obsidian\", count=...) instead; " +
                "to pour water manually, target a solid block adjacent to where you want water to flow."
        }
        if (posIsFluid || posIsAir) {
            return "Cannot pour $itemName at $at ($posDesc): filled buckets raycast through air and fluids, so target a solid block face adjacent to where you want the fluid to land."
        }
        return null
    }

    internal fun formatBucketOutcome(
        itemName: String,
        pos: BlockPos,
        beside: BlockPos,
        face: Direction,
        isEmptyBucket: Boolean,
        isWaterBucket: Boolean,
        beforePos: String,
        beforeBeside: String,
        afterPos: String,
        afterBeside: String,
        heldChanged: Boolean,
        heldAfterName: String,
        lavaNearby: Boolean,
    ): ToolResult {
        val at = "(${pos.x}, ${pos.y}, ${pos.z})"
        val besideAt = "(${beside.x}, ${beside.y}, ${beside.z})"
        val obsidianTip = if (isWaterBucket && lavaNearby)
            " For obsidian, call obtain(item=\"obsidian\", count=...) instead of pouring water next to a lava pool."
        else ""

        if (heldChanged) {
            if (isEmptyBucket) {
                val blockNote = if (afterPos != beforePos) " ($beforePos -> $afterPos)" else ""
                return ToolResult.ok("Scooped with $itemName at $at$blockNote; you now hold $heldAfterName.")
            }
            val lead = "Poured $itemName on the ${face.serializedName} face of $at"
            val stateNote = when {
                afterBeside != beforeBeside -> "; the ${face.serializedName} neighbor $besideAt is now $afterBeside (was $beforeBeside), and you now hold $heldAfterName."
                afterPos != beforePos -> "; $at is now $afterPos (was $beforePos), and you now hold $heldAfterName."
                else -> "; you now hold $heldAfterName (the fluid flowed into adjacent space)."
            }
            return ToolResult.ok("$lead$stateNote$obsidianTip")
        }

        if (isEmptyBucket) {
            return ToolResult.failed(
                "Used empty '$itemName' at $at ($beforePos), but the bucket stayed empty: an empty bucket only scoops still fluid source blocks " +
                    "(not flowing fluid or solid blocks). Target a fluid source block, or pass item=\"water_bucket\" if you meant to pour water.",
                ToolCodes.ERROR
            )
        }
        return ToolResult.failed(
            "Tried to pour $itemName on the ${face.serializedName} face of $at ($beforePos), but the bucket is still full: " +
                "line of sight may be blocked, the face may not be clickable from your position, or the target is out of reach.$obsidianTip",
            ToolCodes.ERROR
        )
    }

    private data class PreUse(
        val posDesc: String,
        val besideDesc: String,
        val posState: BlockState,
        val besideState: BlockState,
        val posIsAir: Boolean,
        val posIsFluid: Boolean,
        val posIsLava: Boolean,
        val posCanScoop: Boolean,
        val lavaNearby: Boolean,
        val heldBefore: Identifier?,
        val emptyBefore: Int,
        val waterBefore: Int,
        val lavaBefore: Int,
    )

    private data class PostUse(
        val posDesc: String,
        val besideDesc: String,
        val bucketChanged: Boolean,
        val acquiredLabel: String,
    )
}
