package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.tools.TaskToolContracts
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object UseToolTool : TypedTool, ToolSpec by TaskToolContracts.USE_TOOL {
    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val directive = agent.taskLoop.turnDirective ?: agent.currentDirective
        return dispatch(
            rawName = args.stringArg("name"),
            rawArgs = args.stringArg("args"),
            directive = directive,
            lookup = ToolRegistry::get,
            runner = { tool, parsed -> agent.runTool(tool, parsed) }
        )
    }

    internal suspend fun dispatch(
        rawName: String?,
        rawArgs: String?,
        directive: TaskDirective?,
        lookup: (String) -> Tool?,
        runner: suspend (Tool, Map<String, Any?>) -> ToolResult
    ): ToolResult {
        val name = rawName?.let(ToolGrants::normalizeToolName)?.takeIf { it.isNotBlank() }
            ?: return ToolResult.failed("useTool needs a 'name' (call findTools first to discover tool names).", ToolCodes.BAD_ARGS)

        if (name == TaskToolContracts.USE_TOOL.name) {
            return ToolResult.failed("Refused: useTool cannot invoke itself recursively.", ToolCodes.BAD_ARGS)
        }

        val target = lookup(name)
            ?: return ToolResult.failed(
                "Unknown tool: $name. Call findTools(query=...) to discover specialist, mod, and skill tools.",
                ToolCodes.UNKNOWN_TOOL
            )

        val brainGranted = directive?.allowedTools.orEmpty()
        if (directive != null && name in ToolGrants.BRAIN_ONLY && name !in brainGranted) {
            return ToolResult.failed(
                "'$name' is not granted for this task and only the Brain grants it; if the objective needs it, call taskBlocked(reason=\"need $name: ...\").",
                ToolCodes.NOT_GRANTED
            )
        }
        if (directive != null && name in ToolGrants.BRAIN_OWNED && name !in brainGranted) {
            return ToolResult.failed(
                "The Brain owns chat and goals; call taskDone or taskBlocked instead.",
                ToolCodes.NOT_GRANTED
            )
        }

        val parsedArgs = parseJsonArgs(rawArgs)
            ?: return ToolResult.failed(
                "useTool 'args' must be a JSON object string (like '{\"item\":\"bread\"}').",
                ToolCodes.BAD_ARGS
            )

        return runner(target, parsedArgs)
    }

    private fun parseJsonArgs(rawArgs: String?): Map<String, Any?>? {
        val trimmed = rawArgs?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyMap()
        val elem = runCatching { LenientJson.parseToJsonElement(trimmed) }.getOrNull() ?: return null
        if (elem !is JsonObject) return null
        return parseToolArgs(trimmed)
    }
}
