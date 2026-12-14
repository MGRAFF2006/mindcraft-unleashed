package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class Card(
    val id: String,
    val mod: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val kind: String = "item",
    val category: String? = null,
    val facts: Map<String, String> = emptyMap(),
    val description: List<String> = emptyList(),
    val summary: String = "",
    val usage: List<String> = emptyList(),
    val related: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
    // "facts", "observed" or "written"
    val confidence: String = "facts",
)

@Serializable
data class SkillBundle(
    val mod: String,
    val version: String,
    val created: Long = 0,
    val updated: Long = 0,
    val cards: Int = 0,
    val researched: Int = 0,
    val sources: List<String> = emptyList(),
)

object SkillStore {
    private data class Cached(val mtime: Long, val cards: List<Card>)
    private val cache = ConcurrentHashMap<String, Cached>()

    fun dir(mod: String, version: String): Path = Library.root.resolve("skills").resolve(Library.safe(mod)).resolve(Library.safe(version))

    private fun cardsFile(mod: String, version: String) = dir(mod, version).resolve("cards.jsonl")

    fun cards(mod: String, version: String): List<Card> {
        val f = cardsFile(mod, version)
        if (!f.isRegularFile()) return emptyList()
        val mtime = f.getLastModifiedTime().toMillis()
        val key = "$mod@$version"
        cache[key]?.takeIf { it.mtime == mtime }?.let { return it.cards }
        val cards = f.readLines().mapNotNull { line -> runCatching { LenientJson.decodeFromString(Card.serializer(), line) }.getOrNull() }
        cache[key] = Cached(mtime, cards)
        return cards
    }

    fun bundle(mod: String, version: String): SkillBundle? = dir(mod, version).resolve("bundle.json").takeIf { it.isRegularFile() }
        ?.let { runCatching { LenientJson.decodeFromString(SkillBundle.serializer(), it.readText()) }.getOrNull() }

    fun fingerprint(): List<String> {
        val root = Library.root.resolve("skills")
        if (!root.isDirectory()) return emptyList()
        return Files.walk(root).use { s -> s.filter { it.name == "cards.jsonl" }.map { "$it:${it.getLastModifiedTime().toMillis()}" }.sorted().toList() }
    }

    @Synchronized
    fun save(mod: String, version: String, cards: List<Card>, source: String) {
        val dir = dir(mod, version).also { it.createDirectories() }
        val tmp = dir.resolve("cards.jsonl.tmp")
        tmp.writeText(cards.sortedBy { it.id }.joinToString("\n") { LenientJson.encodeToString(Card.serializer(), it) } + "\n")
        Files.move(tmp, cardsFile(mod, version), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        val now = System.currentTimeMillis()
        val old = bundle(mod, version)
        val b = SkillBundle(mod, version, old?.created ?: now, now, cards.size, cards.count { it.confidence != "facts" },
            ((old?.sources ?: emptyList()) + source).distinct())
        dir.resolve("bundle.json").writeText(FileJson.encodeToString(SkillBundle.serializer(), b))
        cache.remove("$mod@$version")
    }

    @Synchronized
    fun upsert(mod: String, version: String, card: Card, source: String) {
        val all = cards(mod, version).associateBy { it.id }.toMutableMap()
        all[card.id] = merge(all[card.id], card)
        save(mod, version, all.values.toList(), source)
    }

    fun merge(old: Card?, new: Card): Card {
        if (old == null) return new
        val rank = listOf("facts", "observed", "written")
        return new.copy(
            aliases = (old.aliases + new.aliases).distinct(),
            facts = old.facts + new.facts,
            description = (old.description + new.description).distinct(),
            summary = new.summary.ifBlank { old.summary },
            usage = (old.usage + new.usage).distinct(),
            related = (old.related + new.related).distinct(),
            sources = (old.sources + new.sources).distinct(),
            confidence = maxOf(old.confidence, new.confidence, compareBy { rank.indexOf(it) }),
        )
    }

    fun stored(): Map<String, List<String>> {
        val root = Library.root.resolve("skills")
        if (!root.isDirectory()) return emptyMap()
        return root.listDirectoryEntries().filter { it.isDirectory() }.associate { m ->
            m.name to m.listDirectoryEntries().filter { it.resolve("cards.jsonl").isRegularFile() }.map { it.name }.sorted()
        }.filterValues { it.isNotEmpty() }
    }
}
