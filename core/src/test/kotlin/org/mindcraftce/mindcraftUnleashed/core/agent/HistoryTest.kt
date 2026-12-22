package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class HistoryTest {
    private val unused = object : LlmClient {
        override val providerName = "unused"
        override suspend fun chatCompletion(
            messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
            maxTokens: Int?, onToken: ((String) -> Unit)?
        ) = LlmResponse.EMPTY
    }

    private fun history() = History({ 1_000 }, AgentEvents()) { unused }
    private fun call(id: String) = ToolCall(id, function = FunctionCall("mine", "{}"))
    private fun roles(h: History) = h.getMessages().map { it.role + (it.toolCallId?.let { id -> ":$id" } ?: "") }

    @Test
    fun keepsPairedCalls() {
        val h = history()
        h.addUserMessage("Steve", "mine")
        h.addAssistantToolCall(call("a"))
        h.addToolResult("mine", "ok", "a")
        assertEquals(listOf("user", "assistant", "tool:a"), roles(h))
    }

    @Test
    fun dropsLateToolResult() {
        val h = history()
        h.addAssistantToolCall(call("a"))
        h.compactForRetask("old objective")
        h.addToolResult("mine", "finished late", "a")
        assertEquals(listOf("user"), roles(h))
    }

    @Test
    fun dropsUnansweredToolCall() {
        val h = history()
        h.addAssistantToolCall(call("a"))
        h.addUserMessage("dashboard", "aborted")
        assertEquals(listOf("user"), roles(h))
    }

    @Test
    fun keepsTextModeToolResultsWithoutIds() {
        val h = history()
        h.addAssistantMessage("!mine(\"stone\")")
        h.addToolResult("mine", "ok")
        assertEquals(listOf("assistant", "tool"), roles(h))
    }

    @Test
    fun workerRefreshPreservesBatchesAndVerifiedResultsWithoutPersistingWorkerNotes() {
        val h = history()
        h.restoreSummary("Prior conversation")
        h.addUserMessage("dashboard", "Leave the oak tree standing")
        h.addUserMessage("SYSTEM", "Old nudge")
        repeat(5) { h.addUserMessage("BRAIN", "Use local wood") }
        repeat(4) { i ->
            h.addToolExchange("discard this idea", listOf(call("old$i") to ToolResult.ok("Gathered log $i")))
        }
        h.addToolExchange(null, listOf(call("blocked") to ToolResult.blocked("No progress", "unsafe route", ToolCodes.BLOCKED)))
        h.addToolExchange(null, listOf(call("last1") to ToolResult.ok("Seen stone")))
        h.addToolExchange(null, listOf(call("last2") to ToolResult.ok("Mined stone"), call("last3") to ToolResult.ok("Made sticks")))
        h.addUserMessage("SYSTEM", "New nudge")
        val facts = h.recentOutcomes(16)
        assertTrue(h.refreshWorkerIfNeeded(requested = false))
        val messages = h.getMessages()
        val text = messages.mapNotNull { it.content }.joinToString("\n")
        assertTrue("unsafe route" in text && "Gathered log 3" in text)
        assertTrue("Leave the oak tree standing" in text && "New nudge" in text)
        assertTrue("Old nudge" !in text && "discard this idea" !in text)
        assertEquals(4, messages.count { it.content == "[BRAIN]: Use local wood" })
        assertEquals(listOf("last1", "last2", "last3"), messages.mapNotNull { it.toolCallId })
        assertEquals(listOf("last2", "last3"), messages.last { it.role == "assistant" }.toolCalls!!.map { it.id })
        assertEquals(facts, h.recentOutcomes(16))
        assertEquals("Prior conversation", h.getSummary())
        assertTrue(!h.refreshWorkerIfNeeded(requested = false))
        h.compactForRetask("gather supplies")
        assertTrue(h.getMessages().none { it.content.orEmpty().contains("unsafe route") })
    }

    @Test
    fun aLateRefreshLeavesTheNextTaskIntact() {
        val h = history()
        h.addToolExchange(null, listOf(call("old") to ToolResult.ok("Mined stone")))
        h.compactForRetask("gather supplies")
        h.addToolExchange(null, listOf(call("new") to ToolResult.ok("Built shelter")))
        val before = h.getMessages()
        assertTrue(!h.refreshWorkerIfNeeded(requested = true) { false })
        assertEquals(before, h.getMessages())
    }

    @Test
    fun oversizedWorkerOutputDoesNotKeepReenteringThePrompt() {
        val h = history()
        h.addToolExchange(null, listOf(call("atlas") to ToolResult.ok("Looked up stone\n" + "x".repeat(16_000))))
        assertTrue(h.refreshWorkerIfNeeded(requested = false))
        val checkpoint = h.getMessages().single().content!!
        assertTrue("Looked up stone" in checkpoint && checkpoint.length < 500)
        assertTrue(!h.refreshWorkerIfNeeded(requested = false))
    }

    @Test
    fun foldsOldMessagesOnlyAtTurnBoundaries() {
        var summaries = 0
        val summarizer = object : LlmClient {
            override val providerName = "summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = LlmResponse("the bot mined stone", null, "stop", null).also { summaries++ }
        }
        val h = History({ 2 }, AgentEvents()) { summarizer }
        repeat(5) { h.addUserMessage("SYSTEM", "note $it") }
        assertEquals(0, summaries)
        assertEquals(5, h.getMessages().size)

        runBlocking { h.foldIfNeeded(midTurn = true) }
        assertEquals(0, summaries)

        runBlocking { h.foldIfNeeded() }
        assertEquals(1, summaries)
        val folded = h.getMessages()
        assertEquals("Previous conversation summary: the bot mined stone", folded.first().content)
        assertEquals(listOf("[SYSTEM]: note 3", "[SYSTEM]: note 4"), folded.drop(1).map { it.content })
    }

    @Test
    fun foldTrimsOlderToolResults() {
        val summarizer = object : LlmClient {
            override val providerName = "summary"
            override suspend fun chatCompletion(
                messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?,
                maxTokens: Int?, onToken: ((String) -> Unit)?
            ) = LlmResponse("summary", null, "stop", null)
        }
        val h = History({ 16 }, AgentEvents()) { summarizer }
        repeat(20) {
            h.addAssistantToolCall(call("c$it"))
            h.addToolResult("mine", "Mined 3 stone ($it)\nline two\nline three: the long tail of it")
        }
        runBlocking { h.foldIfNeeded() }
        val results = h.getMessages().filter { it.role == "tool" }.map { it.content!! }
        assertEquals(8, results.size)
        assertTrue(results.take(2).all { it == "Mined 3 stone (${it.substringAfter('(').substringBefore(')')})\nline two ...(older result, trimmed)" })
        assertTrue(results.takeLast(6).all { it.endsWith("the long tail of it") })
    }

    @Test
    fun testCompactForRetaskSummarizesBlockers() {
        val h = history()
        h.addToolResult("craft", "Crafted 4 stick")
        h.addToolResult("obtain", ToolResult.blocked("obtain iron_pickaxe x1: INCOMPLETE (0/1)", "no iron_ore nearby", ToolCodes.INCOMPLETE))
        h.addToolResult("mine", ToolResult.failed("No reachable iron_ore nearby", ToolCodes.NOT_FOUND))
        assertEquals("obtain (blocked, incomplete): obtain iron_pickaxe x1: INCOMPLETE (0/1)", h.recentOutcomes(2).first().describe())
        assertEquals("obtain -> Blocker: no iron_ore nearby; mine -> No reachable iron_ore nearby", h.compactForRetask("get a pickaxe"))
        assertTrue(h.recentOutcomes(5).isEmpty())
        assertEquals("no actions completed", h.compactForRetask("next"))
    }

    @Test
    fun addAssistantReplyGroupsContent() {
        val h = history()
        h.addUserMessage("Steve", "mine and check")
        h.addAssistantReply("Working on it", listOf(call("a"), call("b")))
        h.addToolResult("mine", "ok1", "a")
        h.addToolResult("mine", "ok2", "b")

        val msgs = h.getMessages()
        assertEquals(listOf("user", "assistant", "tool:a", "tool:b"), roles(h))
        assertEquals("Working on it", msgs[1].content)
        assertEquals(listOf("a", "b"), msgs[1].toolCalls!!.map { it.id })
    }

    @Test
    fun addAssistantReplySkipsEmptyReplies() {
        val h = history()
        h.addAssistantReply("   ", emptyList())
        assertTrue(h.getMessages().isEmpty())

        h.addAssistantReply("plan", listOf(call("a"), call("b")))
        h.addToolResult("mine", "ok1", "a")
        assertTrue(h.getMessages().isEmpty())
    }
}
