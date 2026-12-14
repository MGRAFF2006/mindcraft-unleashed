package org.mindcraftce.mindcraftUnleashed.core.llm.model

data class LlmResponse(
    val content: String?,
    val toolCalls: List<ToolCall>?,
    val finishReason: String?,
    val usage: Usage?,
    val reasoning: String? = null,
    // tool calls an acp agent ran over mcp, counted toward the turn budget
    val externalToolCalls: Int = 0
) {
    val isError: Boolean get() = finishReason == "error"

    companion object {
        val EMPTY = LlmResponse(null, null, null, null)
        fun error(message: String?) = LlmResponse("Error: $message", null, "error", null)
    }
}
