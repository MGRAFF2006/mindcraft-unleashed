package org.mindcraftce.mindcraftUnleashed.client.tools

import org.mindcraftce.mindcraftUnleashed.client.skills.Navigation
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

fun ToolResult.Companion.ofPath(
    result: PathResult,
    text: String,
    failedCode: String = ToolCodes.UNREACHABLE,
    cause: StopCause? = null,
): ToolResult = when (result) {
    PathResult.SUCCESS -> ok(text)
    PathResult.CANCELLED -> if (cause?.kind == StopKind.HAZARD)
        blocked(text, cause.detail, ToolCodes.BLOCKED) else cancelled(text)
    PathResult.TIMEOUT -> failed(text, ToolCodes.TIMEOUT)
    PathResult.TOO_FAR -> failed(text, ToolCodes.TOO_FAR)
    PathResult.NO_BARITONE -> failed(text, ToolCodes.NO_BARITONE)
    PathResult.FAILED -> failed(text, failedCode)
}

fun Navigation.failureResult(result: PathResult, subject: String, cause: StopCause? = null): ToolResult =
    ToolResult.ofPath(result, describeFailure(result, subject, cause), if (sawUnreachable) ToolCodes.UNREACHABLE else ToolCodes.NOT_FOUND, cause)

