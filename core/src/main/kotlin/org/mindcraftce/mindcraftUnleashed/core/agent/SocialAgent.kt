package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CancellationException
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger

private val pairedThinkRegex = Regex("<(think|thinking)>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val closeThinkRegex = Regex("</(?:think|thinking)>", RegexOption.IGNORE_CASE)
private val openThinkRegex = Regex("<(?:think|thinking)>", RegexOption.IGNORE_CASE)
private val toolCallLeakRegex = Regex("""(^|\s)![A-Za-z_]\w*\s*\(""")

internal fun stripThinkingTags(raw: String): String {
    var text = pairedThinkRegex.replace(raw, "")
    val lastClose = closeThinkRegex.findAll(text).lastOrNull()
    if (lastClose != null) {
        text = text.substring(lastClose.range.last + 1)
    }
    val firstOpen = openThinkRegex.find(text)
    if (firstOpen != null) {
        text = text.substring(0, firstOpen.range.first)
    }
    return text.trim()
}

sealed interface SocialOutcome {
    data class Reply(val text: String) : SocialOutcome
    data object Escalate : SocialOutcome
    data object Silent : SocialOutcome
}

// fast chat front end for rp mode, handles casual banter or escalates to the brain
class SocialAgent(
    private val llm: LlmClient,
    private val promptFiles: PromptFiles,
    private val relationships: RelationshipTracker,
    private val botName: String,
    private val character: String,
    private val events: AgentEvents,
    private val withPrefix: (String) -> String = { it }
) {
    private val logger = LoggerFactory.getLogger("MindcraftSocial")
    private val generation = AtomicInteger(0)

    fun reset() {
        generation.incrementAndGet()
    }

    suspend fun respond(
        sender: String,
        message: String,
        recentChat: List<String> = emptyList(),
        activityPulse: String = "idle",
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): SocialOutcome {
        val gen = generation.get()
        val template = promptFiles.load("social-agent").ifBlank { DEFAULT_PROMPT }
        val systemPrompt = withPrefix(
            template
                .replace("\$NAME", botName)
                .replace("\$CHARACTER", character)
        )
        val relationship = relationships.describe(sender)
        val chatBlock = recentChat.takeLast(8).joinToString("\n").ifEmpty { "(no recent chat)" }
        val pulse = activityPulse.trim().ifEmpty { "idle" }

        val userPrompt = buildString {
            appendLine("Speaker: $sender")
            appendLine("Relationship with $sender: $relationship")
            appendLine("Current status: $pulse")
            appendLine()
            appendLine("Recent chat:")
            appendLine(chatBlock)
            appendLine()
            append("Latest message from $sender: $message")
        }

        val messages = listOf(
            ChatMessage("system", systemPrompt),
            ChatMessage("user", userPrompt)
        )

        return try {
            val response = llm.chatCompletion(messages, maxTokens = maxTokens)
            if (generation.get() != gen) return SocialOutcome.Silent
            if (response.finishReason == BudgetedLlmClient.PAUSED) return SocialOutcome.Silent
            if (response.isError) {
                logger.warn("SocialAgent LLM failed, escalating to Brain: {}", response.content?.take(200))
                return SocialOutcome.Escalate
            }
            val usage = (response.usage ?: Usage()).eventFields()
            when (val outcome = parseOutcome(response.content, botName)) {
                is SocialOutcome.Reply -> {
                    events.emit(
                        "social_reply",
                        mapOf("sender" to sender, "message" to message, "reply" to outcome.text) + usage
                    )
                    outcome
                }
                SocialOutcome.Silent -> {
                    events.emit("social_silent", mapOf("sender" to sender, "message" to message) + usage)
                    outcome
                }
                SocialOutcome.Escalate -> {
                    events.emit("social_escalate", mapOf("sender" to sender, "message" to message) + usage)
                    outcome
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("SocialAgent failed, escalating to Brain: {}", e.message)
            SocialOutcome.Escalate
        }
    }

    companion object {
        const val ESCALATE_TOKEN = "[ESCALATE]"
        const val SILENT_TOKEN = "[SILENT]"
        private const val SUPPRESS_TOKEN = "[SUPPRESS]"
        private const val DEFAULT_MAX_TOKENS = 300

        internal fun parseOutcome(raw: String?, botName: String = ""): SocialOutcome {
            if (raw == null) return SocialOutcome.Escalate
            val stripped = stripThinkingTags(raw)
            if (stripped.isEmpty()) return SocialOutcome.Escalate
            if (stripped.contains(ESCALATE_TOKEN, ignoreCase = true)) return SocialOutcome.Escalate
            if (stripped.contains(SILENT_TOKEN, ignoreCase = true) ||
                stripped.contains(SUPPRESS_TOKEN, ignoreCase = true)
            ) return SocialOutcome.Silent
            if (stripped.startsWith("!") || toolCallLeakRegex.containsMatchIn(stripped)) return SocialOutcome.Escalate
            var singleLine = stripped.replace(Regex("\\s+"), " ").trim()
            if (singleLine.length >= 2 &&
                ((singleLine.startsWith('"') && singleLine.endsWith('"')) ||
                    (singleLine.startsWith('\'') && singleLine.endsWith('\'')))
            ) {
                singleLine = singleLine.substring(1, singleLine.length - 1).trim()
            }
            if (botName.isNotBlank()) {
                val escaped = Regex.escape(botName)
                singleLine = singleLine
                    .replace(Regex("^<$escaped>\\s*", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("^$escaped\\s*:\\s*", RegexOption.IGNORE_CASE), "")
                    .trim()
            }
            return if (singleLine.isEmpty()) SocialOutcome.Escalate else SocialOutcome.Reply(singleLine)
        }

        internal val DEFAULT_PROMPT = """
            You are the fast social voice of ${'$'}NAME, a Minecraft companion.
            Your job is ONLY casual banter, greetings, thanks, jokes, and brief in-character chat.

            Character:
            ${'$'}CHARACTER

            Rules:
            - Stay strictly in character and keep replies short for Minecraft chat (1 sentence, under 180 characters).
            - Consider the relationship with the speaker and your live status; never invent items, coordinates, or completed actions.
            - CRITICAL: If the speaker asks you to DO anything in the Minecraft world (mine, gather, craft, build, follow, come here, sleep, fight, drop, give, explore, stop, etc.), asks a factual/inventory/recipe/coordinate question that needs checking world state or planning, or needs a task/goal decision, output ONLY: [ESCALATE]
            - If no reply is needed (like chatter not directed at you or a conversation naturally ending), output ONLY: [SILENT]
            - Never emit tool calls, prefixes like <${'$'}NAME>, or narration. Output ONLY the chat line, [ESCALATE], or [SILENT].
        """.trimIndent()
    }
}
