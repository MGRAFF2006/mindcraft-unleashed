package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

internal fun combatReport(outcome: String): String =
    if (outcome == org.mindcraftce.mindcraftUnleashed.client.skills.LOST_SIGHT) "Blocker: $outcome" else outcome

object KiteTool : Tool {
    override val name = "kite"
    override val description =
        "Fight an entity while keeping distance: retreat when it gets close, close in when too far, " +
        "attacking in the sweet spot. Good for dangerous melee mobs."
    override val parameters = listOf(
        ToolParameter("entityType", "string", "Entity type to kite, like 'zombie', 'skeleton'"),
        ToolParameter("minRange", "integer", "Back off if the target gets closer than this", required = false),
        ToolParameter("maxRange", "integer", "Close in if the target is farther than this", required = false),
        ToolParameter("durationSec", "integer", "How long to keep kiting, in seconds", required = false)
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val entityType = args.stringArg("entityType") ?: return "No entity type provided"
        val minRange = args.intArg("minRange") ?: 2
        val maxRange = args.intArg("maxRange") ?: 3
        val durationSec = args.intArg("durationSec") ?: 30
        val entity = agent.worldReader.findNearestEntity(entityType)
            ?: return if (agent.fairPlay) "Blocker: No visible $entityType." else "No '$entityType' found nearby"
        return combatReport(agent.combat.kite(entity, minRange, maxRange, durationSec * 1000L))
    }
}
