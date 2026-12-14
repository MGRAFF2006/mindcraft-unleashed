package org.mindcraftce.mindcraftUnleashed.client.world

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property

data class BlockStateInfo(val id: Identifier, val properties: Map<String, String>, val blockEntity: Identifier?) {
    fun describe(): String = buildString {
        append(idString(id))
        if (properties.isNotEmpty()) append(" [").append(properties.entries.joinToString(", ") { "${it.key}=${it.value}" }).append("]")
        blockEntity?.let { append("; block entity ").append(idString(it)) }
    }
}

object BlockStates {
    // call on main thread or on a non-ticking level
    fun read(level: Level, pos: BlockPos): BlockStateInfo {
        val state = level.getBlockState(pos)
        val be = level.getBlockEntity(pos)?.let { BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(it.type) }
        return BlockStateInfo(BuiltInRegistries.BLOCK.getKey(state.block), properties(state), be)
    }

    fun properties(state: BlockState): Map<String, String> =
        state.properties.associate { it.name to valueName(state, it) }

    @Suppress("UNCHECKED_CAST")
    private fun valueName(state: BlockState, property: Property<*>): String {
        val p = property as Property<Comparable<Any>>
        return p.getName(state.getValue(p))
    }
}
