package org.mindcraftce.mindcraftUnleashed.client.llm.acp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolBridge
import org.mindcraftce.mindcraftUnleashed.client.api.McpToolExecutor
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolFunction
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import java.net.InetSocketAddress
import java.nio.file.Path

@Timeout(90)
class AcpMcpToolsTest {

    @TempDir
    lateinit var workDir: Path

    private lateinit var server: HttpServer
    private lateinit var executor: RecordingExecutor

    private class RecordingExecutor : McpToolExecutor {
        val calls = mutableListOf<Pair<String, String>>()
        override val perTurnCap = 5
        override fun schemas(allowed: Set<String>?): List<ToolSchema> =
            listOf("echoTool", "otherTool")
                .filter { allowed == null || it in allowed }
                .map { name ->
                    ToolSchema(function = ToolFunction(name, "test tool",
                        buildJsonObject { put("type", "object") }))
                }
        override suspend fun execute(name: String, argsJson: String): String {
            calls.add(name to argsJson)
            return "did:$name:$argsJson"
        }
    }

    @BeforeEach
    fun setUp() {
        executor = RecordingExecutor()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        McpToolBridge.register(server, authKey = "test-key")
        server.start()
        McpToolBridge.attach(executor, port = server.address.port, authKey = "test-key")
    }

    @AfterEach
    fun tearDown() {
        McpToolBridge.detach()
        server.stop(0)
    }

    private fun fakeAgentCommand(): String {
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        val classpath = System.getProperty("java.class.path")
        return "\"$java\" -cp \"$classpath\" org.mindcraftce.mindcraftUnleashed.client.llm.acp.FakeAcpAgent mcp"
    }

    private fun schemasFor(vararg names: String): List<ToolSchema> = names.map {
        ToolSchema(function = ToolFunction(it, "test tool", buildJsonObject { put("type", "object") }))
    }

    @Test
    fun testAgentReachesBridgeOverHTTP() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = true,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir)

        val response = client.chatCompletion(
            messages = listOf(ChatMessage("user", "do the thing")),
            tools = schemasFor("echoTool"),
        )

        assertFalse(response.isError, "unexpected error: ${response.content}")
        val content = response.content ?: ""
        assertTrue("version=2025-06-18" in content, "was: $content")
        assertTrue("tools=1;first=echoTool" in content, "was: $content")
        assertTrue("""result=did:echoTool:{"msg":"hi"}""" in content, "was: $content")
        assertEquals(1, response.externalToolCalls)
        assertEquals(listOf("echoTool" to """{"msg":"hi"}"""), executor.calls)
        assertFalse(McpToolBridge.isOpenWindowTool("echoTool"))
    }

    @Test
    fun withoutAcpExposeToolsNoMCPServerIsAdvertised() = runBlocking {
        val config = LlmConfig(
            provider = "acp",
            acpCommand = fakeAgentCommand(),
            acpExposeTools = false,
            timeoutSeconds = 30,
        )
        val client = AcpClient(config, cwdOverride = workDir)
        val response = client.chatCompletion(listOf(ChatMessage("user", "hi")))
        assertFalse(response.isError, "unexpected error: ${response.content}")
        assertEquals("mcp:no-server-advertised", response.content)
        assertEquals(0, response.externalToolCalls)
    }
}
