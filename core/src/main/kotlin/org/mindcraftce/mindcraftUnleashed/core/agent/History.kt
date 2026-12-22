package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CancellationException
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

// brain reads history from another thread so all access takes lock
class History(
    private val windowSize: () -> Int,
    private val events: AgentEvents,
    private val summarizer: () -> LlmClient
) {
    private val logger = LoggerFactory.getLogger("MindcraftHistory")
    private val lock = Any()
    private val messages = mutableListOf<ChatMessage>()
    private val outcomes = ArrayDeque<ToolOutcome>()
    private var summary: String? = null
    private var generation = 0
    private val summarizing = AtomicBoolean(false)

    private companion object {
        const val FULL_RESULTS = 6
        const val TRIMMED_LINES = 2
        const val TRIMMED_CHARS = 240
        const val KEPT_OUTCOMES = 16
        const val WORKER_EXCHANGES = 8
        const val WORKER_CHARS = 12_000
        const val WORKER_NOTES = 4
    }

    data class ToolOutcome(val name: String, val status: ToolStatus, val code: String?, val blocker: String?, val line: String) {
        fun describe(maxChars: Int = 200): String {
            val tag = if (status == ToolStatus.OK && code == null) "" else " (${status.wire}${code?.let { ", $it" } ?: ""})"
            return "$name$tag: ${line.take(maxChars)}"
        }
    }

    fun addUserMessage(sender: String, content: String, images: List<ImageAttachment>? = null) {
        synchronized(lock) { messages.add(ChatMessage("user", "[$sender]: $content", images = images)) }
    }

    // A replacement assignment clears this history under the same lock.
    internal fun addRoutineBriefing(content: String, stillCurrent: () -> Boolean): Boolean = synchronized(lock) {
        if (!stillCurrent()) return false
        messages.add(ChatMessage("user", "[SYSTEM]: $content"))
    }

    fun addAssistantMessage(content: String) {
        synchronized(lock) { messages.add(ChatMessage("assistant", content)) }
    }

    fun addAssistantToolCall(toolCall: ToolCall) {
        synchronized(lock) { messages.add(ChatMessage("assistant", toolCalls = listOf(toolCall))) }
    }

    fun addAssistantReply(content: String?, toolCalls: List<ToolCall>? = null) {
        val text = content?.takeIf { it.isNotBlank() }
        val calls = toolCalls?.takeIf { it.isNotEmpty() }
        if (text == null && calls == null) return
        synchronized(lock) { messages.add(ChatMessage("assistant", content = text, toolCalls = calls)) }
    }

    fun addToolResult(toolName: String, result: String, toolCallId: String? = null) =
        addToolResult(toolName, ToolResult.fromText(result), toolCallId)

    fun addToolResult(toolName: String, result: ToolResult, toolCallId: String? = null) {
        synchronized(lock) {
            messages.add(ChatMessage("tool", result.text, toolCallId = toolCallId, name = toolName))
            outcomes.addLast(ToolOutcome(toolName, result.status, result.code, result.blocker, result.firstLine()))
            while (outcomes.size > KEPT_OUTCOMES) outcomes.removeFirst()
        }
    }

    fun getMessages(): List<ChatMessage> = synchronized(lock) {
        val result = mutableListOf<ChatMessage>()
        summary?.let { result.add(ChatMessage("system", "Previous conversation summary: $it")) }
        result.addAll(pairedToolMessages(messages))
        val lastWithImages = result.indexOfLast { it.images != null }
        if (lastWithImages >= 0) {
            for (i in result.indices) {
                if (i != lastWithImages && result[i].images != null) result[i] = result[i].copy(images = null)
            }
        }
        result
    }

    // some providers reject unpaired tool calls or orphaned tool results
    private fun pairedToolMessages(list: List<ChatMessage>): List<ChatMessage> {
        val answered = list.mapNotNullTo(HashSet()) { m -> m.toolCallId.takeIf { m.role == "tool" } }
        val calls = list.filter { !it.toolCalls.isNullOrEmpty() && it.toolCalls.all { c -> c.id in answered } }
            .flatMapTo(HashSet()) { m -> m.toolCalls.orEmpty().map { it.id } }
        return list.filter { m ->
            when {
                m.role == "tool" && m.toolCallId != null -> m.toolCallId in calls
                !m.toolCalls.isNullOrEmpty() -> m.toolCalls.all { it.id in calls }
                else -> true
            }
        }
    }

    fun lastAssistantText(): String? = synchronized(lock) {
        messages.lastOrNull { it.role == "assistant" && !it.content.isNullOrBlank() }?.content
    }

    fun recentToolResults(n: Int): List<Pair<String, String>> = synchronized(lock) {
        messages.filter { it.role == "tool" }.takeLast(n).map { (it.name ?: "tool") to (it.content ?: "") }
    }

    fun recentOutcomes(n: Int): List<ToolOutcome> = synchronized(lock) { outcomes.toList().takeLast(n) }

    fun getSummary(): String? = synchronized(lock) { summary }

    fun restoreSummary(s: String) { synchronized(lock) { summary = s } }

    fun clear() {
        synchronized(lock) {
            messages.clear()
            outcomes.clear()
            summary = null
            generation++
        }
    }

    fun addToolExchange(content: String?, executedCalls: List<Pair<ToolCall, ToolResult>>) {
        synchronized(lock) {
            val text = content?.takeIf { it.isNotBlank() }
            val calls = executedCalls.map { it.first }.takeIf { it.isNotEmpty() }
            if (text != null || calls != null) {
                messages.add(ChatMessage("assistant", content = text, toolCalls = calls))
            }
            for ((tc, result) in executedCalls) {
                messages.add(ChatMessage("tool", result.text, toolCallId = tc.id, name = tc.function.name))
                outcomes.addLast(ToolOutcome(tc.function.name, result.status, result.code, result.blocker, result.firstLine()))
                while (outcomes.size > KEPT_OUTCOMES) outcomes.removeFirst()
            }
        }
    }

    fun compactForRetask(prevObjective: String): String {
        synchronized(lock) {
            val last = outcomes.toList().takeLast(2)
            val outcome = if (last.isEmpty()) "no actions completed" else
                last.joinToString("; ") { o -> "${o.name} -> ${(o.blocker?.let { "Blocker: $it" } ?: o.line).take(200)}" }
            messages.clear()
            outcomes.clear()
            summary = null
            generation++
            messages.add(ChatMessage("user",
                "[SYSTEM]: [previous task: $prevObjective; outcome: $outcome]"))
            return outcome
        }
    }

    // Only the executor uses this short window. Its directive, world state and inventory are
    // rebuilt by TaskLoop. Never persist the checkpoint as a conversation summary.
    internal fun refreshWorkerIfNeeded(requested: Boolean, stillCurrent: () -> Boolean = { true }): Boolean = synchronized(lock) {
        // A retask can compact this same history before we acquire the lock.
        if (!stillCurrent()) return false
        val replies = messages.indices.filter { messages[it].role == "assistant" }
        val toolCount = messages.count { it.role == "tool" }
        val limit = windowSize().coerceIn(3, WORKER_EXCHANGES)
        val large = messages.asSequence().filter { it.role != "user" }.sumOf { m ->
            m.content.orEmpty().length + m.toolCalls.orEmpty().sumOf { it.function.arguments.length }
        } >= WORKER_CHARS
        if (!requested && !large && replies.size < limit && toolCount < limit) return false

        // Keep complete exchanges, never split a multi-call assistant reply from its results.
        // On demand, drop even the latest proposed strategy and carry only observed facts.
        val cutoff = if (requested || large) messages.size else replies.takeLast(2).firstOrNull() ?: messages.size
        val tail = messages.drop(cutoff)
        val retained = if (tail.count { it.role == "tool" } >= limit) emptyList() else tail
        val earlier = messages.dropLast(retained.size)
        val observed = outcomes.dropLast(retained.count { it.role == "tool" }).takeLast(FULL_RESULTS)
        val checkpoint = buildString {
            appendLine("[Task checkpoint] Reassess the objective from current state. Change approach after a blocked attempt.")
            for (outcome in observed) {
                val detail = outcome.blocker ?: outcome.line
                appendLine("- ${outcome.name} (${outcome.status.wire}) ${detail.take(180)}")
            }
        }.trimEnd()

        // Keep steering in the user's own words. Old synthetic nudges and earlier checkpoints
        // expire, but notes after the last reply haven't been read yet.
        val lastReply = replies.lastOrNull() ?: -1
        val steering = earlier.indices.filter {
            earlier[it].role == "user" && earlier[it].content.orEmpty().startsWith("[BRAIN]:")
        }.takeLast(WORKER_NOTES)
        val notes = earlier.filterIndexed { i, m ->
            val text = m.content.orEmpty()
            m.role == "user" && when {
                text.startsWith("[Task checkpoint]") -> false
                i > lastReply -> true
                text.startsWith("[SYSTEM]:") -> false
                text.startsWith("[BRAIN]:") -> i in steering
                else -> true
            }
        }
        messages.clear()
        messages.add(ChatMessage("user", checkpoint))
        messages.addAll(notes)
        messages.addAll(retained)
        generation++
        true
    }

    suspend fun foldIfNeeded(midTurn: Boolean = false) {
        val limit = windowSize() * if (midTurn) 4 else 2
        val over = synchronized(lock) { messages.size > limit }
        if (!over || !summarizing.compareAndSet(false, true)) return
        try { summarizeOldMessages() } finally { summarizing.set(false) }
    }

    private fun trimOldToolResults() {
        val suffix = " ...(older result, trimmed)"
        val results = messages.indices.filter { messages[it].role == "tool" }
        for (i in results.dropLast(FULL_RESULTS)) {
            val text = messages[i].content ?: continue
            val short = text.lineSequence().take(TRIMMED_LINES).joinToString("\n").take(TRIMMED_CHARS)
            if (short.length + suffix.length < text.length) messages[i] = messages[i].copy(content = "$short$suffix")
        }
    }

    private suspend fun summarizeOldMessages() {
        var startGeneration = 0
        val (old, cutoff, priorSummary) = synchronized(lock) {
            val c = messages.size - windowSize()
            if (c <= 0) return
            startGeneration = generation
            Triple(messages.subList(0, c).toList(), c, summary)
        }
        val prompt = buildString {
            appendLine("Summarize the conversation below in under 300 words, keeping key facts,")
            appendLine("decisions and outcomes. Produce a single merged summary that folds the previous")
            appendLine("summary into it rather than repeating both. Output only the summary text.")
            if (priorSummary != null) {
                appendLine("Previous summary:")
                appendLine(priorSummary)
            }
            appendLine("New messages:")
            append(old.joinToString("\n") { "${it.role}: ${it.content ?: "[tool call]"}" })
        }
        try {
            val response = summarizer().chatCompletion(
                listOf(ChatMessage("user", prompt)),
                maxTokens = 500
            )
            if (response.finishReason == BudgetedLlmClient.PAUSED) return
            events.emit("llm_summary", (response.usage ?: Usage()).eventFields())
            if (response.isError) return
            val folded = response.content?.trim()?.takeIf { it.isNotBlank() } ?: return
            synchronized(lock) {
                if (generation != startGeneration) return
                summary = folded
                repeat(minOf(cutoff, messages.size)) { messages.removeFirst() }
                // some providers reject a leading tool result without its call
                while (messages.isNotEmpty() && messages.first().role == "tool") messages.removeFirst()
                trimOldToolResults()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("History summarization failed: {}", e.message)
        }
    }
}
