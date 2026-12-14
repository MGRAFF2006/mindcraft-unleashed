package org.mindcraftce.mindcraftUnleashed.client.agent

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

    // core tools in brain directive mode, fixed so the prefix caches
    fun frozenCoreTools(scriptAvailable: Boolean, includeCaptureView: Boolean): Set<String> = buildSet {
        addAll(DEFAULT_CORE_TOOLS)
        addAll(CORE_DIRECTIVE_TOOLS)
        if (scriptAvailable) addAll(CORE_SCRIPT_TOOLS)
        if (includeCaptureView) add("captureView")
    }
}
