package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object ReportGapTool : Tool {
    override val name = "reportGap"
    override val description = "Report something a mod's pack is missing so the pack developer adds it in the background: " +
        "a machine, screen or item you cannot use or read, a question about a mod you could not answer, or a player's " +
        "correction about a mod. Then carry on with what you can do; you get a note when it is fixed"
    override val parameters = listOf(
        ToolParameter("mod", "string", "The mod id (the namespace of its items, like 'somemod' in somemod:press)"),
        ToolParameter("what", "string", "What is missing, in one line, with the block or item id"),
        ToolParameter("kind", "string", "missing (a capability), question (you could not answer) or correction (a player corrected you)",
            required = false, enum = listOf("missing", "question", "correction")),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val mod = args.stringArg("mod")?.trim()?.lowercase()?.substringBefore(':') ?: return "reportGap needs a mod"
        val what = args.stringArg("what")?.trim()?.takeIf { it.isNotEmpty() } ?: return "reportGap needs what is missing"
        if (mod == "minecraft" || !Platform.INSTANCE.isModLoaded(mod)) return "No loaded mod '$mod'; use the namespace of the mod's ids."
        val kind = args.stringArg("kind")?.lowercase()?.takeIf { it in setOf("missing", "question", "correction") } ?: "missing"
        val g = agent.gaps.report(mod, kind, what)
        return "Noted for the pack developer (gap ${g.id}, seen ${g.count}x). Carry on with what you can do now, " +
            "or call pauseGoal(waitingOn=\"${g.id}\") to park a blocked goal until it is fixed."
    }
}
