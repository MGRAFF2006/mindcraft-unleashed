package org.mindcraftce.mindcraftUnleashed.core.vision

import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec

object CaptureViewSpec : ToolSpec {
    override val name = "captureView"
    override val description = "Capture a first-person image, attached to your next message. Optionally aim at a yaw and pitch."
    override val parameters = listOf(
        ToolParameter("yaw", "number", "Degrees: 0=south, 90=west, 180=north, 270=east", required = false),
        ToolParameter("pitch", "number", "Degrees: -90=up, 90=down", required = false)
    )
    override val isAction = false
}
