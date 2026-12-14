package org.mindcraftce.mindcraftUnleashed.core.agent

object Objectives {
    private val FILLER = setOf(
        "the", "and", "for", "some", "with", "from", "into", "then", "your", "you", "near", "nearby",
        "more", "all", "until", "now", "back", "again"
    )

    private fun words(s: String) =
        s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 && it !in FILLER }

    fun nearIdentical(a: String, b: String): Boolean {
        val wa = words(a)
        val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty() || wa.first() != wb.first()) return false
        return wa.toSet().intersect(wb.toSet()).size.toDouble() / minOf(wa.toSet().size, wb.toSet().size) >= 0.6
    }
}
