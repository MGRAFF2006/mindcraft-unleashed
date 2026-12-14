package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig

@Serializable
data class PackDevConfig(
    // "off", "acp" or "research"
    val host: String = "off",
    val llm: LlmConfig? = null,
    val bootstrap: Boolean = true,
    val dailyUsd: Double = 2.0,
    val perGapUsd: Double = 0.5,
    val bootstrapUsd: Double = 1.0,
    // wall time cap per gap when the provider doesn't report cost
    val perGapMinutes: Int = 30,
    // promote with auto rollback when there's no research bot to test
    val liveWithoutStaging: Boolean = true,
    // player to whisper about blocking inbox items, blank = dashboard only
    val owner: String = "",
    val whisper: Boolean = true,
)
