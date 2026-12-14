package org.mindcraftce.mindcraftUnleashed.core.packs

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

enum class PackCapability(val id: String, val reaches: Set<String>, val description: String) {
    PACK("pack", setOf("pack"), "register its own tools, providers, recipe types and tests"),
    STATE("state", setOf("bot", "mods", "registry"), "read the bot's status and inventory, the loaded mods and the registries; log"),
    WORLD("world", setOf("world"), "read blocks and entities around the bot"),
    ACT("act", setOf("skills", "obtain", "menu", "screen"), "move, mine, craft and work menus and screens"),
    TOOLS("tools", setOf("tools", "bot.execTool"), "run the bot's other tools"),
    CHAT("chat", setOf("bot.chat"), "send chat as the bot"),
    BRAIN("brain", setOf("brain"), "send notes to the Brain"),
    EVENTS("events", setOf("events"), "react to chat, damage, death, inventory changes and ticks"),
    STORE("store", setOf("store"), "keep its own saved values"),
    VOICE("voice", setOf("voice"), "listen to and speak on voice chat"),
    JAVA_ACCESS("javaAccess", setOf("host"), "call game and mod classes under approved package prefixes");

    companion object {
        fun byId(id: String): PackCapability? = entries.firstOrNull { it.id == id }

        fun requiredFor(global: String, member: String? = null): PackCapability? =
            member?.let { m -> entries.firstOrNull { "$global.$m" in it.reaches } } ?: entries.firstOrNull { global in it.reaches }

        // always require explicit user approval in PackTrust
        val APPROVED: Set<PackCapability> = setOf(VOICE, JAVA_ACCESS)
    }
}

data class PackGrants(
    val default: Set<PackCapability>,
    val perPack: Map<String, Set<PackCapability>> = emptyMap()
) {
    fun of(packId: String): Set<PackCapability> = default + perPack[packId].orEmpty() + PackCapability.PACK

    fun allows(packId: String, global: String, member: String? = null): Boolean =
        PackCapability.requiredFor(global, member)?.let { it in of(packId) } ?: false

    fun check(packId: String, global: String, member: String? = null): ToolResult? {
        if (allows(packId, global, member)) return null
        val name = member?.let { "$global.$it" } ?: global
        val needed = PackCapability.requiredFor(global, member)
        return ToolResult.failed(
            if (needed == null) "Pack $packId may not use $name" else "Pack $packId may not use $name: it needs the '${needed.id}' capability (${needed.description})",
            ToolCodes.NOT_GRANTED)
    }

    fun decide(packId: String, requested: List<String>): PackTrust.Decision {
        if (requested.isEmpty()) return PackTrust.Decision(emptyList(), null)
        val known = requested.mapNotNull(PackCapability::byId)
        val unknown = requested.filter { PackCapability.byId(it) == null }
        val granted = known.filter { it in of(packId) }.map { it.id }.distinct()
        val refused = known.map { it.id }.distinct() - granted.toSet()
        return PackTrust.Decision(granted, listOfNotNull(
            "capabilities granted: $granted".takeIf { granted.isNotEmpty() },
            "not granted: $refused".takeIf { refused.isNotEmpty() },
            "unknown: $unknown".takeIf { unknown.isNotEmpty() }
        ).joinToString("; ").ifEmpty { null })
    }

    companion object {
        val CLIENT = PackGrants(PackCapability.entries.toSet() - PackCapability.APPROVED)

        val SERVER_DEFAULT = PackGrants(emptySet())
    }
}
