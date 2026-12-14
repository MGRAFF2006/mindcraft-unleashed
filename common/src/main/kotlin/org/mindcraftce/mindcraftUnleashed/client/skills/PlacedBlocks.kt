package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos

// blocks placed this session so mining/clearing doesn't break the bot's own builds
// block entities also match within entityRadius of earlier placements of the same id
class PlacedBlocks(private val capacity: Int = 4096, private val entityRadius: Int = 24) {
    private val cells = LinkedHashMap<Long, String>()
    private val entityPlacements = HashMap<String, ArrayDeque<BlockPos>>()

    @Synchronized
    fun record(pos: BlockPos, blockId: String, hasBlockEntity: Boolean) {
        val key = pos.asLong()
        cells.remove(key)
        cells[key] = blockId
        while (cells.size > capacity) cells.remove(cells.keys.first())
        if (hasBlockEntity) entityPlacements.getOrPut(blockId) { ArrayDeque() }.apply {
            remove(pos)
            addLast(pos.immutable())
            while (size > MAX_ENTITY_PLACEMENTS) removeFirst()
        }
    }

    @Synchronized
    fun isOwn(pos: BlockPos, blockId: String, hasBlockEntity: Boolean): Boolean {
        if (cells[pos.asLong()] == blockId) return true
        if (!hasBlockEntity) return false
        val r = entityRadius
        return entityPlacements[blockId]?.any { p ->
            Math.abs(p.x - pos.x) <= r && Math.abs(p.y - pos.y) <= r && Math.abs(p.z - pos.z) <= r
        } == true
    }

    @Synchronized
    fun forget(pos: BlockPos) {
        cells.remove(pos.asLong())
    }

    @Synchronized
    fun clear() {
        cells.clear()
        entityPlacements.clear()
    }

    @get:Synchronized
    val size: Int get() = cells.size

    companion object {
        private const val MAX_ENTITY_PLACEMENTS = 64

        fun refusal(what: String, param: String = "breakPlaced"): String =
            "Refused: $what placed by you this session (part of your build). Breaking your own build is almost never " +
                "what a goal needs: use another spot or leave it standing. Only if the goal really is to remove or move " +
                "it, call again with $param=true."
    }
}
