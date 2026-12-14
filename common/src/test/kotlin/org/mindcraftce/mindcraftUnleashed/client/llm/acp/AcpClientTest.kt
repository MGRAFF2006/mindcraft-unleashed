package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import java.nio.file.Files
import java.nio.file.Path

@Timeout(90)
class AcpClientTest {

    @TempDir
    lateinit var workDir: Path

    private fun fakeAgentCommand(mode: String): String {
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        return "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent $mode"
    }

    private fun config(mode: String, autoApprove: Boolean = false, timeoutSeconds: Int = 30) = LlmConfig(
        provider = "acp",
        acpCommand = fakeAgentCommand(mode),
        timeoutSeconds = timeoutSeconds,
        acpAutoApprove = autoApprove,
    )

    @Test
    fun completionStreamsChunks() = runBlocking {
        val client = AcpClient(config("happy"), cwdOverride = workDir)
        val streamed = mutableListOf<String>()

        val response = client.chatCompletion(
            messages = listOf(
                ChatMessage(role = "system", content = "You are a bot. MARKER_SYS"),
                ChatMessage(role = "user", content = "hello MARKER_USER"),
            ),
            onToken = { streamed.add(it) },
        )

        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("ok;sys=true;user=true", response.content)
        assertEquals("stop", response.finishReason)
        assertEquals(listOf("ok;", "sys=true;user=true"), streamed)
        val reasoning = response.reasoning ?: ""
        assertTrue("pondering the transcript" in reasoning, "reasoning was: $reasoning")
        assertTrue("[agent tool] Read imaginary file" in reasoning, "reasoning was: $reasoning")
        assertEquals(120, response.usage?.promptTokens)
        assertEquals(30, response.usage?.completionTokens)
    }

    @Test
    fun secondCallReusesPooledConnection() = runBlocking {
        val client = AcpClient(config("happy"), cwdOverride = workDir)
        val first = client.chatCompletion(listOf(ChatMessage("user", "MARKER_USER")))
        val second = client.chatCompletion(listOf(ChatMessage("user", "MARKER_USER")))
        assertFalse(first.isError)
        assertFalse(second.isError)
        assertEquals(first.content, second.content)
    }

    @Test
    fun permissionRequestsAreRejectedByDefault() = runBlocking {
        val client = AcpClient(config("permission"), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "do something")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("perm=reject-once", response.content)
    }

    @Test
    fun permissionRequestsAreApprovedWhenAcpAutoApprove() = runBlocking {
        val client = AcpClient(config("permission", autoApprove = true), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "do something")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("perm=allow-once", response.content)
    }

    @Test
    fun jailedAgentOnlyWritesInsideCwd() = runBlocking {
        val cwd = workDir.resolve("staging").also { Files.createDirectories(it) }
        Files.writeString(workDir.resolve("secret.txt"), "key")
        val client = AcpClient(config("jail", autoApprove = true).copy(acpFilePolicy = "jail"), cwdOverride = cwd)
        val response = client.chatCompletion(listOf(ChatMessage("user", "write a tool")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("fs=true;w_in=ok;w_out=err;r_out=err;exec=reject-once", response.content)
        assertEquals("// ok", Files.readString(cwd.resolve("tools/ok.js")))
        assertFalse(Files.exists(workDir.resolve("escape.txt")))
    }

    @Test
    fun silentAgentCancelsTurnAfterIdleTimeout() = runBlocking {
        val client = AcpClient(config("hang", timeoutSeconds = 5), cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "never answered")))
        assertTrue(response.isError)
        assertTrue("no sign of work" in (response.content ?: ""), response.content)
    }

    @Test
    fun activeAgentRunsPastIdleTimeout() = runBlocking {
        val ok = AcpClient(config("slow", timeoutSeconds = 5), cwdOverride = workDir).chatCompletion(listOf(ChatMessage("user", "work")))
        assertFalse(ok.isError, ok.content)
        assertEquals("done", ok.content)
        val capped = AcpClient(config("slow", timeoutSeconds = 5).copy(acpMaxTurnSeconds = 3, acpCommand = fakeAgentCommand("slow") + " cap"),
            cwdOverride = workDir).chatCompletion(listOf(ChatMessage("user", "work")))
        assertTrue("ran over 3s" in capped.content.orEmpty(), capped.content)
    }

