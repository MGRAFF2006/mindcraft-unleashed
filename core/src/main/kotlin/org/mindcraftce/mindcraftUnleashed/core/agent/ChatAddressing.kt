package org.mindcraftce.mindcraftUnleashed.core.agent

enum class Chattiness(val ignoreAtMost: Double, val brainAtLeast: Double, val maybeHint: String) {
    QUIET(0.35, 0.9, "This message is probably not addressed to you. Stay silent and call wait() unless it " +
        "clearly concerns you."),
    NORMAL(0.15, 0.85, "This message is probably not addressed to you. Reply only if it is natural to join " +
        "in; otherwise call wait()."),
    CHATTY(0.05, 0.7, "This message may not be addressed to you. Join in briefly if you have something " +
        "friendly or useful to add; otherwise call wait().");

    companion object {
        fun parse(value: String?): Chattiness? = entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) }
    }
}

object ChatAddressing {
    enum class PreCheck { ADDRESSED, PROBABLY_NOT, UNKNOWN }
    enum class Route { IGNORE, BRAIN, BRAIN_MAYBE }

    fun preCheck(message: String, botNames: Set<String>, otherPlayers: Set<String>, whisper: Boolean = false): PreCheck {
        if (whisper) return PreCheck.ADDRESSED
        val bots = botNames.filter { it.isNotBlank() }.map { it.lowercase() }.toSet()
        val others = otherPlayers.filter { it.isNotBlank() }.map { it.lowercase() }.filterNot { it in bots }.toSet()
        val first = Regex("[A-Za-z0-9_]+").findAll(message).map { it.value.lowercase() }
            .firstOrNull { it in bots || it in others } ?: return PreCheck.UNKNOWN
        return if (first in bots) PreCheck.ADDRESSED else PreCheck.PROBABLY_NOT
    }

    fun route(pre: PreCheck, addressed: Double?, chattiness: Chattiness): Route = when {
        pre == PreCheck.ADDRESSED -> Route.BRAIN
        addressed != null && addressed <= chattiness.ignoreAtMost -> Route.IGNORE
        pre == PreCheck.PROBABLY_NOT -> if (chattiness == Chattiness.QUIET) Route.IGNORE else Route.BRAIN_MAYBE
        addressed == null || addressed >= chattiness.brainAtLeast -> Route.BRAIN
        else -> Route.BRAIN_MAYBE
    }
}
