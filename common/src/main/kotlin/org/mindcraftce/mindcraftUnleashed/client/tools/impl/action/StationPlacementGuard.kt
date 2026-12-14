package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.fixed
import kotlin.math.sqrt

// blocks duplicate stations or furnaces when an idle one is already nearby (storage containers are always allowed)
object StationPlacementGuard {
    const val RANGE = 16

    private val STORAGE_EXACT = setOf("chest", "trapped_chest", "barrel", "ender_chest")

    private val FURNACES = setOf("furnace", "blast_furnace", "smoker")

    private val SINGLETON_STATIONS = setOf(
        "crafting_table", "smithing_table", "anvil", "chipped_anvil", "damaged_anvil",
        "enchanting_table", "brewing_stand", "loom", "cartography_table",
        "fletching_table", "stonecutter", "grindstone"
    )

    private fun isStorage(path: String) = path in STORAGE_EXACT || path.endsWith("shulker_box")

    fun isStation(blockId: Identifier): Boolean {
        val path = blockId.path
        return path in FURNACES || path in SINGLETON_STATIONS
    }

    fun isMemorable(blockId: Identifier): Boolean {
        val path = blockId.path
        return isStation(blockId) || isStorage(path) || path.endsWith("_bed") ||
            path == "respawn_anchor" || path == "lodestone"
    }

    fun check(agent: Agent, blockId: Identifier): String? {
        val path = blockId.path
        if (isStorage(path)) return null
        val player = agent.client.player ?: return null

        return when (path) {
            in FURNACES -> {
                val idle = agent.worldReader.findNearestBlockWhere(RANGE) { state ->
                    BuiltInRegistries.BLOCK.getKey(state.block) == blockId && !isLit(state)
                } ?: return null
                val dist = sqrt(player.blockPosition().distSqr(idle))
                "There is already an idle (not currently smelting) ${label(blockId)} at " +
                    "(${idle.x}, ${idle.y}, ${idle.z}), ~${dist.fixed(0)} blocks away. Smelt with that " +
                    "one instead of placing another. If you specifically want a second furnace for parallel " +
                    "smelting, call placeBlock again with force=true."
            }
            in SINGLETON_STATIONS -> {
                val existing = agent.worldReader.findNearestBlock(blockId, RANGE) ?: return null
                val dist = sqrt(player.blockPosition().distSqr(existing))
                "There is already a ${label(blockId)} at (${existing.x}, ${existing.y}, ${existing.z}), " +
                    "~${dist.fixed(0)} blocks away. You only need one within reach; go use it " +
                    "instead of placing another. If you really want a second one here, call placeBlock again with force=true."
            }
            else -> null
        }
    }

    private fun isLit(state: BlockState): Boolean =
        state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT)

    private fun label(blockId: Identifier): String = BuiltInRegistries.BLOCK.getValue(blockId).name.string
}
