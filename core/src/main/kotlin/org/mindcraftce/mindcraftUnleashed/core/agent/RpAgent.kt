package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CancellationException
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.slf4j.LoggerFactory

class RpAgent(
    private val llm: LlmClient,
    private val promptFiles: PromptFiles,
    private val relationships: RelationshipTracker,
    private val character: String,
    private val events: AgentEvents,
    private val withPrefix: (String) -> String
) {
    private val logger = LoggerFactory.getLogger("MindcraftRP")
    private val recentChat = ArrayDeque<String>()
    var enabled = true

    fun recordChat(sender: String, message: String) = synchronized(recentChat) {
        recentChat.addLast("$sender: $message")
        if (recentChat.size > 10) recentChat.removeFirst()
    }

    fun recentLines(n: Int): List<String> = synchronized(recentChat) { recentChat.takeLast(n) }

    fun clearChat() = synchronized(recentChat) { recentChat.clear() }

    suspend fun transform(intendedMessage: String, targetPlayer: String?): String? {
        if (!enabled) return intendedMessage
        if (intendedMessage.isBlank()) return null

        val target = targetPlayer ?: "everyone"
        val relationship = targetPlayer?.let { relationships.describe(it) } ?: "General chat (no specific target)"
        val chat = recentLines(6).joinToString("\n").ifEmpty { "(no recent messages)" }
        val template = promptFiles.load("rp-agent").replace("\$CHARACTER", character)
        val messages = if ("\$INTENDED_MESSAGE" in template) {
            // legacy single-message template format
            listOf(ChatMessage("user", template
                .replace("\$TARGET_PLAYER", target)
                .replace("\$RELATIONSHIP", relationship)
                .replace("\$RECENT_CHAT", chat)
                .replace("\$INTENDED_MESSAGE", intendedMessage)))
        } else listOf(
            ChatMessage("system", withPrefix(template)),
            ChatMessage("user", "Relationship with $target:\n$relationship\n\nRecent conversation:\n$chat\n\n" +
                "The bot wants to say:\n\"$intendedMessage\"")
        )

        return try {
            val response = llm.chatCompletion(messages, maxTokens = 200)
            if (response.finishReason == BudgetedLlmClient.PAUSED) return intendedMessage
            if (response.isError) {
                logger.warn("RP agent LLM failed, using original message: ${response.content?.take(200)}")
                return intendedMessage
            }
            val result = response.content?.trim() ?: intendedMessage
            val usage = (response.usage ?: Usage()).eventFields()
            if ("[SUPPRESS]" in result) {
                events.emit("rp_suppressed", mapOf("intended" to intendedMessage, "target" to target) + usage)
                return null
            }
            events.emit("rp_transform", mapOf("intended" to intendedMessage, "transformed" to result, "target" to target) + usage)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("RP agent failed, using original message: ${e.message}")
            intendedMessage
        }
    }
}
