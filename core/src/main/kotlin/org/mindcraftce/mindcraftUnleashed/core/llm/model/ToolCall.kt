package org.mindcraftce.mindcraftUnleashed.core.llm.model

import kotlinx.serialization.Serializable

@Serializable
data class ToolCall(
    val id: String,
    val type: String = "function",
    val function: FunctionCall
)

@Serializable
data class FunctionCall(
    val name: String,
    val arguments: String
)
