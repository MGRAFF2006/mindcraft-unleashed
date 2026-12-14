package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ChatTool : Tool {
    override val name = "chat"
    override val description = "Send a chat message to all players"
    override val parameters = listOf(
        ToolParameter("message", "string", "The message to send")
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val message = args.stringArg("message") ?: return "No message provided"
        // goes through the rp voice which can drop redundant narration
        val sent = agent.speak(message, fromTask = true)
        return if (sent) "Message sent: $message"
        else "Message suppressed by voice filter (judged redundant/narration); it was not sent."
    }
}
