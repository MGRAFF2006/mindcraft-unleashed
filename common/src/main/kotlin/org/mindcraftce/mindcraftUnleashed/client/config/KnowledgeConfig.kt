package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class KnowledgeConfig(
    val enabled: Boolean = true,
    // facts-only cards for content mods on join, no model calls
    val quickResearch: Boolean = true,
    // pack knowledge goes inline in the brain prompt up to this, after that only summaries and topics
    val maxPromptChars: Int = 6000,
    val maxContextChars: Int = 6000,
    // attach mod item cards when a player mentions them in chat
    val mentions: Boolean = true,
)
