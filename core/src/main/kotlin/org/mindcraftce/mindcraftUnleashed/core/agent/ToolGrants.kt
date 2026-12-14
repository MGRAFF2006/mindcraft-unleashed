package org.mindcraftce.mindcraftUnleashed.core.agent

class ToolGrants {
    private var directive: TaskDirective? = null
    private val granted = LinkedHashSet<String>()
    private val reasons = mutableListOf<String>()

    @Synchronized
    fun of(d: TaskDirective): Set<String> = if (d === directive) granted.toSet() else emptySet()

    @Synchronized
    fun describe(d: TaskDirective): String? =
        if (d !== directive || reasons.isEmpty()) null else reasons.joinToString("\n")

    @Synchronized
    fun request(d: TaskDirective, names: Collection<String>, reason: String, current: Set<String>, registered: (String) -> Boolean): String {
        if (d !== directive) {
            directive = d
            granted.clear()
            reasons.clear()
        }
        val wanted = names.map(::normalizeToolName).filter { it.isNotBlank() }.distinct()
        val unknown = wanted.filterNot(registered)
        val had = wanted.filter { it in current }
        val brainOnly = wanted.filter { it in BRAIN_ONLY && registered(it) && it !in current }
        val brainOwned = wanted.filter { it in BRAIN_OWNED && registered(it) && it !in current }
        val added = wanted.filter { registered(it) && it !in BRAIN_ONLY && it !in BRAIN_OWNED && it !in current }
        granted += added
        if (added.isNotEmpty()) reasons += "Task self-granted: ${added.joinToString()}, reason: ${reason.ifBlank { "(none given)" }}"
        return buildList {
            if (added.isNotEmpty()) add("Granted: ${added.joinToString()}. Call them in your next reply.")
            if (had.isNotEmpty()) add("Already available: ${had.joinToString()}.")
            if (brainOnly.isNotEmpty()) add("Only the Brain grants ${brainOnly.joinToString()}; if the objective " +
                "really needs it, call taskBlocked(reason=\"need ${brainOnly.first()}: ...\").")
            if (brainOwned.isNotEmpty()) add("The Brain owns ${brainOwned.joinToString()}; call taskDone or taskBlocked instead.")
            if (unknown.isNotEmpty()) add("No such tool: ${unknown.joinToString()}.")
            if (isEmpty()) add("requestTools needs tool names.")
        }.joinToString(" ")
    }

    @Synchronized
    fun clear() {
        directive = null
        granted.clear()
        reasons.clear()
    }

    companion object {
        // dimension travel changes the overall plan so only the brain can grant it
        val BRAIN_ONLY = setOf("travelToDimension")

        // chat and goals belong to the brain in directive mode unless granted
        val BRAIN_OWNED = setOf("chat", "speak", "stop", "setGoal", "addSubGoal", "goalComplete", "goalProgress", "pauseGoal", "resumeGoal")

        fun normalizeToolName(raw: String): String =
            raw.trim().removePrefix("!").substringBefore('(').trim()
    }
}
