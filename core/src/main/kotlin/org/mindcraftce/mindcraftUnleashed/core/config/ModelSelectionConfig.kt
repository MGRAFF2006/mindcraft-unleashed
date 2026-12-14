package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ModelSelectionConfig(
    val enabled: Boolean = false,
    @JsonNames("defaultModel")
    val defaultTaskModel: String = "",
    val criteria: List<ModelCriterionConfig> = defaultModelCriteria(),
    val models: List<ModelChoiceConfig> = emptyList()
)

@Serializable
data class ModelCriterionConfig(
    val name: String = "",
    val description: String = "",
    val whenToPrioritize: String = ""
)

@Serializable
data class ModelChoiceConfig(
    val id: String = "",
    val llm: LlmConfig = LlmConfig(),
    // higher is better, including "cost" (efficiency)
    val scores: Map<String, Int> = emptyMap(),
    val notes: String = "",
    val enabled: Boolean = true
)

fun defaultModelCriteria(): List<ModelCriterionConfig> = listOf(
    ModelCriterionConfig(
        "cost",
        "Cost efficiency. Higher means cheaper / better value, not more expensive.",
        "Routine, low-risk continuation work where mistakes are cheap."
    ),
    ModelCriterionConfig(
        "intelligence",
        "Planning, reasoning, recovery, and tool-use judgment.",
        "Multi-step goals, ambiguous requests, blockers, safety, and re-planning."
    ),
    ModelCriterionConfig(
        "speed",
        "Low latency and fast completion.",
        "Simple, known, one-step tasks and frequent check-in turns."
    ),
    ModelCriterionConfig(
        "creativity",
        "Design sense and variation for open-ended outputs.",
        "Build design, writing, social choices, and style-heavy tasks."
    ),
    ModelCriterionConfig(
        "knowledge",
        "Minecraft, coding, and general factual reliability.",
        "Recipes, mechanics, dimensions, resource chains, and unfamiliar tasks."
    )
)
