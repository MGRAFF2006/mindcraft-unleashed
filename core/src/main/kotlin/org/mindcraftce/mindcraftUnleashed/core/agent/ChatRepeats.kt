package org.mindcraftce.mindcraftUnleashed.core.agent

// null target means public chat, intended is the text before rp rewrite
data class Spoken(val target: String?, val intended: String, val sent: String, val at: Long)

object ChatRepeats {
    const val WINDOW_MS = 20_000L
    private const val MIN_OVERLAP = 0.6
    private val STOPWORDS = setOf(
        "the", "and", "you", "your", "for", "that", "this", "with", "now", "are", "was", "all", "just",
        "got", "have", "has", "its", "it's", "i'm", "let", "me", "here", "there", "okay"
    )

    private fun words(s: String) =
        s.lowercase().split(Regex("[^a-z0-9']+")).filter { it.length >= 3 && it !in STOPWORDS }.toSet()

    fun similar(a: String, b: String): Boolean {
        val wa = words(a)
        val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return a.trim().equals(b.trim(), ignoreCase = true)
        return wa.intersect(wb).size.toDouble() / minOf(wa.size, wb.size) >= MIN_OVERLAP
    }
}
