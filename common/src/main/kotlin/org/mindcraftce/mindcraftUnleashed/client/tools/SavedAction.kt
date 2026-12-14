package org.mindcraftce.mindcraftUnleashed.client.tools

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

@Serializable
data class SavedActionData(
    val name: String,
    val description: String,
    val parameters: List<ToolParameter> = emptyList(),
    val code: String,
    // 0 = behavior.scriptTimeoutMs
    val timeoutSeconds: Int = 0,
    val tags: List<String> = emptyList(),
    val mod: String? = null,
    val successCount: Int = 0,
    val failCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val lastError: String? = null,
    val lastUsedAt: Long = 0L
) {
    val isDegraded: Boolean get() = consecutiveFailures >= DEGRADED_FAILURE_THRESHOLD

    companion object {
        const val DEGRADED_FAILURE_THRESHOLD = 3
    }
}

class SavedActionTool(val data: SavedActionData) : TypedTool {
    override val name = data.name
    override val description = data.description
    override val parameters = data.parameters
    override val isAction = true

    override fun timeoutFor(agent: Agent, args: Map<String, Any?>): Long =
        if (data.timeoutSeconds > 0) data.timeoutSeconds * 1000L + 5_000 else 0

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val output = agent.scriptEngine.execute(
            data.code,
            args,
            if (data.timeoutSeconds > 0) data.timeoutSeconds * 1000L else null
        )
        return toToolResult(output)
    }

    companion object {
        private const val SCRIPT_LOG_DELIMITER = "\n--- log ---\n"

        internal fun toToolResult(output: String): ToolResult {
            val head = output.substringBefore(SCRIPT_LOG_DELIMITER)
            return when {
                head.startsWith("Script timed out") -> ToolResult.failed(output, ToolCodes.ACTION_TIMEOUT)
                head.startsWith("Script error:") ||
                    head.startsWith("Script rejected:") ||
                    head.startsWith("Scripting not installed:") ||
                    head.startsWith("Error:", ignoreCase = true) -> ToolResult.failed(output, ToolCodes.ERROR)
                else -> {
                    val classified = ToolResult.fromText(head)
                    // don't fail on harmless output like "Errors found: 0" that has no "Error:"
                    if (classified.code == ToolCodes.ERROR &&
                        head.startsWith("Error", ignoreCase = true) &&
                        !head.startsWith("Error:", ignoreCase = true) &&
                        !head.startsWith("Error ", ignoreCase = true)
                    ) {
                        ToolResult.ok(output)
                    } else {
                        classified.mapText { output }
                    }
                }
            }
        }

        internal fun healthTag(data: SavedActionData): String? {
            if (data.isDegraded) {
                val err = data.lastError?.replace('\n', ' ')?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
                return if (err != null) {
                    "[DEGRADED: ${data.consecutiveFailures}x consecutive failures, last: $err]"
                } else {
                    "[DEGRADED: ${data.consecutiveFailures}x consecutive failures]"
                }
            }
            val total = data.successCount + data.failCount
            if (total > 0) {
                return if (data.consecutiveFailures > 0) {
                    "[${data.successCount}/$total ok, ${data.consecutiveFailures} recent fail]"
                } else {
                    "[${data.successCount}/$total ok]"
                }
            }
            return null
        }

        internal fun decorateResult(result: ToolResult, updated: SavedActionData?): ToolResult {
            if (updated == null || result.succeeded || !updated.isDegraded) return result
            val warning = "[SKILL HEALTH WARNING: '${updated.name}' has failed ${updated.consecutiveFailures}x in a row - " +
                "fix/overwrite it with saveSkill or use another approach]"
            return result.mapText { "$it\n$warning" }
        }
    }
}
