package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.Serializable

@Serializable
data class BotProfile(
    val name: String = "Bot",
    val personality: String = "",
    val systemPromptPrefix: String = "",
    val examples: List<String> = emptyList(),
    val modelOverride: String? = null,
    val temperatureOverride: Double? = null,
    // quiet, normal or chatty
    val chattiness: String = "normal"
)
