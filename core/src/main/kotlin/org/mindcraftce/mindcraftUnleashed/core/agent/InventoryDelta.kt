package org.mindcraftce.mindcraftUnleashed.core.agent

import java.util.Locale

internal object InventoryDelta {
    private val EMPTY_MARKERS = setOf("", "empty", "(empty)", "empty inventory")
    private const val DISCONNECTED_MARKER = "not connected"
    private val COUNT_SUFFIX = Regex("""^(.+?)\s+[x×](\d+)$""")
    private val DURABILITY_SUFFIX = Regex("""^(.+?)\s+\(\d+/\d+\)$""")
    private const val MAX_SHOWN = 8

    fun parse(text: String): Map<String, Int> {
        val trimmed = text.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in EMPTY_MARKERS || lower == DISCONNECTED_MARKER) return emptyMap()
        val counts = LinkedHashMap<String, Int>()
        for (raw in splitCommaOutsideQuotes(trimmed)) {
            val entry = raw.trim()
            if (entry.isEmpty()) continue
            val countMatch = COUNT_SUFFIX.matchEntire(entry)
            if (countMatch != null) {
                val item = countMatch.groupValues[1].trim()
                val n = countMatch.groupValues[2].toIntOrNull() ?: 1
                counts[item] = (counts[item] ?: 0) + n
                continue
            }
            val durMatch = DURABILITY_SUFFIX.matchEntire(entry)
            val item = durMatch?.groupValues?.get(1)?.trim() ?: entry
            counts[item] = (counts[item] ?: 0) + 1
        }
        return counts
    }

    fun diff(before: String, after: String): String? {
        if (before == after) return null
        if (before.trim().equals(DISCONNECTED_MARKER, ignoreCase = true) ||
            after.trim().equals(DISCONNECTED_MARKER, ignoreCase = true)) return null
        val prev = parse(before)
        val curr = parse(after)
        val gains = mutableListOf<Pair<String, Int>>()
        val losses = mutableListOf<Pair<String, Int>>()
        for (key in prev.keys + curr.keys) {
            val delta = (curr[key] ?: 0) - (prev[key] ?: 0)
            if (delta > 0) gains += key to delta
            else if (delta < 0) losses += key to delta
        }
        if (gains.isEmpty() && losses.isEmpty()) return null
        gains.sortBy { it.first }
        losses.sortBy { it.first }
        val formatted = gains.map { (k, d) -> "+$d $k" } + losses.map { (k, d) -> "$d $k" }
        val shown = formatted.take(MAX_SHOWN).joinToString(", ")
        val more = if (formatted.size > MAX_SHOWN) " (+${formatted.size - MAX_SHOWN} more)" else ""
        return shown + more
    }

    private fun splitCommaOutsideQuotes(text: String): List<String> {
        val parts = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (c in text) {
            when {
                c == '"' -> {
                    inQuotes = !inQuotes
                    cur.append(c)
                }
                c == ',' && !inQuotes -> {
                    parts += cur.toString()
                    cur.clear()
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) parts += cur.toString()
        return parts
    }
}
