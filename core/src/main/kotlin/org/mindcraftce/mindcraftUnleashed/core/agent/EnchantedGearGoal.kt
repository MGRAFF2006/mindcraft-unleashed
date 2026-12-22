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
