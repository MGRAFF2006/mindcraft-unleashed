package org.mindcraftce.mindcraftUnleashed.client.skills

import baritone.api.schematic.AbstractSchematic
import baritone.api.schematic.FillSchematic
import baritone.api.schematic.ISchematic
import baritone.api.schematic.MaskSchematic
import baritone.api.schematic.ShellSchematic
import baritone.api.schematic.WallsSchematic
import baritone.api.schematic.mask.shape.CylinderMask
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

object Schematics {

    fun blockState(name: String): BlockState? {
        val id = if (name.contains(':')) Identifier.parse(name) else Identifier.fromNamespaceAndPath("minecraft", name)
        if (!BuiltInRegistries.BLOCK.containsKey(id)) return null
        return BuiltInRegistries.BLOCK.getValue(id).defaultBlockState()
    }

    fun box(width: Int, height: Int, length: Int, state: BlockState): ISchematic =
        FillSchematic(width, height, length, state)

    fun walls(width: Int, height: Int, length: Int, state: BlockState): ISchematic =
        WallsSchematic(FillSchematic(width, height, length, state))

    fun shell(width: Int, height: Int, length: Int, state: BlockState): ISchematic =
        ShellSchematic(FillSchematic(width, height, length, state))

    fun floor(width: Int, length: Int, state: BlockState): ISchematic =
        FillSchematic(width, 1, length, state)

    fun cylinder(diameter: Int, height: Int, state: BlockState, filled: Boolean = true): ISchematic =
        MaskSchematic.create(
            FillSchematic(diameter, height, diameter, state),
            CylinderMask(diameter, height, diameter, filled, Direction.Axis.Y)
        )

    fun staircase(width: Int, steps: Int, state: BlockState): ISchematic =
        StaircaseSchematic(width, steps, state)

    // checks against air since we don't know the world at a random origin
    fun requiredMaterials(schematic: ISchematic, approxPlaceable: List<BlockState>): Map<Block, Int> {
        val air = Blocks.AIR.defaultBlockState()
        val counts = LinkedHashMap<Block, Int>()
        for (x in 0 until schematic.widthX()) {
            for (y in 0 until schematic.heightY()) {
                for (z in 0 until schematic.lengthZ()) {
                    if (!schematic.inSchematic(x, y, z, air)) continue
                    val ds = schematic.desiredState(x, y, z, air, approxPlaceable)
                    if (ds.isAir) continue
                    counts[ds.block] = (counts[ds.block] ?: 0) + 1
                }
            }
        }
        return counts
    }

    private class StaircaseSchematic(
        width: Int,
        steps: Int,
        private val state: BlockState
    ) : AbstractSchematic(width, steps, steps) {
        override fun inSchematic(x: Int, y: Int, z: Int, current: BlockState?): Boolean =
            x in 0 until widthX() && z in 0 until lengthZ() && y in 0..z
        override fun desiredState(
            x: Int, y: Int, z: Int, current: BlockState?, approxPlaceable: MutableList<BlockState>?
        ): BlockState = if (y <= z) state else Blocks.AIR.defaultBlockState()
    }
}
