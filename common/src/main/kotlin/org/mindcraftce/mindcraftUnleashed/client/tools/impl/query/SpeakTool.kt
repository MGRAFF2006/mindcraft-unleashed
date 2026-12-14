package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceOutput

// only registered when voice.enabled is true
object SpeakTool : Tool {
    override val name = "speak"
    override val description = "Say something out loud on the voice chat instead of typing it (players nearby hear it). " +
        "Use priority=important for warnings that must not be cut off."
    override val parameters = listOf(
        ToolParameter("message", "string", "What to say, one or two short sentences"),
        ToolParameter("target", "string", "Player it is meant for (optional)", required = false),
        ToolParameter("priority", "string", "normal (default) or important", required = false, enum = listOf("normal", "important")),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val message = args.stringArg("message")?.takeIf { it.isNotBlank() } ?: return "No message provided"
        val priority = if (args.stringArg("priority").equals("important", ignoreCase = true)) VoiceOutput.Priority.IMPORTANT else VoiceOutput.Priority.NORMAL
        return agent.speakAloud(message, args.stringArg("target")?.takeIf { it.isNotBlank() }, priority)
    }
}
