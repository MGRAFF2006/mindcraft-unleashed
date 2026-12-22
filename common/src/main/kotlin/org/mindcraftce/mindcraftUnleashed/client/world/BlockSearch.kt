package org.mindcraftce.mindcraftUnleashed.client.world

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier

// The defaulted block registry resolves unknown identifiers to air. Validate before any search.
internal fun invalidBlock(
    name: String,
    entity: (Identifier) -> Boolean = { BuiltInRegistries.ENTITY_TYPE.containsKey(it) },
    registered: (Identifier) -> Boolean = { BuiltInRegistries.BLOCK.containsKey(it) }
): String? {
    val id = Identifier.tryParse(name)
    if (id != null && registered(id)) return null
    val hint = when (name.removePrefix("minecraft:")) {
        "village" -> "A village is a structure. Look for a bell or village workstations near the surface."
        "book" -> "A book is an item. Craft it from three paper and one leather, or look for a bookshelf."
        else -> if (id != null && entity(id))
            "This is an entity. Approach without attacking using huntEntity(entityType='$name', attack=false)."
        else "Use a registered block ID. For an item, check its recipe or use obtain."
    }
    return "Unknown block '$name'. $hint"
}
