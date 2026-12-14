package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.Serializable

@Serializable
data class DecisionConfig(
    var enabled: Boolean = false,
    // openrouter, typesafe, openai or mindcraft
    val provider: String = "openrouter",
    val model: String = "",
    val apiKey: String = "",
    val url: String = "",
    val timeoutMs: Long = 4_000,
    val minConfidence: Double = 0.6,
    val minProbability: Double = 0.85,
    var chatTriage: Boolean = true,
    var taskStatus: Boolean = true,
    var goalCheck: Boolean = true,
    var social: Boolean = true,
    var voiceCheck: Boolean = true,
    var attachVision: Boolean = false,
    // mindcraft provider only, allows server-side payload logging
    val dataLogAllowed: Boolean = false
)