    @Test
    fun reusesSessionForIncrementalHistory() = runBlocking {
        val client = AcpClient(config("count"), cwdOverride = workDir)
        val system = ChatMessage("system", "rules MARKER_SYS")
        val first = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_ONE")))
        assertTrue(first.content!!.startsWith("sessions=1;"), first.content)
        assertTrue(first.content.endsWith("seen=MARKER_SYS,MARKER_ONE"), first.content)
        val second = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_ONE"), ChatMessage("assistant", first.content), ChatMessage("user", "MARKER_TWO")))
        assertTrue(second.content!!.startsWith("sessions=1;"), second.content)
        assertTrue(second.content.endsWith("seen=MARKER_TWO"), second.content)
        val third = client.chatCompletion(listOf(system, ChatMessage("user", "MARKER_SUMMARY")))
        assertTrue(third.content!!.startsWith("sessions=2;"), third.content)
        val fresh = AcpClient(config("count").copy(acpReuseSession = false, acpCommand = fakeAgentCommand("count") + " fresh"), cwdOverride = workDir)
        fresh.chatCompletion(listOf(system, ChatMessage("user", "a")))
        val again = fresh.chatCompletion(listOf(system, ChatMessage("user", "a"), ChatMessage("assistant", "x"), ChatMessage("user", "MARKER_B")))
        assertTrue(again.content!!.startsWith("sessions=2;") && "MARKER_SYS" in again.content, again.content)
    }

    @Test
    fun eachLaneRunsItsOwnAgentProcess() = runBlocking {
        fun pid(lane: String) = runBlocking {
            AcpClient(config("count"), cwdOverride = workDir, lane = lane).chatCompletion(listOf(ChatMessage("user", "x"))).content!!
                .substringAfter("pid=").substringBefore(";")
        }
        assertTrue(pid("brain") != pid("task"))
        assertEquals(pid("task"), pid("task"))
    }

    @Test
    fun anotherProviderSKeyIsRecognized() {
        assertEquals("OpenRouter", AcpClient.foreignKey("codex", "sk-or-v1-abc"))
        assertEquals("OpenRouter", AcpClient.foreignKey("claude-code", "sk-or-v1-abc"))
        assertEquals(null, AcpClient.foreignKey("codex", "sk-proj-abc"))
        assertEquals("OpenAI", AcpClient.foreignKey("claude-code", "sk-proj-abc"))
        assertEquals(null, AcpClient.foreignKey("claude-code", "sk-ant-api03-abc"))
        assertEquals("OpenAI", AcpClient.foreignKey("antigravity", "sk-abc"))
        assertEquals(null, AcpClient.foreignKey("antigravity", "AIzaSyabc"))
        assertEquals(null, AcpClient.foreignKey("acp", "sk-or-v1-abc"))
    }

    private suspend fun ask(config: LlmConfig): String {
        val r = AcpClient(config, cwdOverride = workDir).chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertFalse(r.isError, "unexpected error: ${r.content}")
        return r.content!!
    }

    @Test
    fun testPicksModel() = runBlocking {
        assertEquals("model=sonnet;effort=high", ask(config("options").copy(model = "sonnet", reasoningEffort = "high")))
        assertEquals("model=opus;effort=low", ask(config("options").copy(model = "OPUS", reasoningEffort = "low")))
        assertEquals("model=opus;effort=low", ask(config("options").copy(model = "gpt-9", reasoningEffort = null)))
    }

    @Test
    fun setsEffortViaLegacyModelIdSuffix() = runBlocking {
        assertEquals("model=gpt-b;legacy=gpt-b[high]", ask(config("legacy").copy(model = "gpt-b", reasoningEffort = "high")))
    }

    @Test
    fun testAppliesEffortOptionsRevealedAfterModelChange() = runBlocking {
        assertEquals("model=gpt-b;effort=high", ask(config("codex").copy(model = "openai/gpt-b", reasoningEffort = "high")))
        assertEquals("model=gpt-a;effort=medium", ask(config("codex").copy(acpCommand = fakeAgentCommand("codex") + " a", model = "gpt-a", reasoningEffort = "high")))
    }

    @Test
    fun authenticatesWithApiKeyMethod() = runBlocking {
        val failed = AcpClient(config("auth").copy(model = ""), cwdOverride = workDir).chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue(failed.isError)
        assertTrue("oauth-personal, api-key" in failed.content.orEmpty(), failed.content)
        // different command args so they get separate pooled processes that start unauthenticated
        assertEquals("model=default;effort=medium", ask(config("auth").copy(model = "", apiKey = "k-123", acpCommand = fakeAgentCommand("auth") + " keyed")))
        val wrong = AcpClient(config("auth").copy(model = "", acpAuthMethod = "nope", acpCommand = fakeAgentCommand("auth") + " wrong"), cwdOverride = workDir)
            .chatCompletion(listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue("acpAuthMethod 'nope'" in wrong.content.orEmpty(), wrong.content)
    }

    @Test
    fun commandTokenizerHonorsQuotes() {
        assertEquals(
            listOf("/opt/some dir/java", "-cp", "a:b", "Main", "happy"),
            AcpConnections.tokenize("\"/opt/some dir/java\" -cp \"a:b\" Main happy"),
        )
        assertEquals(listOf("gemini", "--experimental-acp"), AcpConnections.tokenize("gemini --experimental-acp"))
    }
}
