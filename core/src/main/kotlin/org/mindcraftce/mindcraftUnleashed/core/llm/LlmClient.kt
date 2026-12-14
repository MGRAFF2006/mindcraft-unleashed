package org.mindcraftce.mindcraftUnleashed.core.llm

import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema

interface LlmClient {
    val providerName: String

    suspend fun chatCompletion(
        messages: List<ChatMessage>,
        tools: List<ToolSchema>? = null,
        temperature: Double? = null,
        maxTokens: Int? = null,
        onToken: ((String) -> Unit)? = null
    ): LlmResponse
}

// delegates to the latest client so config reloads don't break in-flight calls
class SwappableLlmClient(private val current: () -> LlmClient) : LlmClient {
    override val providerName get() = current().providerName

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse = current().chatCompletion(messages, tools, temperature, maxTokens, onToken)
}
