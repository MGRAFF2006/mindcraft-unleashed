package org.mindcraftce.mindcraftUnleashed.core.agent

/** Only enchanted stacks count. Worn items are keyed by the piece expected in that slot. */
internal data class EnchantedGear(
    val worn: Map<String, String>,
    val carried: Set<String>,
    val survival: Boolean
)

internal class EnchantedGearGoal private constructor(
    val material: String,
    val survival: Boolean,
    val standalone: Boolean
) {
    private fun id(piece: String) = "minecraft:${material}_$piece"

    fun includes(item: String) = (ARMOR + TOOLS).any { id(it) == item }

    fun progress(gear: EnchantedGear, owned: Set<String>): String {
        val held = (ARMOR + TOOLS).count { id(it) in owned }
        val ready = ARMOR.count { gear.worn[it] == id(it) } + TOOLS.count { id(it) in gear.carried }
        return "$held/9 held · $ready/9 enchanted & ready"
    }

    fun missing(gear: EnchantedGear?): String? {
        if (gear == null) return "Cannot verify equipment without a live player."
        val armor = ARMOR.filter { gear.worn[it] != "minecraft:${material}_$it" }
        val tools = TOOLS.filter { "minecraft:${material}_$it" !in gear.carried }
        return buildList {
            if (survival && !gear.survival) add("Play in survival mode.")
            if (armor.isNotEmpty()) add("Equip enchanted $material ${armor.joinToString()}.")
            if (tools.isNotEmpty()) add("Carry enchanted $material ${tools.joinToString()}.")
        }.joinToString(" ").ifEmpty { null }
    }

    // Describe ownership separately from the stricter enchanted and equipped proof.
    fun briefing(gear: EnchantedGear?, owned: Set<String>): String {
        val remaining = missing(gear) ?: return "All nine enchanted pieces verified."
        if (gear == null) return remaining
        val absent = (ARMOR + TOOLS).filter { "minecraft:${material}_$it" !in owned }
        return buildString {
            if (absent.isEmpty()) append("All nine $material pieces owned. Reuse them. ")
            else append("Missing $material pieces to acquire: ${absent.joinToString()}. ")
            append(remaining)
            if (material == "diamond" && "pickaxe" in absent)
                append(" Upgrade pickaxes through wood, stone and iron as needed. Reserve three diamonds for a pickaxe.")
            append(" For enchanting use an existing table or craft one with 4 obsidian, 1 book and 2 diamonds. Check lapis and XP. Use enchant on existing gear.")
        }
    }

    companion object {
        private val ARMOR = listOf("helmet", "chestplate", "leggings", "boots")
        private val TOOLS = listOf("sword", "pickaxe", "axe", "shovel", "hoe")
        private val WHITESPACE = Regex("""\s+""")
        private val REQUEST = Regex(
            """(?:^|\bthen )(?:(?:obtain|get|acquire|equip|progress to) )?(?:a )?""" +
                """(?:full(?:y)?|full set of) enchanted (diamond|netherite) (?:equipment|gear)\b( in survival(?: mode)?)?"""
        )

        fun parse(description: String): EnchantedGearGoal? {
            val text = description.trim().lowercase().replace(WHITESPACE, " ").trimEnd('.', '!')
            val match = REQUEST.find(text) ?: return null
            // A compound objective still needs its other clauses checked before completion.
            return EnchantedGearGoal(match.groupValues[1], match.groups[2] != null, match.value == text)
        }
    }
}
