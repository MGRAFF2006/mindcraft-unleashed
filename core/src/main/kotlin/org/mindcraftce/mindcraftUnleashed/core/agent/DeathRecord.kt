package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.Serializable

@Serializable
data class DeathRecord(
    val at: Long,
    val cause: String,
    val killer: String? = null,
    val killerType: String? = null,
    val killedByMob: Boolean = false,
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String,
    val timeOfDay: Long,
    val doing: String? = null,
    val itemsLost: Map<String, Int> = emptyMap(),
) {
    fun distanceTo(ox: Int, oy: Int, oz: Int): Double {
        val dx = (x - ox).toDouble()
        val dy = (y - oy).toDouble()
        val dz = (z - oz).toDouble()
        return Math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun describe(now: Long): String = buildString {
        append("${(now - at).coerceAtLeast(0) / 1000}s ago: $cause at ($x, $y, $z) in $dimension, time ${timeOfDay % 24000}")
        doing?.let { append(", while: $it") }
        append(", lost: ").append(formatItems(itemsLost))
    }

    companion object {
        fun formatItems(items: Map<String, Int>): String =
            items.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.value} ${it.key}" }.ifEmpty { "nothing" }
    }
}

data class DeathArg(val text: String, val entityType: String? = null, val uuid: String? = null)

data class ParsedDeath(val cause: String, val killer: String? = null, val killerType: String? = null) {
    fun killedByMob(onlinePlayers: Set<String>): Boolean = when {
        killerType != null -> killerType != "player"
        killer != null -> killer !in onlinePlayers
        else -> false
    }
}

object DeathMessages {
    // non-entity causes vanilla puts in the killer slot
    private val NOT_KILLERS = setOf("lightning", "magic", "even more magic", "[Intentional Game Design]")

    private val TEXT_KILLER = Regex("(?: by| whilst fighting| whilst trying to escape| to escape) (.+?)(?: using .+)?$")

    fun fromTranslation(key: String, text: String, args: List<DeathArg>, selfNames: Set<String>, selfUuid: String?): ParsedDeath? {
        if (!key.startsWith("death.")) return null
        val victim = args.firstOrNull() ?: return null
        val isSelf = if (victim.uuid != null && selfUuid != null) victim.uuid == selfUuid else victim.text in selfNames
        if (!isSelf) return null
        val killerArg = args.getOrNull(1)?.takeIf { it.entityType != null || (it.text.isNotBlank() && it.text !in NOT_KILLERS) }
        return ParsedDeath(text.trim(), killerArg?.text, killerArg?.entityType)
    }

    fun fromText(line: String, selfNames: Set<String>): ParsedDeath? {
        val text = line.trim()
        val name = selfNames.firstOrNull { text.startsWith("$it ") } ?: return null
        val rest = text.removePrefix(name).trim()
        if (!DEATH_VERBS.any { rest.startsWith(it) }) return null
        val killer = TEXT_KILLER.find(rest)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it !in NOT_KILLERS }
        return ParsedDeath(text, killer)
    }

    // vanilla english death prefixes so we don't match normal chat
    private val DEATH_VERBS = listOf(
        "was ", "died", "drowned", "experienced kinetic energy", "blew up", "hit the ground", "fell ",
        "burned", "went up in flames", "walked into", "tried to swim", "discovered the floor", "suffocated",
        "starved", "froze", "left the confines", "didn't want to live", "withered", "went off with a bang",
        "walked on danger zone",
    )
}
