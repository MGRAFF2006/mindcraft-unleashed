package org.mindcraftce.mindcraftUnleashed.client.llm

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.FunctionCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.LlmResponse
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolCall
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import java.nio.file.Files
import java.nio.file.Path
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient

class LlmTranscriptsTest {
    @TempDir lateinit var dir: Path

    private class Scripted(private val replies: List<LlmResponse>) : LlmClient {
        override val providerName = "scripted"
        var calls = 0
        override suspend fun chatCompletion(
            messages: List<ChatMessage>, tools: List<ToolSchema>?, temperature: Double?, maxTokens: Int?, onToken: ((String) -> Unit)?
        ) = replies[calls++]
    }

    private val mine = ToolCall("call_1", function = FunctionCall("mine", """{"block":"stone","count":2}"""))
    private val ask = listOf(ChatMessage("user", "go"))

    private fun complete(client: LlmClient) = runBlocking { client.chatCompletion(ask) }

    @Test
    fun recordedRepliesReplayPerRoleInOrder() {
        val file = dir.resolve("t.jsonl").toString()
        val base = Scripted(listOf(
            LlmResponse(null, listOf(mine), "tool_calls", Usage(1200, 30, costUsd = 0.001)),
            LlmResponse("directing", null, "stop", Usage(900, 10), reasoning = "think"),
            LlmResponse("done", null, "stop", null),
        ))
        val record = LlmConfig(provider = "openrouter", record = file)
        val task = LlmTranscripts.forRole(base, record, "task")
        val brain = LlmTranscripts.forRole(base, record, "brain")
        assertTrue(task is RecordingLlmClient)
        complete(task)
        complete(brain)
        complete(task)
        assertEquals(3, Files.readAllLines(Path.of(file)).size)

        val replay = LlmConfig(provider = "replay", replay = file)
        val replayTask = LlmTranscripts.forRole(base, replay, "task")
        val replayBrain = LlmTranscripts.forRole(base, replay, "brain")
        val first = complete(replayTask)
        assertEquals(listOf(mine), first.toolCalls)
        assertEquals("tool_calls", first.finishReason)
        assertEquals(Usage(1200, 30, costUsd = 0.0), first.usage)
        val brainReply = complete(replayBrain)
        assertEquals("directing", brainReply.content)
        assertEquals("think", brainReply.reasoning)
        assertEquals("done", complete(replayTask).content)
        assertEquals(3, base.calls, "replay never reaches the real client")
    }

    @Test
    fun exhaustedRoleReturnsEmptyStop() {
        val file = dir.resolve("short.jsonl")
        Files.writeString(file, LlmTranscripts.encode(TranscriptEntry("task", content = "only")) + "\nnot json\n\n")
        val client = ReplayLlmClient(LlmTranscripts.replay(file.toString()), "task")
        assertEquals("only", complete(client).content)
        val after = complete(client)
        assertNull(after.content)
        assertNull(after.toolCalls)
        assertEquals("stop", after.finishReason)
        assertTrue(!after.isError)
        assertNull(complete(ReplayLlmClient(LlmTranscripts.replay(file.toString()), "brain")).content)
        LlmTranscripts.rewind()
        assertEquals("only", complete(client).content)
    }

    @Test
    fun returnsBaseClient() {
        val base = Scripted(emptyList())
        assertSame(base, LlmTranscripts.forRole(base, LlmConfig(provider = "openrouter"), "task"))
    }

    @Test
    fun testOmitsNullFieldsWhenEncodingTranscriptEntry() {
        assertEquals("""{"role":"rp","content":"hi"}""", LlmTranscripts.encode(TranscriptEntry("rp", content = "hi")))
    }
}
