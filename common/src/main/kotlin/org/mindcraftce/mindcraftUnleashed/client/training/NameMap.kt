package org.mindcraftce.mindcraftUnleashed.client.training

import kotlin.random.Random

// swaps real player names for fake ones from usernames.txt when sharing without other players' consent
class NameMap(val mapping: Map<String, String>) {
    private val pattern: Regex? = if (mapping.isEmpty()) {
        null
    } else {
        val joined = mapping.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        Regex("(?<![A-Za-z0-9_])(?:$joined)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
    }
    private val byLower = mapping.mapKeys { it.key.lowercase() }

    fun apply(text: String): String =
        pattern?.replace(text) { byLower[it.value.lowercase()] ?: it.value } ?: text

    companion object {
        val BASE_SET: List<String> by lazy {
            NameMap::class.java.getResourceAsStream("/assets/mindcraft-unleashed/training/usernames.txt")
                ?.use { it.readBytes().toString(Charsets.UTF_8).lines().map(String::trim).filter(String::isNotEmpty) }
                .orEmpty()
        }

        fun build(names: Collection<String>, random: Random = Random.Default, pool: List<String> = BASE_SET): NameMap {
            val real = names.map(String::trim).filter { it.length >= 3 }.distinctBy(String::lowercase)
            val taken = real.map(String::lowercase).toSet()
            val free = pool.filter { it.lowercase() !in taken }.shuffled(random).toMutableList()
            val mapping = linkedMapOf<String, String>()
            real.forEachIndexed { i, name ->
                mapping[name] = free.removeFirstOrNull() ?: "Player${i + 1}"
            }
            return NameMap(mapping)
        }
    }
}
