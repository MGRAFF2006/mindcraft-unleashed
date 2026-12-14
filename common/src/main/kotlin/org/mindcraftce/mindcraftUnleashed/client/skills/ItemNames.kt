package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import java.util.concurrent.ConcurrentHashMap

// resolves item ids, bare paths and localized display names
object ItemNames {
    fun resolve(name: String): Identifier? {
        val raw = name.trim()
        val id = Identifier.tryParse(raw)
        if (id != null && BuiltInRegistries.ITEM.containsKey(id)) return id
        if (id != null && ':' !in raw) pick(id.path, BuiltInRegistries.ITEM.keySet())?.let { return it }
        byDisplayName(raw)?.let { return it }
        return id
    }

    fun pick(path: String, ids: Collection<Identifier>): Identifier? =
        ids.filter { it.path == path }.singleOrNull()

    fun alternatives(id: Identifier): List<Identifier> =
        (BuiltInRegistries.ITEM.keySet().filter { it.path == id.path && it != id }.sortedBy { it.toString() } +
            listOfNotNull(byDisplayName(id.toString())?.takeIf { it != id })).distinct().take(5)

    fun displayName(item: Item): String = runCatching { ItemStack(item).itemName.string }.getOrDefault("")

    fun displayName(id: Identifier): String? = BuiltInRegistries.ITEM.getOptional(id).orElse(null)?.let(::displayName)

    fun displayNameIfDifferent(id: Identifier): String? =
        displayName(id)?.takeIf { it.isNotBlank() && key(it) != key(id.path) }

    fun byDisplayName(name: String): Identifier? = match(name, index())

    // vanilla wins ties when no namespace is given, other ambiguities return null
    fun match(name: String, byKey: Map<String, List<Identifier>>): Identifier? {
        val namespace = name.substringBefore(':', "").takeIf { ':' in name }
        val k = key(name.substringAfter(':'))
        if (k.isEmpty()) return null
        val hits = byKey[k].orEmpty().filter { namespace == null || it.namespace == namespace }
        return hits.singleOrNull() ?: hits.firstOrNull { it.namespace == "minecraft" }.takeIf { hits.size > 1 && namespace == null }
    }

    fun search(query: String): List<Identifier> {
        val q = query.trim().lowercase()
        val k = key(q)
        return BuiltInRegistries.ITEM.keySet().filter { id ->
            q.isEmpty() || id.toString().contains(q) || (k.isNotEmpty() && displayKeys()[id]?.contains(k) == true)
        }
    }

    // lazy because translating every item name takes a few ms
    @Volatile private var byName: Map<String, List<Identifier>>? = null
    @Volatile private var names: Map<Identifier, String>? = null
    private val lock = Any()

    private fun index(): Map<String, List<Identifier>> = byName ?: build().first
    private fun displayKeys(): Map<Identifier, String> = names ?: build().second

    private fun build(): Pair<Map<String, List<Identifier>>, Map<Identifier, String>> = synchronized(lock) {
        byName?.let { return it to names!! }
        val keys = ConcurrentHashMap<Identifier, String>()
        for (id in BuiltInRegistries.ITEM.keySet()) {
            val n = BuiltInRegistries.ITEM.getOptional(id).orElse(null)?.let(::displayName).orEmpty()
            if (n.isNotBlank()) keys[id] = key(n)
        }
        val grouped = keys.entries.groupBy({ it.value }, { it.key })
        byName = grouped
        names = keys
        grouped to keys
    }

    fun reset() = synchronized(lock) {
        byName = null
        names = null
    }

    fun key(s: String): String = s.lowercase().replace(Regex("[_\\-]+"), " ").replace(Regex("[^\\p{L}\\p{N} ]"), "").replace(Regex(" +"), " ").trim()
}
