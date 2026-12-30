package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import baritone.api.BaritoneAPI
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

// One stationary alternative on a fresh mine request after a stalled route.
internal object ReachableLog {
    internal data class Face(val side: Direction, val aim: Vec3)
    private data class Target(val pos: BlockPos, val id: Identifier, val face: Face)

    // Leaves can obscure the centre of an overhead log while a side is still exposed.
    internal fun exposedFace(pos: BlockPos, eye: Vec3, reach: Double, visible: (Face) -> Boolean): Face? =
        Direction.entries.map { Face(it, Vec3.atCenterOf(pos).relative(it, 0.499)) }
            .sortedBy { it.aim.distanceToSqr(eye) }
            .firstOrNull { it.aim.distanceToSqr(eye) <= reach * reach && visible(it) }

    suspend fun harvest(agent: Agent, names: List<String>, count: Int): ToolResult? {
        val logs = names.mapNotNull(Identifier::tryParse).filter {
            it.namespace == "minecraft" && it.path.endsWith("_log") && !it.path.startsWith("stripped_")
        }.toSet()
        if (logs.isEmpty() || count <= 0) return null
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        val feet = player.blockPosition()
        val settings = BaritoneAPI.getSettings()
        fun safe() = agent.client.player === player && agent.client.level === world && player.isAlive &&
            player.blockPosition() == feet && player.onGround() && !player.isInWater && !player.isInLava &&
            !player.isOnFire && !agent.navigation.isPathing && settings.allowBreak.value &&
            Direction.entries.none { Hazards.isBurnHazard(world, feet.relative(it)) }
        fun suitable(pos: BlockPos, id: Identifier): Boolean {
            val state = world.getBlockState(pos)
            return BuiltInRegistries.BLOCK.getKey(state.block) == id && !agent.blockInteraction.isOwnBlock(pos) &&
                state.block !in settings.blocksToDisallowBreaking.value && state.block !in settings.blocksToAvoidBreaking.value &&
                world.getBlockState(pos.above()).block !is FallingBlock &&
                Direction.entries.none { Hazards.isBurnHazard(world, pos.relative(it)) } &&
                Direction.entries.any {
                    val leaf = pos.relative(it)
                    world.getBlockState(leaf).`is`(BlockTags.LEAVES) && agent.worldReader.canSee(leaf)
                } &&
                (player.inventory.freeSlot >= 0 || player.inventory.getSlotWithRemainingSpace(state.block.asItem().defaultInstance) >= 0)
        }
        fun visible(pos: BlockPos, face: Face): Boolean {
            val hit = world.clip(ClipContext(player.eyePosition, face.aim, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            return hit.type == HitResult.Type.BLOCK && hit.blockPos == pos && hit.direction == face.side
        }
        val target = onMainThread {
            if (!safe()) return@onMainThread null
            val eye = player.eyePosition
            BlockPos.betweenClosed(feet.offset(-4, 0, -4), feet.offset(4, 5, 4)).asSequence()
                .filter { feet.distManhattan(it) <= 6 }
                .mapNotNull { pos ->
                    val id = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).block)
                    if (id !in logs || !suitable(pos, id)) return@mapNotNull null
                    val face = exposedFace(pos, eye, player.blockInteractionRange()) { visible(pos, it) }
                    face?.let { Target(pos.immutable(), id, it) }
                }.minByOrNull { it.face.aim.distanceToSqr(eye) }
        } ?: return null
        val (pos, id, face) = target
        val before = onMainThread { agent.inventoryOps.countItem(id) }
        val broken = agent.blockInteraction.dig(pos, face.side, timeoutMs = 6_000, aim = face.aim, abortIf = {
            !safe() || !suitable(pos, id) || !visible(pos, face)
        })
        if (!broken) return null
        suspend fun gained() = onMainThread { agent.inventoryOps.countItem(id) - before }
        awaitUntil(1_500, 100) { gained() > 0 }
        return outcome(id.path, gained(), count)
    }

    internal fun outcome(log: String, gained: Int, count: Int): ToolResult {
        val text = "Mined in place and collected $gained of $count $log."
        return when {
            gained >= count -> ToolResult.ok(text)
            gained > 0 -> ToolResult.partial(text, ToolCodes.INCOMPLETE)
            else -> {
                val reason = "Broke a nearby $log but collected none. Check for drops or move to another tree."
                ToolResult.blocked(reason, reason, ToolCodes.NO_TARGET_DROPS)
            }
        }
    }
}
