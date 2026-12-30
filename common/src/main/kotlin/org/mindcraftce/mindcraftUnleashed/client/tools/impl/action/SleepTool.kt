package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.tags.BlockTags
import net.minecraft.tags.ItemTags
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object SleepTool : Tool {
    override val name = "sleep"
    override val description = "Sleep through the night in the nearest bed, placing one from the inventory if none is nearby. Records your new respawn bed anchor."
    override val parameters = emptyList<ToolParameter>()
    override val isAction = true

    private fun nearbyBed(agent: Agent) =
        agent.worldReader.findNearestBlockWhere(32) { it.`is`(BlockTags.BEDS) }

    private fun carriedBed(agent: Agent) =
        agent.client.player?.inventory?.nonEmptyStacks()?.firstOrNull { it.value.`is`(ItemTags.BEDS) }?.value

    // A quick action cancels the worker before execute runs. Check availability without moving.
    internal fun hasBed(agent: Agent): Boolean = carriedBed(agent) != null || nearbyBed(agent) != null

    internal fun canTryBed(agent: Agent): Boolean =
        (carriedBed(agent) != null && placementSites(agent).any()) || nearbyBed(agent) != null

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val player = agent.client.player ?: return "Not connected"

        val time = agent.worldReader.getTimeOfDay() % 24000
        val thundering = agent.client.level?.isThundering == true
        if (!thundering && (time < 12000 || time >= 23000)) {
            return "Can only sleep at night or during a thunderstorm (current time: ${agent.worldReader.getTimeOfDayName()})"
        }

        val hadExistingBed = nearbyBed(agent)
        val placedCarried = hadExistingBed == null
        val bedPos = hadExistingBed
            ?: placeCarriedBed(agent)
            ?: return "No bed within 32 blocks, and no bed in the inventory (or no flat 2-block spot beside you) to place"
        val navResult = agent.navigation.goNear(bedPos, 2)
        if (navResult == PathResult.FAILED || navResult == PathResult.TIMEOUT) {
            return "Could not reach bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z})"
        }

        val prevAnchor = agent.memoryBank.world.respawnAnchor()
        agent.blockInteraction.interact(bedPos)
        if (awaitUntil(3000, intervalMs = 200) { player.isSleeping }) {
            val worldBed = WorldPos(bedPos.x, bedPos.y, bedPos.z, agent.currentDimension())
            val anchor = agent.memoryBank.world.setRespawn(worldBed, "bed")
            val respawnNote = when {
                anchor.isAtHome -> " (respawn anchored at home)"
                prevAnchor?.isAtHome == true && !anchor.isAtHome ->
                    " (NOTE: respawn moved away from home to this field bed; breaking it resets respawn to world spawn until you sleep at home again)"
                placedCarried ->
                    " (placed travel bed; respawn is now here)"
                else -> ""
            }
            return "Sleeping in bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z})$respawnNote"
        }

        return "Interacted with bed at (${bedPos.x}, ${bedPos.y}, ${bedPos.z}) but could not sleep (monsters may be nearby)"
    }

    private suspend fun placeCarriedBed(agent: Agent): BlockPos? {
        val world = agent.client.level ?: return null
        val bed = carriedBed(agent) ?: return null
        for (foot in placementSites(agent)) {
            if (!agent.inventoryOps.equip(bed.itemId)) return null
            // placeBlock aims at the foot so facing puts the head on the 2nd block
            if (agent.blockInteraction.placeBlock(foot) && world.getBlockState(foot).`is`(BlockTags.BEDS)) return foot
        }
        return null
    }

    private fun placementSites(agent: Agent): Sequence<BlockPos> {
        val base = agent.client.player?.blockPosition() ?: return emptySequence()
        val world = agent.client.level ?: return emptySequence()
        fun free(p: BlockPos) = world.getBlockState(p).isAir &&
            world.getBlockState(p.below()).isFaceSturdy(world, p.below(), Direction.UP)
        return Direction.Plane.HORIZONTAL.asSequence().mapNotNull { dir ->
            val foot = base.relative(dir)
            foot.takeIf { free(it) && free(it.relative(dir)) }
        }
    }
}
