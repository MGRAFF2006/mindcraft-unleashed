package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import java.lang.ref.WeakReference

// A pile can contain many entities. Remember the failed approach to the cell, not each stack.
internal class PickupMisses {
    private data class Miss(val from: BlockPos, val until: Long)
    private val cells = mutableMapOf<BlockPos, Miss>()
    private var world = WeakReference<Any>(null)

    @Synchronized
    fun remember(level: Any, target: BlockPos, from: BlockPos, now: Long) {
        if (world.get() !== level) {
            cells.clear()
            world = WeakReference(level)
        }
        cells.values.removeIf { now >= it.until }
        cells[target] = Miss(from, now + 60_000L)
    }

    @Synchronized
    fun avoid(level: Any, target: BlockPos, here: BlockPos, now: Long): Boolean {
        if (world.get() !== level) return false
        val miss = cells[target] ?: return false
        return now < miss.until && here.distSqr(miss.from) < 16.0
    }

    @Synchronized
    fun clear() = cells.clear()
}

// Suppress generic collection near a deliberate toss. A later request for that material still works.
internal class DiscardedPiles {
    // Keep the 90-second site cooldown separate from ignoring a helper's discarded stacks.
    // Vanilla item entities live for 6000 ticks. Allow one second for the server to process the throw.
    private data class Pile(val origin: BlockPos, val id: String, val until: Long, val ignoreUntilTick: Long)
    private var world = WeakReference<Any>(null)
    private val piles = mutableSetOf<Pile>()

    @Synchronized
    fun remember(level: Any, origin: BlockPos, id: String, now: Long, tick: Long, helper: Boolean) {
        if (world.get() !== level) {
            piles.clear()
            world = WeakReference(level)
        }
        piles.removeIf { now >= it.until && tick >= it.ignoreUntilTick }
        piles += Pile(origin, id, now + 90_000L, if (helper) tick + 6020L else Long.MIN_VALUE)
    }

    @Synchronized
    fun near(level: Any, pos: BlockPos, id: String?, now: Long, tick: Long): Boolean =
        world.get() === level && piles.any {
            val recent = now < it.until || (id != null && tick < it.ignoreUntilTick)
            recent && (id == null || it.id == id) && pos.distSqr(it.origin) <= 36.0
        }

    @Synchronized
    fun clear() = piles.clear()
}

internal class PickupRoutes(private val client: Minecraft, private val navigation: Navigation) {
    private val misses = PickupMisses()

    private val piles = DiscardedPiles()

    fun reset() {
        misses.clear()
        piles.clear()
    }

    fun discarded(origin: BlockPos, id: String, helper: Boolean) {
        val level = client.level ?: return
        piles.remember(level, origin, id, System.currentTimeMillis(), level.levelData.gameTime, helper)
    }

    fun recentDump(pos: BlockPos, id: String? = null): Boolean {
        val level = client.level ?: return false
        return piles.near(level, pos, id, System.currentTimeMillis(), level.levelData.gameTime)
    }

    // Called on the client thread by the task, auto-collection and the nearby state snapshot.
    fun canApproach(pos: BlockPos): Boolean {
        val here = client.player?.blockPosition() ?: return false
        val level = client.level ?: return false
        return !misses.avoid(level, pos, here, System.currentTimeMillis()) &&
            navigation.recentBlockHazardAbort(pos, here) == null &&
            hasStandingRoom(level, pos)
    }

    fun missed(pos: BlockPos) {
        val here = client.player?.blockPosition() ?: return
        misses.remember(client.level ?: return, pos, here, System.currentTimeMillis())
    }

    companion object {
        fun hasRoom(player: LocalPlayer, stack: ItemStack) =
            player.inventory.freeSlot >= 0 || player.inventory.getSlotWithRemainingSpace(stack) >= 0


        // Baritone can dig out a goal block. Never send it into solid blocks just to pick up a drop.
        fun hasStandingRoom(level: Level, pos: BlockPos): Boolean {
            val state = level.getBlockState(pos)
            // A drop can share a chest's cell because its lid is below a full block.
            if (state.hasBlockEntity() || dangerous(level, pos) || dangerous(level, pos.below())) return false
            val shape = state.getCollisionShape(level, pos)
            val height = if (shape.isEmpty) 0.0 else shape.max(Direction.Axis.Y)
            return fits(
                height, supported = Hazards.holds(level, pos.below()) || Hazards.isWater(level, pos),
                clearAbove = Hazards.isPassable(level, pos.above()),
                clearHigher = Hazards.isPassable(level, pos.above(2))
            )
        }

        private fun dangerous(level: Level, pos: BlockPos): Boolean {
            val block = level.getBlockState(pos).block
            return Hazards.isBurnHazard(level, pos) || block === Blocks.CAMPFIRE || block === Blocks.SOUL_CAMPFIRE ||
                block === Blocks.MAGMA_BLOCK || block === Blocks.CACTUS || block === Blocks.SWEET_BERRY_BUSH ||
                block === Blocks.POWDER_SNOW || block === Blocks.WITHER_ROSE
        }

        // Carpet or a bottom slab can be the floor, provided a standing player still fits.
        internal fun fits(height: Double, supported: Boolean, clearAbove: Boolean, clearHigher: Boolean): Boolean =
            height < 1.0 && (height > 0.0 || supported) && clearAbove && (height <= 0.2 || clearHigher)
    }
}
