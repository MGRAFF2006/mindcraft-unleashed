package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

// caches opened container contents in WorldMemory, persisted by BotStorage
class ContainerMemory(private val world: WorldMemory = WorldMemory()) {

    data class Entry(
        val pos: BlockPos,
        val counts: Map<Identifier, Int>,
        val recordedMs: Long,
        val dimension: String = WorldPos.OVERWORLD,
        val ownership: ContainerOwnership = ContainerOwnership.UNKNOWN
    )

    fun record(
        pos: BlockPos,
        counts: Map<Identifier, Int>,
        nowMs: Long = System.currentTimeMillis(),
        dimension: String = WorldPos.OVERWORLD,
        blockType: String = "chest",
        ownership: ContainerOwnership? = null,
        ownerName: String? = null,
        label: String = "",
        freeSlots: Int? = null
    ) {
        val raw = counts.filterValues { it > 0 }.mapKeys { (id, _) ->
            if (id.namespace == "minecraft") id.path else id.toString()
        }
        world.recordContainer(
            pos = WorldPos(pos.x, pos.y, pos.z, dimension),
            items = raw,
            blockType = blockType,
            ownership = ownership,
            ownerName = ownerName,
            label = label,
            freeSlots = freeSlots,
            nowMs = nowMs
        )
    }

    fun sourcesFor(
        item: Identifier,
        near: BlockPos,
        maxDist: Int = 64,
        dimension: String = WorldPos.OVERWORLD
    ): List<Entry> {
        val query = if (item.namespace == "minecraft") item.path else item.toString()
        val nearPos = WorldPos(near.x, near.y, near.z, dimension)
        return world.findItemInContainers(query, near = nearPos, maxDist = maxDist.toDouble(), allowOtherPlayers = false)
            .map { (rec, _) -> rec.toEntry() }
    }

    fun forget(pos: BlockPos, dimension: String = WorldPos.OVERWORLD) {
        world.forgetContainer(WorldPos(pos.x, pos.y, pos.z, dimension))
    }

    fun snapshot(): List<Entry> = world.allContainers().map { it.toEntry() }

    fun clear() {
        world.allContainers().forEach { world.forgetContainer(it.pos) }
    }

    fun toJson(): JsonObject = buildJsonObject {
        for (entry in snapshot()) {
            putJsonObject("${entry.pos.x},${entry.pos.y},${entry.pos.z}") {
                put("recordedMs", entry.recordedMs)
                put("dimension", entry.dimension)
                put("ownership", entry.ownership.wire)
                putJsonObject("counts") {
                    entry.counts.forEach { (id, n) -> put(id.toString(), n) }
                }
            }
        }
    }

    fun loadFromJson(json: JsonObject) {
        clear()
        world.importLegacyContainers(json)
    }

    private fun ContainerRecord.toEntry(): Entry = Entry(
        pos = BlockPos(pos.x, pos.y, pos.z),
        counts = items.mapKeys { (k, _) -> Identifier.parse(k) },
        recordedMs = recordedMs,
        dimension = pos.dimension,
        ownership = ownership
    )
}
