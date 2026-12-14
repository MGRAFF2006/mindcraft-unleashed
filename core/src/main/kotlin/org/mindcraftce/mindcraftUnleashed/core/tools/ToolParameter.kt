package org.mindcraftce.mindcraftUnleashed.core.tools

import kotlinx.serialization.Serializable

@Serializable
data class ToolParameter(
    val name: String,
    // string, integer, number or boolean
    val type: String = "string",
    val description: String = "",
    val required: Boolean = true,
    val enum: List<String>? = null
)
