package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class ResearchConfig(
    val enabled: Boolean = false,
    val world: String = "mindcraft-research",
    val runner: Boolean = true,
    val mods: List<String> = emptyList(),
    val itemDelayMs: Long = 250,
    val freshWorld: Boolean = true,
    val exitWhenDone: Boolean = true,
    val design: Boolean = true,
    val deep: DeepResearchConfig = DeepResearchConfig(),
)

@Serializable
data class DeepResearchConfig(
    // per-mod spend cap (still capped by packDev.dailyUsd)
    val budgetUsd: Double = 1.0,
    val model: String = "",
    val crossMod: Boolean = true,
    val roundUsd: Double = 0.25,
    val roundMinutes: Int = 20,
    val stuckRounds: Int = 2,
    val maxExperimentTicks: Int = 1200,
)
