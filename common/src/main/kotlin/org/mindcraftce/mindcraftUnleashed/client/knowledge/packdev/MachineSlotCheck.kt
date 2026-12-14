package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef

object MachineSlotCheck {
    private val SLOT = Regex("""(?:^|, )(\d+)(?:-(\d+))? ([\w$]+)(?: \(([^)]*)\))?""")

    fun slots(screen: String): Map<Int, String> = parse(screen).mapValues { it.value.first }

    // "Menu <type> ..., N slots: 0 InputSlot (accepts ...)" -> slot index to (className, acceptsText)
    fun parse(screen: String): Map<Int, Pair<String, String>> {
        if (!screen.startsWith("Menu") || "slots: " !in screen) return emptyMap()
        return SLOT.findAll(screen.substringAfter("slots: ")).flatMap { m ->
            val from = m.groupValues[1].toInt()
            val to = m.groupValues[2].toIntOrNull() ?: from
            (from..to).map { it to (m.groupValues[3] to m.groupValues[4]) }
        }.toMap()
    }

    fun problems(file: String, def: MachineDef, screens: Map<String, String>): List<String> {
        val out = mutableListOf<String>()
        for (block in def.blocks) {
            val screen = screens[block] ?: continue
            val slots = slots(screen)
            if (slots.isEmpty()) continue
            val seen = slots.entries.sortedBy { it.key }.joinToString { "${it.key} ${it.value}" }
            val ins = (def.inputSlots.orEmpty() + def.inputRoles.orEmpty().values).distinct()
            val used = def.inputSlots.orEmpty().map { "inputSlots" to it } +
                def.inputRoles.orEmpty().map { "inputRoles.${it.key}" to it.value } +
                def.outputSlots.orEmpty().map { "outputSlots" to it } +
                listOfNotNull(def.fuelSlot?.let { "fuelSlot" to it })
            used.filter { it.second !in slots }.forEach { (field, n) ->
                out += "$file: $field $n is not a slot of $block's menu; research saw $seen. Machine files use these menu slot numbers."
            }
            val outputs = slots.filterValues { it.contains("Output", true) || it.contains("Result", true) }.keys
            if (outputs.isEmpty()) continue
            def.outputSlots.orEmpty().filter { it in slots && it !in outputs }.forEach {
                out += "$file: outputSlots $it is a ${slots[it]}; $block's output slot is ${outputs.sorted().joinToString()} (research saw $seen)"
            }
            ins.filter { it in outputs }.forEach {
                out += "$file: input slot $it is $block's output slot (${slots[it]})"
            }
            // gaps in slot indices (ae2 upgrades 0-3 and machine 40-43) mean separate slot groups
            val groups = mutableListOf<MutableList<Int>>()
            for (n in slots.keys.sorted()) {
                if (groups.isNotEmpty() && n == groups.last().last() + 1) {
                    groups.last() += n
                } else {
                    groups += mutableListOf(n)
                }
            }
            val home = def.outputSlots.orEmpty()
                .filter { it in outputs }
                .mapNotNull { o -> groups.firstOrNull { o in it } }
                .distinct()
            if (groups.size > 1 && home.size == 1) {
                (ins + listOfNotNull(def.fuelSlot))
                    .filter { it in slots && it !in home.single() }
                    .forEach {
                        out += "$file: slot $it is outside the group of $block's output slot (${home.single().joinToString()}); the menu's other group " +
                            "(${groups.first { g -> it in g }.joinToString()}) is not where the machine works (often upgrade slots). Research saw $seen"
                    }
            }
            val accepts = parse(screen)
            (ins + listOfNotNull(def.fuelSlot))
                .filter { accepts[it]?.second == "accepts nothing" }
                .forEach {
                    out += "$file: slot $it of $block takes no item (research: ${accepts[it]?.first}, accepts nothing); it cannot be an input"
                }
        }
        return out
    }
}
