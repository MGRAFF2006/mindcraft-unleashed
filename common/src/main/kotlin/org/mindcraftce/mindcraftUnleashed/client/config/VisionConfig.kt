package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class VisionConfig(
    var enabled: Boolean = false,
    // "360p", "480p", "720p"
    var resolution: String = "480p",
    // 0 = on-demand only
    var captureIntervalMs: Long = 1000,
    val idlePauseMs: Long = 30_000,
    // "auto" (tries gl screenshot, falls back to raycaster), "raycast", "screenshot"
    val source: String = "auto",
    val jpegQuality: Int = 70,
    val maxDistance: Int = 64,
    val threads: Int = 2,
    val fovDegrees: Double = 70.0,
    // raycaster detail "eco", "standard" or "heavy" (screenshot ignores it)
    var renderMode: String = "eco",
    // "off", "tool", "auto" (auto needs llm.supportsVision=true)
    val llmAttach: String = "off"
)
