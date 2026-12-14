package org.mindcraftce.mindcraftUnleashed.core.tools

interface ToolSpec {
    val name: String
    val description: String
    val parameters: List<ToolParameter>
    val isAction: Boolean
}
