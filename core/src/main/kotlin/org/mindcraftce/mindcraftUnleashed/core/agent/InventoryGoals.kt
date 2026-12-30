package org.mindcraftce.mindcraftUnleashed.core.agent

/** Only a registry-confirmed item name is a possession requirement. "Get ready" isn't one. */
internal class InventoryGoals(
    private val known: (String) -> Boolean,
    private val count: (String) -> Int?,
    val enabled: () -> Boolean = { true },
) {
    private val request = Regex("""(?:obtain|get|acquire|keep|carry|collect|gather)\s+(?:(?:a|an|the)\s+)?(?:(\d+)\s+)?(?:minecraft:)?([a-z][a-z0-9_ ]*)""")
    private val generic = setOf("planks", "plank", "logs", "log", "wood", "iron", "gold")

    fun target(description: String): GoalTarget.InventoryItem? {
        val text = description.trim().lowercase().trimEnd('.', '!')
        val (amount, raw) = request.matchEntire(text)?.destructured ?: return null
        val name = raw.trim().replace(' ', '_')
        if (name in generic) return null
        val number = amount.ifEmpty { "1" }.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val id = listOf(name, name.removeSuffix("s"), name.removeSuffix("es")).distinct().map { "minecraft:$it" }.firstOrNull(known)
            ?: return null
        return GoalTarget.InventoryItem(id, number)
    }

    fun missing(target: GoalTarget.InventoryItem): String? {
        val n = count(target.itemId) ?: return "Cannot verify inventory without a live player."
        return if (n >= target.count) null else "Still need ${target.count - n} ${target.itemId.substringAfter(':')} ($n held)."
    }

    fun progress(target: GoalTarget.InventoryItem): String? {
        val n = count(target.itemId) ?: return null
        return "$n/${target.count} ${target.itemId.substringAfter(':').replace('_', ' ')} held"
    }
}

/** Accumulate evidence across rapid deaths until the player has a settled inventory.
 * A completed requirement is at risk only if it was still met just before death. */
internal class DeathHoldings(val root: Goal) {
    private val exposed = mutableSetOf<String>()
    private val before = mutableMapOf<String, Int>()
    private val verifiedSets = mutableSetOf<String>()

    fun observe(items: InventoryGoals, counts: Map<String, Int>, gear: EnchantedGear?) {
        for ((id, count) in counts) before[id] = maxOf(before[id] ?: 0, count)
        fun visit(goal: Goal) {
            val item = items.target(goal.description)
            val set = EnchantedGearGoal.parse(goal.description)
            val held = when {
                item != null -> (counts[item.itemId] ?: 0) >= item.count
                set != null -> set.missing(gear) == null
                else -> false
            }
            if (set != null && held) verifiedSets += goal.id
            if (held || goal.status == GoalStatus.ACTIVE) exposed += goal.id
            goal.subGoals.forEach(::visit)
        }
        visit(root)
    }

    fun lost(goal: Goal, items: InventoryGoals, counts: Map<String, Int>, gear: EnchantedGear?): Boolean {
        if (goal.id !in exposed) return false
        fun decreased(id: String) = (before[id] ?: 0) > (counts[id] ?: 0)
        val set = EnchantedGearGoal.parse(goal.description)
        if (set != null) return set.missing(gear) != null &&
            (goal.id in verifiedSets || before.keys.any { set.includes(it) && decreased(it) })
        val item = items.target(goal.description) ?: return false
        return decreased(item.itemId) && (counts[item.itemId] ?: 0) < item.count
    }
}
