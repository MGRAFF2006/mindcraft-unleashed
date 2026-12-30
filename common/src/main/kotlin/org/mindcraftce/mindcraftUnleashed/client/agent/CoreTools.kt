package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.BuildTool
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig

object CoreTools {
    val DEFAULT_CORE_TOOLS = setOf(
        "goToBlock", "goToBlockType", "goToPlayer", "goToYLevel", "goToWaypoint", "followPlayer", "explore",
        "mine", "obtain", "collect", "farm",
        "craft", "smelt",
        "equip", "eat", "sleep", "shelter", "drop", "container",
        "placeBlock", "activateBlock",
        "huntEntity", "flee",
        "findBlocks"
    )

    val CORE_DIRECTIVE_TOOLS = setOf(
        "taskDone", "taskBlocked",
        "remember", "recall",
        "findTools", "useTool",
        "knowledge", "recipe"
    )

    val CORE_SCRIPT_TOOLS = setOf("runScript", "scriptApi")

    // A Brain turn can evict the worker prefix on local Gemma. Keep these
    // specialist schemas out of each cold request and discover them via findTools.
    internal val ON_DEMAND_TOOLS = setOf("activateBlock", "container", "farm", "followPlayer")

    internal fun useCompactSchema(config: LlmConfig): Boolean =
        config.nativeToolCalls && config.provider.equals("local", ignoreCase = true) &&
            config.model.equals("gemma4-it:12b", ignoreCase = true)

    internal fun workerTools(config: LlmConfig?, scriptAvailable: Boolean, includeCaptureView: Boolean): Set<String> {
        val core = frozenCoreTools(scriptAvailable, includeCaptureView)
        return if (config != null && useCompactSchema(config)) core - ON_DEMAND_TOOLS else core
    }

    private val construction = Regex("""\b(build|building|construct|construction|shelter|hut|house|walls?|floor|roof|platform|staircase)\b""", RegexOption.IGNORE_CASE)

    internal fun survivalTools(tools: Set<String>, directive: TaskDirective?, paused: Boolean): Set<String> {
        if (paused || directive == null) return tools
        return if (construction.containsMatchIn(directive.objective + " " + directive.briefing)) tools + "build" else tools
    }

    // Only advertise generated shapes here. File imports still require deliberate discovery.
    private object ShapeTool : Tool by BuildTool {
        override val description = "Build or finish a whole floor, walls or shell in one call. Give the same origin when resuming."
        override val parameters = BuildTool.parameters.filterNot { it.name == "file" }.map {
            when (it.name) {
                "shape" -> it.copy(enum = it.enum?.minus("file"))
                "material" -> it.copy(required = true, description = "Block from inventory, e.g. cobblestone")
                else -> it
            }
        }
    }

    internal fun schemas(names: Set<String>) = if ("build" !in names) ToolRegistry.toSchemas(names)
        else ToolRegistry.schemasFor(ToolRegistry.all().filter { it.name in names }.map {
            if (it === BuildTool) ShapeTool else it
        })

    // core tools in brain directive mode, fixed so the prefix caches
    fun frozenCoreTools(scriptAvailable: Boolean, includeCaptureView: Boolean): Set<String> = buildSet {
        addAll(DEFAULT_CORE_TOOLS)
        addAll(CORE_DIRECTIVE_TOOLS)
        if (scriptAvailable) addAll(CORE_SCRIPT_TOOLS)
        if (includeCaptureView) add("captureView")
    }
}
