package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ToolSchema
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

interface BrainHost<T : ToolSpec> : AgentHost {
    val behavior: BehaviorConfig
    val goalManager: GoalManager
    val lastDirectiveAt: Long
    val isProcessing: Boolean
    val selfPrompterDormant: Boolean
    // true while death recovery is running, only player wakes can replace it
    val recoveryInFlight: Boolean

    val llmPaused: Boolean
    val brainLlm: LlmClient
    fun brainLlmFor(
        demand: ModelDemand,
        hasVisionFrame: Boolean = false,
        excludeModelIds: Set<String> = emptySet()
    ): LlmClient = brainLlm
    fun brainModelIdFor(
        demand: ModelDemand,
        hasVisionFrame: Boolean = false,
        excludeModelIds: Set<String> = emptySet()
    ): String? = null
    fun brainNativeToolCallsFor(
        demand: ModelDemand,
        hasVisionFrame: Boolean = false,
        excludeModelIds: Set<String> = emptySet()
    ): Boolean = brainNativeToolCalls
    val brainSummarizer: LlmClient get() = brainLlm
    val brainNativeToolCalls: Boolean
    // Opt in only for routine handoffs where a second adviser would delay the worker.
    suspend fun limitStepAdvice(): Boolean = false
    fun brainToolSchemas(): List<ToolSchema>
    fun findBrainTool(name: String): T?
    fun brainSystemPrompt(): String
    // refreshes world pulse on the game thread before a turn
    suspend fun prepareBrainTurn() {}
    fun brainStatusNote(wakeNote: String?): String
    suspend fun brainVisionFrame(): ImageAttachment? = null
    // one-shot frame captured by a brain tool like captureView for the next request
    fun drainBrainVisionFrame(): ImageAttachment? = null

    val currentObjective: String?
    val currentAction: String?
    val currentActionAgeMs: Long
    val actionBusy: Boolean
    fun madeProgressWithin(ms: Long): Boolean

    // returns "continue", "done" or "blocked" from the decision model, or null
    suspend fun routineTaskStatus(): String?
    fun continueTask(note: String)

    fun consumeLastBlocker(): String?
    suspend fun submitBrainDirective(directive: TaskDirective): String?
    suspend fun runBrainTool(tool: T, args: Map<String, Any?>): String
}
