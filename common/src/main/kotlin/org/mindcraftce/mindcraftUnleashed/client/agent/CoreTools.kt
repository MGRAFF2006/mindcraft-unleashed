package org.mindcraftce.mindcraftUnleashed.client.agent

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
    internal val ON_DEMAND_TOOLS = setOf("activateBlock", "container", "farm", "followPlayer", "huntEntity")

    internal fun useCompactSchema(config: LlmConfig): Boolean =
        config.nativeToolCalls && config.provider.equals("local", ignoreCase = true) &&
            config.model.equals("gemma4-it:12b", ignoreCase = true)

    internal fun workerTools(config: LlmConfig?, scriptAvailable: Boolean, includeCaptureView: Boolean): Set<String> {
        val core = frozenCoreTools(scriptAvailable, includeCaptureView)
        return if (config != null && useCompactSchema(config)) core - ON_DEMAND_TOOLS else core
    }

    // core tools in brain directive mode, fixed so the prefix caches
    fun frozenCoreTools(scriptAvailable: Boolean, includeCaptureView: Boolean): Set<String> = buildSet {
        addAll(DEFAULT_CORE_TOOLS)
        addAll(CORE_DIRECTIVE_TOOLS)
        if (scriptAvailable) addAll(CORE_SCRIPT_TOOLS)
        if (includeCaptureView) add("captureView")
    }
}
