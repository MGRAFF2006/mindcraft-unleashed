package org.mindcraftce.mindcraftUnleashed.core.tools

enum class ToolStatus {
    OK, PARTIAL, FAILED, BLOCKED, CANCELLED;

    val wire: String get() = name.lowercase()
}

data class ToolResult(
    val status: ToolStatus,
    val text: String,
    val code: String? = null,
    val blocker: String? = null,
) {
    val succeeded: Boolean get() = status == ToolStatus.OK || status == ToolStatus.PARTIAL

    fun firstLine(): String = text.lineSequence().first().trim()

    fun mapText(transform: (String) -> String) = copy(text = transform(text))

    companion object {
        fun ok(text: String, code: String? = null) = ToolResult(ToolStatus.OK, text, code)
        fun partial(text: String, code: String? = null) = ToolResult(ToolStatus.PARTIAL, text, code)
        fun failed(text: String, code: String) = ToolResult(ToolStatus.FAILED, text, code)
        fun cancelled(text: String, code: String = ToolCodes.CANCELLED) = ToolResult(ToolStatus.CANCELLED, text, code)
        fun blocked(text: String, blocker: String, code: String) = ToolResult(ToolStatus.BLOCKED, text, code, blocker)

        fun fromText(text: String): ToolResult {
            val blocker = blockerIn(text)
            return when {
                text.startsWith("Error") -> ToolResult(ToolStatus.FAILED, text, ToolCodes.ERROR, blocker)
                blocker != null -> ToolResult(ToolStatus.BLOCKED, text, ToolCodes.BLOCKED, blocker)
                else -> ToolResult(ToolStatus.OK, text)
            }
        }

        private fun blockerIn(text: String): String? =
            text.lineSequence().firstOrNull { it.trimStart().startsWith("Blocker:") }
                ?.trim()?.removePrefix("Blocker:")?.trim()
    }
}

object ToolCodes {
    const val ERROR = "error"
    const val BLOCKED = "blocked"
    const val BAD_ARGS = "bad_args"
    const val NOT_CONNECTED = "not_connected"
    const val NO_BARITONE = "no_baritone"
    const val UNKNOWN_TOOL = "unknown_tool"
    const val NOT_GRANTED = "not_granted"
    const val SKIPPED = "skipped"
    const val CANCELLED = "cancelled"
    const val INTERRUPTED = "interrupted"
    const val ACTION_TIMEOUT = "action_timeout"

    const val EMPTY_BRANCH = "empty_branch"
    const val NOT_FOUND = "not_found"
    const val UNREACHABLE = "unreachable"
    const val TIMEOUT = "timeout"
    const val TOO_FAR = "too_far"
    const val WRONG_DIMENSION = "wrong_dimension"
    const val REPEATED_FAILURE = "repeated_failure"

    const val MISSING_TOOL = "missing_tool"
    const val MISSING_ITEM = "missing_item"
    const val NO_TARGET_DROPS = "no_target_drops"
    const val CRAFT_FAILED = "craft_failed"
    const val SMELT_FAILED = "smelt_failed"
    const val PLACE_FAILED = "place_failed"
    const val STATION_EXISTS = "station_exists"
    const val OWN_BUILD = "own_build"
    const val ENGAGE_FAILED = "engage_failed"
    const val OPEN_FAILED = "open_failed"
    const val INCOMPLETE = "incomplete"
    const val NO_PROGRESS = "no_progress"
    const val HOOKED_ENTITY = "hooked_entity"
}
