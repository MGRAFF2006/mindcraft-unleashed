package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.doubleArg
import kotlinx.coroutines.delay
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

// renders a frame and stashes it for the task loop instead of base64 in the tool result
object CaptureViewTool : Tool {
    override val name = "captureView"
    override val description =
        "Capture an image of what you currently see, attached to the next message. " +
            "Optionally turn to a yaw/pitch first."
    override val parameters = listOf(
        ToolParameter("yaw", "number",
            "Optional: turn to this yaw first (degrees: 0=south, 90=west, 180=north, 270=east)",
            required = false),
        ToolParameter("pitch", "number",
            "Optional: tilt to this pitch first (degrees: -90=straight up, 90=straight down)",
            required = false)
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        if (!agent.config.vision.enabled) return "Vision is disabled (vision.enabled=false)."
        val llmCfg = agent.taskLlmConfigFor(agent.currentDirective)
        if (!llmCfg.supportsVision) {
            return "The current model endpoint is not marked vision-capable " +
                "(llm.supportsVision=false), so the image would be dropped and none was captured."
        }
        val yaw = args.doubleArg("yaw")?.toFloat()
        val pitch = args.doubleArg("pitch")?.toFloat()
        if (yaw != null || pitch != null) {
            onMainThread {
                val player = agent.client.player ?: return@onMainThread
                yaw?.let { player.yRot = it }
                pitch?.let { player.xRot = it.coerceIn(-90f, 90f) }
            }
            delay(150)
        }
        val frame = agent.vision.captureNow(maxAgeMs = 0)
            ?: return "Could not render a frame (no world loaded?)."
        agent.vision.noteConsumed()
        agent.stashVisionFrame(agent.vision.toAttachment(frame))
        return "View captured (${frame.width}x${frame.height}, source=${frame.source}). " +
            "The image is attached to the next message."
    }

}
