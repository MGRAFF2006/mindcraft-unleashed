package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.coroutines.launch
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.slf4j.LoggerFactory

class Knowledge(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftKnowledge")
    @Volatile private var index: KnowledgeIndex? = null
    @Volatile private var key: Any? = null
    @Volatile private var names: List<Pair<String, Card>> = emptyList()
    @Volatile var researching: String? = null
        private set

    private fun loadedVersions(): Map<String, String> =
        runCatching { Platform.INSTANCE.loadedMods().associate { it.id to it.version } }.getOrDefault(emptyMap())

    fun cards(): List<Card> = loadedVersions().flatMap { (mod, v) -> SkillStore.cards(mod, v) }

    @Synchronized
    fun index(): KnowledgeIndex {
        val sources = agent.packs.knowledgeSources()
        val k = SkillStore.fingerprint() to sources.map { it.second to it.third.hashCode() }
        index?.takeIf { key == k }?.let { return it }
        val cards = cards()
        val docs = cards.map(KnowledgeIndex::cardDoc) + sources.flatMap { (mod, src, text) -> KnowledgeIndex.topicDocs(mod, src, text) }
        names = nameList(cards)
        key = k
        return KnowledgeIndex(docs).also { index = it }
    }

    fun answer(query: String, mod: String? = null): String {
        val hits = index().search(query, limit = 6, mod = mod)
        if (hits.isEmpty()) return "Nothing in the mod knowledge matches '$query'" + (mod?.let { " in $it" } ?: "") +
            ". Check names with mods.findItems or the recipe tool; webSearch last."
        val budget = agent.config.knowledge.maxContextChars
        val out = StringBuilder()
        for (h in hits) {
            val text = format(h.doc)
            if (out.isNotEmpty() && out.length + text.length > budget) break
            out.append(text.take(budget)).append("\n\n")
        }
        return out.toString().trim()
    }

    fun format(d: KnowledgeDoc): String = d.card?.let { c ->
        buildString {
            append("${c.name} (${c.id}) [${c.mod}, ${c.confidence}]")
            if (c.summary.isNotBlank()) append("\n").append(c.summary)
            val facts = c.facts.filterKeys { it != "id" }
            if (facts.isNotEmpty()) append("\nFacts: ").append(facts.entries.joinToString("; ") { "${it.key}: ${it.value}" })
            if (c.description.size > 1) append("\nThe mod says: ").append(c.description.drop(1).joinToString(" / "))
            if (c.usage.isNotEmpty()) append("\nUsage: ").append(c.usage.joinToString(" "))
        }
    } ?: "[${d.mod} notes] ${d.title}\n${d.text.take(1500)}"

    fun mentions(message: String): String? {
        if (!agent.config.knowledge.enabled || !agent.config.knowledge.mentions) return null
        index()
        val found = findMentions(names, message)
        if (found.isEmpty()) return null
        return "From the mod knowledge: " + found.joinToString(" | ") { it.summary.take(220) }
    }

    fun researchMissing() {
        if (!agent.config.knowledge.enabled || !agent.config.knowledge.quickResearch) return
        agent.scope.launch {
            for (mod in runCatching { QuickResearch.contentMods() }.getOrDefault(emptyList())) {
                val v = QuickResearch.version(mod) ?: continue
                if (SkillStore.bundle(mod, v) != null) continue
                researching = mod
                runCatching { QuickResearch.run(mod) }.onFailure { logger.warn("Quick research of {} failed: {}", mod, it.toString()) }
            }
            researching = null
        }
    }

    companion object {
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        fun findMentions(names: List<Pair<String, Card>>, message: String, max: Int = 3): List<Card> {
            var text = " ${norm(message)} "
            val found = LinkedHashMap<String, Card>()
            for ((n, c) in names) {
                if (found.size >= max) break
                if (c.id in found || " $n " !in text) continue
                found[c.id] = c
                // mask matched words so shorter overlapping names don't match the same span
                text = text.replace(" $n ", " \u0000 ")
            }
            return found.values.toList()
        }

        fun nameList(cards: List<Card>): List<Pair<String, Card>> =
            cards.flatMap { c -> (listOf(c.name) + c.aliases).map { norm(it) to c } }
                .filter { (n, _) -> n.length >= 4 && (' ' in n || n.length >= 6) }.sortedByDescending { it.first.length }
    }
}
