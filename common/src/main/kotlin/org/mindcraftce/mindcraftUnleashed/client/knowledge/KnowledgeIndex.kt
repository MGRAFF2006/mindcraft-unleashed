package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlin.math.ln

data class KnowledgeDoc(
    val id: String,
    val mod: String,
    val title: String,
    val fields: List<Pair<String, Int>>,
    val card: Card? = null,
    val text: String = "",
)

class KnowledgeIndex(val docs: List<KnowledgeDoc>) {
    private val k1 = 1.2
    private val b = 0.75
    private val termFreqs: List<Map<String, Int>> = docs.map { d ->
        val tf = HashMap<String, Int>()
        d.fields.forEach { (text, w) -> tokens(text).forEach { t -> tf.merge(t, w, Int::plus) } }
        tf
    }
    private val lengths = termFreqs.map { it.values.sum().toDouble() }
    private val avgLen = lengths.average().takeIf { !it.isNaN() && it > 0 } ?: 1.0
    private val docFreq: Map<String, Int> = HashMap<String, Int>().also { df -> termFreqs.forEach { tf -> tf.keys.forEach { df.merge(it, 1, Int::plus) } } }

    data class Hit(val doc: KnowledgeDoc, val score: Double)

    fun search(query: String, limit: Int = 5, mod: String? = null): List<Hit> {
        val q = tokens(query).distinct()
        val phrase = Knowledge.norm(query).takeIf { ' ' in it }?.let { " $it " }
        val exact = ID.findAll(query.lowercase()).map { it.value }.toSet()
        val n = docs.size.toDouble()
        val hits = ArrayList<Hit>()
        for (i in docs.indices) {
            val d = docs[i]
            if (mod != null && d.mod != mod) continue
            val tf = termFreqs[i]
            var score = 0.0
            for (t in q) {
                val f = tf[t] ?: continue
                val df = docFreq[t] ?: continue
                val idf = ln(1 + (n - df + 0.5) / (df + 0.5))
                score += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * lengths[i] / avgLen))
            }
            if (d.card != null && d.card.id in exact) score += 100.0
            if (score > 0 && phrase != null && d.card != null && d.card.let { c -> (listOf(c.name) + c.aliases + c.description).any { phrase in " ${Knowledge.norm(it)} " } }) score += PHRASE_BONUS
            if (score > 0) hits += Hit(d, score)
        }
        return hits.sortedByDescending { it.score }.take(limit)
    }

    companion object {
        private val ID = Regex("""[a-z0-9_.-]+:[a-z0-9_/.-]+""")
        private const val PHRASE_BONUS = 3.0
        private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

        fun tokens(text: String): List<String> = text.lowercase().split(SPLIT).filter { it.length >= 2 }.map(::stem)

        private fun stem(t: String) = when {
            t.length > 4 && t.endsWith("ies") -> t.dropLast(3) + "y"
            t.length > 3 && t.endsWith("s") && !t.endsWith("ss") -> t.dropLast(1)
            else -> t
        }

        fun cardDoc(c: Card) = KnowledgeDoc("card:${c.id}", c.mod, c.name, listOf(
            c.name to 4, c.aliases.joinToString(" ") to 2, c.id.replace(':', ' ').replace('_', ' ') to 3,
            c.category.orEmpty() to 1, c.description.joinToString(" ") to 2, c.summary to 1, c.usage.joinToString(" ") to 1,
            c.facts.values.joinToString(" ") to 1,
        ), card = c)

        fun topicDocs(mod: String, source: String, markdown: String): List<KnowledgeDoc> {
            val sections = mutableListOf<Pair<String, StringBuilder>>()
            var title = source
            var body = StringBuilder()
            for (line in markdown.lines()) {
                if (line.startsWith("#")) {
                    if (body.isNotBlank()) sections += title to body
                    title = line.trimStart('#').trim().ifEmpty { source }
                    body = StringBuilder()
                } else body.append(line).append('\n')
            }
            if (body.isNotBlank()) sections += title to body
            return sections.mapIndexed { i, (t, text) ->
                KnowledgeDoc("topic:$source#$i", mod, t, listOf(t to 3, text.toString() to 1), text = text.toString().trim())
            }
        }
    }
}
