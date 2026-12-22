package org.mindcraftce.mindcraftUnleashed.client.api

import com.sun.net.httpserver.HttpServer
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.config.ApiConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.Executors

class ApiServer(private val agent: Agent, private val config: ApiConfig) {
    private val logger = LoggerFactory.getLogger("MindcraftAPI")
    private var server: HttpServer? = null

    fun start() {
        if (!config.enabled) return
        try {
            val addr = InetSocketAddress(config.bindAddress, config.port)
            if (!addr.address.isLoopbackAddress && config.authKey.isBlank()) {
                logger.warn("API server is bound to ${config.bindAddress} with no authKey set; " +
                    "anyone on the network can control the bot. Set api.authKey or bind 127.0.0.1.")
            }
            server = HttpServer.create(addr, 0).apply {
                executor = Executors.newCachedThreadPool { r -> Thread(r, "mindcraft-api").apply { isDaemon = true } }
                ApiRoutes.register(this, agent, config.authKey)
                SseHandler.register(this, config.authKey)
                DashboardHandler.register(this)
                McpToolBridge.register(this, config.authKey)
                start()
            }
            McpToolBridge.attach(AgentMcpExecutor(agent), config.port, config.authKey)
            logger.info("API server started; dashboard at http://localhost:${config.port}/")
        } catch (e: Exception) {
            logger.error("Failed to start API server", e)
        }
    }

    fun stop() {
        McpToolBridge.detach()
        server?.stop(0)
        logger.info("API server stopped")
    }
}

private class AgentMcpExecutor(private val agent: Agent) : McpToolExecutor {
    override val perTurnCap: Int get() = agent.config.behavior.maxCommandsPerResponse

    override fun schemas(allowed: Set<String>?): List<ToolSchema> = ToolRegistry.toSchemas(allowed)

    override suspend fun execute(name: String, argsJson: String): String =
        agent.taskLoop.runExternalToolCall(name, parseToolArgs(argsJson))
}
