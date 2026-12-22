package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.serialization.json.JsonObject
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.KnowledgeCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.MemoryGrade as CoreMemoryGrade
import org.mindcraftce.mindcraftUnleashed.core.agent.PlaceCategory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.arr

class MemoryBank(val world: WorldMemory = WorldMemory()) {
    companion object {
        const val MAX_DEATHS = WorldMemory.MAX_DEATHS
    }

    enum class MemoryGrade { TEMPORARY, PERMANENT }

    data class LocationMemory(
        val pos: BlockPos,
        val grade: MemoryGrade,
        val blockType: String? = null
    )

    data class NoteMemory(
        val value: String,
        val grade: MemoryGrade,
        val anchorPos: BlockPos? = null
    )

    internal val survival = SurvivalMemory()
    val isEmpty: Boolean get() = world.isEmpty && survival.isEmpty

    fun remember(
        name: String,
        pos: BlockPos,
        grade: MemoryGrade = MemoryGrade.PERMANENT,
        blockType: String? = null,
        dimension: String = WorldPos.OVERWORLD,
        category: PlaceCategory? = null,
        description: String = "",
        owner: String? = null
    ) {
        world.rememberPlace(
            name = name,
            pos = WorldPos(pos.x, pos.y, pos.z, dimension),
            category = category,
            grade = grade.toCore(),
            description = description,
            blockType = blockType,
            owner = owner
        )
    }

    fun remember(
        key: String,
        value: String,
        grade: MemoryGrade = MemoryGrade.PERMANENT,
        anchorPos: BlockPos? = null,
        dimension: String = WorldPos.OVERWORLD,
        category: KnowledgeCategory = KnowledgeCategory.GENERAL
    ) {
        world.rememberNote(
            key = key,
            value = value,
            category = category,
            grade = grade.toCore(),
            anchorPos = anchorPos?.let { WorldPos(it.x, it.y, it.z, dimension) }
        )
    }

    fun recall(name: String): BlockPos? = world.recallPlace(name)?.pos?.toBlockPos()
    fun recallInDimension(name: String, dimension: String): BlockPos? =
        world.recallPlace(name)?.takeIf { it.pos.sameDimension(WorldPos(0, 0, 0, dimension)) }?.pos?.toBlockPos()

    fun recallNote(key: String): String? = world.recallNote(key)?.value

    fun forget(name: String) {
        world.forget(name)
    }

    fun allLocations(): Map<String, BlockPos> = world.allPlaces().associate { it.name to it.pos.toBlockPos() }
    fun allNotes(): Map<String, String> = world.allNotes().associate { it.key to it.value }

    fun clear() {
        world.clear()
        survival.load(null)
    }

    fun recordDeath(record: DeathRecord) = world.recordDeath(record)
    fun recentDeaths(): List<DeathRecord> = world.recentDeaths()

    fun evictOutOfRange(currentPos: BlockPos, maxRange: Double = 64.0, dimension: String = WorldPos.OVERWORLD): Int =
        world.evictOutOfRange(WorldPos(currentPos.x, currentPos.y, currentPos.z, dimension), maxRange)

    fun toText(currentPos: WorldPos? = null): String = world.toFullText(currentPos)

    fun toCompactText(currentPos: WorldPos? = null): String = world.toCompactText(currentPos)

    fun toJson(): JsonObject {
        val observations = survival.toJson()
        return if (observations.isEmpty()) world.toJson()
        else JsonObject(world.toJson() + ("observations" to observations))
    }

    fun loadFromJson(json: JsonObject) {
        world.loadFromJson(json)
        survival.load(json.arr("observations"))
    }

    private fun MemoryGrade.toCore(): CoreMemoryGrade = when (this) {
        MemoryGrade.TEMPORARY -> CoreMemoryGrade.TEMPORARY
        MemoryGrade.PERMANENT -> CoreMemoryGrade.PERMANENT
    }

    private fun WorldPos.toBlockPos(): BlockPos = BlockPos(x, y, z)
}
