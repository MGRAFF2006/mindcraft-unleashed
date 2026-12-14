package org.mindcraftce.mindcraftUnleashed.core.llm

import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema

interface SpendMeter {
    val paused: Boolean
    fun record(costUsd: Double?, tokens: Int)
}

class BudgetedLlmClient(private val delegate: LlmClient, private val meter: SpendMeter) : LlmClient {
    override val providerName get() = delegate.providerName

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse {
        if (meter.paused) return LlmResponse(null, null, PAUSED, null)
        val response = delegate.chatCompletion(messages, tools, temperature, maxTokens, onToken)
        response.usage?.let { meter.record(it.costUsd, it.promptTokens + it.completionTokens) }
        return response
    }

    companion object {
        const val PAUSED = "budget_paused"
    }
}
