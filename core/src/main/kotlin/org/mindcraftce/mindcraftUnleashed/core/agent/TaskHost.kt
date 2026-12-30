package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CoroutineScope
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

interface TaskHost<T : ToolSpec> : AgentHost {
    val scope: CoroutineScope
    val behavior: BehaviorConfig
    val history: History
    val goalManager: GoalManager
    val decisions: DecisionService
    val currentDirective: TaskDirective?
    val llmPaused: Boolean

    fun taskLlmConfigFor(directive: TaskDirective?): LlmConfig
    fun taskLlmFor(directive: TaskDirective?): LlmClient
    fun taskModelLabelFor(directive: TaskDirective?): String

    // returned as separate messages, most static first
    fun buildSystemPrompt(directive: TaskDirective?): List<String>
    // null if the host puts the directive in the system prompt
    fun buildDirectiveMessage(directive: TaskDirective): String? = null
    fun buildStateSnapshot(): String
    fun inventoryText(): String

    suspend fun autoVisionFrame(config: LlmConfig): ImageAttachment?
    fun drainPendingVisionFrame(): ImageAttachment?
    suspend fun decisionFrame(): ImageAttachment?

    fun toolSchemas(directive: TaskDirective?): List<ToolSchema>
    // null means all registered tools are allowed
    fun availableTools(directive: TaskDirective?): Set<String>?
    fun findTool(name: String): T?
    suspend fun runTaskTool(tool: T, args: Map<String, Any?>): ToolResult

    fun onWorkerFailure(owner: TaskDirective?) {}
    fun noteBlocker(text: String)
    fun signalTaskComplete(summary: String?)
    fun signalTaskBlocked(reason: String)
    fun scheduleGoalCheck()
    suspend fun sendChatRp(message: String, targetPlayer: String? = null, fromTask: Boolean = false): Boolean
}
