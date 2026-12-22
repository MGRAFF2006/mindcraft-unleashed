package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

// The route watcher reports stalls as hazards. Never suggest building in response to a combat or lava abort.
internal suspend fun ToolResult.withCurrentHint(agent: Agent): ToolResult {
    if (code != ToolCodes.BLOCKED || blocker?.startsWith("No new ground") != true) return this
    val hint = onMainThread {
        val player = agent.client.player ?: return@onMainThread null
        val world = agent.client.level ?: return@onMainThread null
        val feet = player.blockPosition()
        if (!agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros ||
            !agent.config.behavior.baritoneAllowPlace || world.dimension() != Level.OVERWORLD ||
            feet.y >= 0 || !player.isInWater || player.isUnderWater || player.isOnFire || player.isInLava)
            return@onMainThread null
        val block = player.inventory.nonEmptyStacks().firstOrNull { (slot, stack) ->
            slot < 36 && stack.itemId.namespace == "minecraft" &&
                stack.itemId.path in setOf("cobblestone", "cobbled_deepslate") && stack.componentsPatch.isEmpty
        }?.value?.itemId?.path ?: return@onMainThread null
        if (BlockPos.betweenClosed(feet.offset(-2, -3, -2), feet.offset(2, 1, 2)).any {
                !world.hasChunkAt(it) || Hazards.isBurnHazard(world, it) || world.getBlockEntity(it) != null
            }) return@onMainThread null

        val floor = currentSupport(feet,
            water = { world.getBlockState(it).`is`(Blocks.WATER) },
            source = { world.getFluidState(it).isSource },
            rock = { world.getBlockState(it).block in setOf(Blocks.STONE, Blocks.DEEPSLATE) }
        ) ?: return@onMainThread null
        val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(floor).add(0.0, 0.499, 0.0), ClipContext.Fluid.NONE)
        if (hit?.blockPos != floor || hit.direction != Direction.UP) return@onMainThread null
        """If safe, plug the nearby current once with useItemOnBlock(item="$block",x=${floor.x},y=${floor.y},z=${floor.z},face="up"). Check footing before moving."""
    } ?: return this
    // Routine handoffs read the blocker, while direct tool calls show the text.
    return copy(text = "$hint $text", blocker = "$hint $blocker")
}

// Bobbing can put the feet just above the flow. Only suggest a single source beside
// shallow water with solid rock under both the swimmer and the proposed placement.
internal fun currentSupport(
    feet: BlockPos, water: (BlockPos) -> Boolean, source: (BlockPos) -> Boolean, rock: (BlockPos) -> Boolean
): BlockPos? {
    val flow = if (water(feet)) feet else feet.below()
    if (!water(flow) || source(flow) || water(flow.above())) return null
    val below = flow.below()
    val shallow = rock(below) || (water(below) && !source(below) && rock(below.below()))
    if (!shallow) return null
    val inlet = Direction.Plane.HORIZONTAL.map { flow.relative(it) }.singleOrNull(water) ?: return null
    if (!source(inlet) || water(inlet.above())) return null
    return inlet.below().takeIf(rock)
}
