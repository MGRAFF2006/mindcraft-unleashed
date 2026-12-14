package org.mindcraftce.mindcraftUnleashed.core.llm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class LlmCaller(
    val role: String,
    val agent: String = "",
    val session: String = "",
    val frameSource: ((ByteArray) -> String?)? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LlmCaller> {
        suspend fun current(): LlmCaller? = currentCoroutineContext()[Key]
    }
}

class CallerTaggedLlmClient(private val delegate: LlmClient, private val caller: LlmCaller) : LlmClient {
    override val providerName get() = delegate.providerName

    override suspend fun chatCompletion(
        messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
    ): LlmResponse = withContext(caller) { delegate.chatCompletion(messages, tools, temperature, maxTokens, onToken) }
}
