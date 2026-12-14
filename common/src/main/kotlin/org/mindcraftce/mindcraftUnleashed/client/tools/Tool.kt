package org.mindcraftce.mindcraftUnleashed.client.tools

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

interface Tool : ToolSpec {
    val timeoutMs: Long get() = 0

    // 0 = behavior.actionTimeoutMs
    fun timeoutFor(agent: Agent, args: Map<String, Any?>): Long = timeoutMs

    suspend fun execute(agent: Agent, args: Map<String, Any?>): String

    suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult = ToolResult.fromText(execute(agent, args))
}

interface TypedTool : Tool {
    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String = perform(agent, args).text
}
