package org.mindcraftce.mindcraftUnleashed.core.agent

// brain-to-task assignment, null allowedTools or modelId falls back to defaults
data class TaskDirective(
    val objective: String,
    val briefing: String = "",
    val directive: String = "",
    val allowedTools: Set<String>? = null,
    val modelId: String? = null
)

data class EndedDirective(val directive: TaskDirective, val outcome: String, val endedAt: Long)
