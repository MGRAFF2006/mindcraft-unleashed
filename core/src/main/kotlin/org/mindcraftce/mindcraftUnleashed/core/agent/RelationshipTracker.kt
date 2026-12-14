package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.int
import org.mindcraftce.mindcraftUnleashed.core.long
import org.mindcraftce.mindcraftUnleashed.core.str
import java.util.concurrent.ConcurrentHashMap

enum class Disposition { STRANGER, ACQUAINTANCE, FRIENDLY, CLOSE_FRIEND, RIVAL, HOSTILE }

@Serializable
data class PlayerRelationship(
    val playerName: String,
    var disposition: Disposition = Disposition.STRANGER,
    var trustLevel: Int = 50,
    val notes: MutableList<String> = mutableListOf(),
    var interactionCount: Int = 0,
    var lastInteraction: Long = System.currentTimeMillis()
) {
    fun toText(): String = buildString {
        append("$disposition (trust: $trustLevel/100)")
        if (notes.isNotEmpty()) append(", notes: ${notes.last()}")
    }
}

class RelationshipTracker {
    private val relationships = ConcurrentHashMap<String, PlayerRelationship>()

    fun getOrCreate(playerName: String): PlayerRelationship =
        relationships.computeIfAbsent(playerName.lowercase()) { PlayerRelationship(playerName = playerName) }

    fun get(playerName: String): PlayerRelationship? = relationships[playerName.lowercase()]

    @Synchronized fun describe(playerName: String): String = getOrCreate(playerName).toText()

    @Synchronized fun recordInteraction(playerName: String) {
        val rel = getOrCreate(playerName)
        rel.interactionCount++
        rel.lastInteraction = System.currentTimeMillis()
        if (rel.disposition == Disposition.STRANGER && rel.interactionCount >= 3) {
            rel.disposition = Disposition.ACQUAINTANCE
        }
    }

    @Synchronized fun adjustTrust(playerName: String, delta: Int, reason: String? = null) {
        val rel = getOrCreate(playerName)
        rel.trustLevel = (rel.trustLevel + delta).coerceIn(0, 100)
        reason?.let { rel.notes.add(it) }
        if (rel.notes.size > 10) rel.notes.removeAt(0)

        rel.disposition = when {
            rel.trustLevel >= 80 -> Disposition.CLOSE_FRIEND
            rel.trustLevel >= 60 -> Disposition.FRIENDLY
            rel.trustLevel >= 40 -> Disposition.ACQUAINTANCE
            rel.trustLevel >= 20 -> Disposition.RIVAL
            else -> Disposition.HOSTILE
        }
    }

    @Synchronized fun clear() = relationships.clear()

    @Synchronized fun toText(): String {
        if (relationships.isEmpty()) return "No known players"
        return relationships.values.joinToString("\n") { "  ${it.playerName}: ${it.toText()}" }
    }

    @Synchronized fun toJson(): JsonObject = buildJsonObject {
        relationships.forEach { (key, rel) ->
            putJsonObject(key) {
                put("playerName", rel.playerName)
                put("disposition", rel.disposition.name)
                put("trustLevel", rel.trustLevel)
                putJsonArray("notes") { rel.notes.forEach { add(it) } }
                put("interactionCount", rel.interactionCount)
                put("lastInteraction", rel.lastInteraction)
            }
        }
    }

    @Synchronized fun loadFromJson(json: JsonObject) {
        relationships.clear()
        json.forEach { (key, value) ->
            val obj = value.jsonObject
            val rel = PlayerRelationship(
                playerName = obj.str("playerName") ?: key,
                disposition = Disposition.entries.firstOrNull { it.name == obj.str("disposition") } ?: Disposition.STRANGER,
                trustLevel = obj.int("trustLevel") ?: 50,
                interactionCount = obj.int("interactionCount") ?: 0,
                lastInteraction = obj.long("lastInteraction") ?: System.currentTimeMillis()
            )
            obj.arr("notes")?.forEach { rel.notes.add(it.jsonPrimitive.content) }
            relationships[key] = rel
        }
    }
}
