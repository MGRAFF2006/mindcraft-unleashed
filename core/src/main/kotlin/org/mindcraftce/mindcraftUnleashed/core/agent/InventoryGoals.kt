package org.mindcraftce.mindcraftUnleashed.core.agent

/** Only a registry-confirmed item name is a possession requirement. "Get ready" isn't one. */
internal class InventoryGoals(
    private val known: (String) -> Boolean,
    private val count: (String) -> Int?,
) {
    private val request = Regex("""(?:obtain|get|acquire|keep|carry|collect|gather)\s+(?:(?:a|an|the)\s+)?(?:(\d+)\s+)?(?:minecraft:)?([a-z][a-z0-9_ ]*)""")

    fun target(description: String): GoalTarget.InventoryItem? {
        val text = description.trim().lowercase().trimEnd('.', '!')
        val (amount, raw) = request.matchEntire(text)?.destructured ?: return null
        val name = raw.trim().replace(' ', '_')
        val target = GoalManager.parseTarget("obtain ${amount.ifEmpty { "1" }} $name") as? GoalTarget.InventoryItem
        return target?.takeIf { it.count > 0 && known(it.itemId) }
    }

    fun held(target: GoalTarget.InventoryItem) = count(target.itemId)

    fun missing(target: GoalTarget.InventoryItem): String? {
        val n = held(target) ?: return "Cannot verify inventory without a live player."
        return if (n >= target.count) null else "Still need ${target.count - n} ${target.itemId.substringAfter(':')} ($n held)."
    }

    fun progress(target: GoalTarget.InventoryItem): String? {
        val n = held(target) ?: return null
        return "$n/${target.count} ${target.itemId.substringAfter(':').replace('_', ' ')} held"
    }
}
