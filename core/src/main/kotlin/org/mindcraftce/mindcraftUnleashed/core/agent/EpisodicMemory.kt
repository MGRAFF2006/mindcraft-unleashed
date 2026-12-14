package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.arr
import java.util.UUID

@Serializable
data class Episode(
    val id: String,
    val timestampMs: Long,
    val tag: String,
    val summary: String,
    val players: List<String> = emptyList(),
    val salience: Int = 3
)

class EpisodicMemory(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {
    private val entries = mutableListOf<Episode>()

    val size: Int
        @Synchronized get() = entries.size

    val isEmpty: Boolean
        @Synchronized get() = entries.isEmpty()

    @Synchronized
    fun record(
        tag: String,
        summary: String,
        players: List<String> = emptyList(),
        salience: Int = 3,
        timestampMs: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString().take(8)
    ): Episode {
        val cleanSummary = summary.replace(Regex("\\s+"), " ").trim().take(MAX_SUMMARY_CHARS)
        require(cleanSummary.isNotEmpty()) { "Episode summary must not be blank" }
        val episode = Episode(
            id = id.trim().ifEmpty { UUID.randomUUID().toString().take(8) },
            timestampMs = timestampMs,
            tag = tag.trim().lowercase().ifEmpty { "general" },
            summary = cleanSummary,
            players = players.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            salience = salience.coerceIn(1, 5)
        )
        entries.add(episode)
        trimLocked()
        return episode
    }

    @Synchronized
    fun recent(limit: Int = 10): List<Episode> {
        if (limit <= 0 || entries.isEmpty()) return emptyList()
        return entries.takeLast(limit)
    }

    @Synchronized
    fun search(query: String, limit: Int = 6): List<Episode> {
        if (limit <= 0 || entries.isEmpty()) return emptyList()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return recent(limit)
        val tokens = trimmed.lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.isNotBlank() }
            .distinct()
        if (tokens.isEmpty()) return emptyList()

        return entries.mapIndexedNotNull { idx, ep ->
            val haystack = buildString {
                append(ep.tag).append(' ')
                append(ep.summary).append(' ')
                append(ep.players.joinToString(" "))
            }.lowercase()
            val hits = tokens.count { it in haystack }
            if (hits == 0) null else Triple(ep, hits, idx)
        }.sortedWith(
            compareByDescending<Triple<Episode, Int, Int>> { it.second == tokens.size }
                .thenByDescending { it.second }
                .thenByDescending { it.first.salience }
                .thenByDescending { it.third }
        ).take(limit).map { it.first }
    }

    @Synchronized
    fun toCompactText(limit: Int = 6): String {
        val list = recent(limit)
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { formatEpisode(it) }
    }

    @Synchronized
    fun toJson(): JsonObject = buildJsonObject {
        putJsonArray("episodes") {
            entries.forEach { add(FileJson.encodeToJsonElement(Episode.serializer(), it)) }
        }
    }

    @Synchronized
    fun loadFromJson(json: JsonObject) {
        entries.clear()
        json.arr("episodes")?.forEach { elem ->
            runCatching {
                val ep = FileJson.decodeFromJsonElement(Episode.serializer(), elem)
                val cleanSummary = ep.summary.replace(Regex("\\s+"), " ").trim().take(MAX_SUMMARY_CHARS)
                if (cleanSummary.isNotEmpty()) {
                    entries.add(
                        ep.copy(
                            tag = ep.tag.trim().lowercase().ifEmpty { "general" },
                            summary = cleanSummary,
                            players = ep.players.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                            salience = ep.salience.coerceIn(1, 5)
                        )
                    )
                }
            }
        }
        trimLocked()
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    private fun trimLocked() {
        val cap = maxEntries.coerceAtLeast(1)
        // protect the newest entries so new events aren't evicted right away when high-salience ones fill the cap
        val protectedRecent = if (cap <= 1) 0 else minOf(PROTECTED_RECENT_ENTRIES, cap / 3).coerceAtLeast(1)
        while (entries.size > cap) {
            val evictEnd = (entries.size - protectedRecent).coerceAtLeast(1)
            var minSalience = Int.MAX_VALUE
            var dropIdx = 0
            for (i in 0 until evictEnd) {
                val s = entries[i].salience
                if (s < minSalience) {
                    minSalience = s
                    dropIdx = i
                }
            }
            entries.removeAt(dropIdx)
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 30
        private const val PROTECTED_RECENT_ENTRIES = 5
        private const val MAX_SUMMARY_CHARS = 240
        private const val MAX_FORMAT_CHARS = 180
        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}_]+")

        fun formatEpisode(ep: Episode): String {
            val who = if (ep.players.isEmpty()) "" else " (with ${ep.players.joinToString()})"
            val text = if (ep.summary.length > MAX_FORMAT_CHARS) ep.summary.take(MAX_FORMAT_CHARS - 1) + "..." else ep.summary
            return "- [${ep.tag}] $text$who"
        }
    }
}
