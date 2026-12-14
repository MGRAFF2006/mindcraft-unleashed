package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import org.mindcraftce.mindcraftUnleashed.client.knowledge.Card
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore

// formats a mod's research cards into a text digest for pack dev
object ResearchDigest {
    fun of(mod: String, version: String, maxChars: Int = 12_000): String {
        val cards = SkillStore.cards(mod, version).sortedBy { it.id }
        if (cards.isEmpty()) return "No cards for $mod $version yet."
        val blocks = cards.filter { it.kind == "block" }
        val items = cards.filter { it.kind != "block" }
        val tried = blocks.filter { it.facts["observed.placed"] != null }
        val menus = tried.filter { it.facts["observed.screen"]?.startsWith("Menu") == true }
        val entities = tried.filter { it.facts["observed.blockEntity"] != null && it !in menus }
        val notPlaced = tried.filter { it.facts["observed.placed"]?.startsWith("no") == true }
        val text = buildString {
            append("Research of $mod $version: ${cards.size} cards, ${blocks.size} blocks (${tried.size} tried in the research world), ${items.size} items.\n")
            if (menus.isNotEmpty()) {
                append("\nBlocks that open a menu (${menus.size}): the menu, its title and its own slots (index and slot class):\n")
                menus.forEach { append("- ${it.id} (${it.name}): ${it.facts["observed.screen"]}\n") }
            } else {
                append("\nNo block opens a menu.\n")
            }
            ModMap.stored(mod, version)?.let { append("\n").append(it.describe()) }
            if (entities.isNotEmpty()) append("\nBlocks with a block entity but no menu (${entities.size}): ${entities.joinToString { it.id.substringAfter(':') }}\n")
            if (notPlaced.isNotEmpty()) append("\nBlocks that cannot stand alone (setblock left nothing): ${notPlaced.joinToString { it.id.substringAfter(':') }}\n")
            val used = items.filter { it.facts["observed.use"] != null }
            val acting = used.filter { c ->
                listOf("observed.use", "observed.useOn").any { k ->
                    c.facts[k]?.let { "nothing visible" !in it && "could not be given" !in it } == true
                }
            }
            if (acting.isNotEmpty()) {
                append("\nItems that do something when used (${acting.size} of ${used.size} used; into the air, then onto stone, in survival):\n")
                // group items with the same result (like colored cable variants)
                acting.groupBy { "air: ${it.facts["observed.use"]}; ${it.facts["observed.useOn"]}" }.entries
                    .sortedWith(compareByDescending<Map.Entry<String, List<Card>>> { it.value.size }.thenBy { it.key })
                    .forEach { (what, cs) ->
                        val who = if (cs.size == 1) "${cs[0].id} (${cs[0].name})"
                        else "${cs.size} items (${cs.take(5).joinToString { it.id.substringAfter(':') }}${if (cs.size > 5) ", ..." else ""})"
                        append("- $who: $what\n")
                    }
            }
            val quiet = (used - acting.toSet()).filter { it.facts["actions"] != null }
            if (quiet.isNotEmpty()) {
                append(
                    "\nItems whose code reacts to use but showed nothing in an empty world (they need a target or setup): " +
                        quiet.joinToString { "${it.id.substringAfter(':')} (${it.facts["actions"]})" } + "\n"
                )
            }
            val made = (blocks + items)
                .mapNotNull { c -> c.facts["madeBy"]?.let { how -> how.substringBefore(" (").trim() to c } }
                .groupBy({ it.first }, { it.second })
            if (made.isNotEmpty()) {
                append("\nHow things are made:\n")
                made.entries.sortedByDescending { it.value.size }.forEach { (how, cs) ->
                    append("- $how: ${cs.size} (${cs.take(8).joinToString { it.id.substringAfter(':') }}${if (cs.size > 8) ", ..." else ""})\n")
                }
            }
            if (items.isNotEmpty()) {
                append("\nItems: ${items.take(80).joinToString { it.id.substringAfter(':') }}${if (items.size > 80) ", ... (${items.size - 80} more)" else ""}\n")
            }
        }
        return if (text.length > maxChars) text.take(maxChars) + "\n... (shortened; ask knowledge(query) or the cards for more)" else text
    }

    // collapses runs of 3+ identical slots into ranges
    fun describeMenu(type: String, title: String?, slots: List<Pair<Int, String>>): String {
        val grouped = mutableListOf<Triple<Int, Int, String>>()
        for ((n, d) in slots.sortedBy { it.first }) {
            val last = grouped.lastOrNull()
            if (last != null && last.third == d && last.second == n - 1) {
                grouped[grouped.lastIndex] = last.copy(second = n)
            } else {
                grouped += Triple(n, n, d)
            }
        }
        val runs = grouped.flatMap { (a, b, d) ->
            if (b - a >= 2) listOf("$a-$b $d") else (a..b).map { "$it $d" }
        }
        return "Menu $type" +
            (title?.let { " \"$it\"" } ?: "") +
            ", ${slots.size} slot${if (slots.size == 1) "" else "s"}" +
            (if (runs.isEmpty()) "" else ": " + runs.joinToString())
    }
}
