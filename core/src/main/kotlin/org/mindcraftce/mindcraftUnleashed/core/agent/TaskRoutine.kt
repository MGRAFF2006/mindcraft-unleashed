package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

internal typealias RoutineDispatch = suspend (ToolSpec, Map<String, Any?>) -> ToolResult

/** A short, state-checked run of ordinary worker tools. Never a source of tool grants. */
internal class TaskRoutine(
    val directive: TaskDirective,
    val goalId: String,
    val close: () -> Unit = {},
    val advice: () -> String? = { null },
    // A one-action routine can verify its receipt even when the action spent the last command.
    val verify: (suspend () -> String?)? = null,
    val recheck: suspend (String) -> String? = { null },
    val canContinue: (ToolResult) -> Boolean = { false },
    // Carry the originating guard through intervention and tool resolution, even if Stop retires this routine.
    val dispatch: RoutineDispatch? = null,
    val next: suspend () -> RoutineStep
) {
    fun withAdvice(message: String): String {
        val note = advice()?.takeIf(String::isNotBlank)?.take(480) ?: return message
        return "$message\nOptional earlier suggestion. Re-check against live state: $note"
    }
}

internal sealed interface RoutineStep {
    data class Call(val name: String, val args: Map<String, Any?>) : RoutineStep
    data class ContinueWithWorker(val briefing: String) : RoutineStep
    data class Done(val summary: String) : RoutineStep
    data class Blocked(val reason: String) : RoutineStep
}
