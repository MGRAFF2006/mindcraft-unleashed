package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class TrainingConfig(
    val capture: Boolean = false,
    val includeImages: Boolean = true,
    val includeToolOutput: Boolean = true,
    val includeVoice: Boolean = false,
    val maxSessionMb: Int = 500,
    // blank = no uploads, local export still works
    val uploadUrl: String = "https://mindcraft-ce.up.railway.app",
)
