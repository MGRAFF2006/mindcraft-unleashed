package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.MemoryBank
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.EpisodicMemory
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolSpec
import org.mindcraftce.mindcraftUnleashed.core.tools.WorldMemoryTools

object RecallTool : Tool, ToolSpec by WorldMemoryTools.RECALL {
    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val includeEpisodes = agent.config.behavior.agentMode != AgentMode.HELPER
        return WorldMemoryTools.run(
            name = name,
            args = args,
            memory = agent.memoryBank.world,
            currentPos = { agent.currentWorldPos() },
            extraWaypoints = {
                if (agent.navigation.isAvailable) agent.navigation.getWaypoints().map { wp ->
                    "${wp.name} (${wp.tag.name.lowercase()}): (${wp.location.x}, ${wp.location.y}, ${wp.location.z})"
                } else emptyList()
            },
            episodicMemory = if (includeEpisodes) agent.episodicMemory else null
        ) ?: "No memories saved"
    }

    internal fun formatSearch(name: String, memoryBank: MemoryBank, episodicMemory: EpisodicMemory?): String =
        WorldMemoryTools.run(
            name = RecallTool.name,
            args = mapOf("name" to name),
            memory = memoryBank.world,
            episodicMemory = episodicMemory
        ) ?: "No memory found for '$name'"

    internal fun formatAll(
        waypoints: List<String>,
        memoryBank: MemoryBank,
        episodicMemory: EpisodicMemory?
    ): String {
        val memory = memoryBank.allLocations()
            .filter { (name, _) -> waypoints.none { it.startsWith(name) } }
            .map { (name, pos) -> "$name (memory): (${pos.x}, ${pos.y}, ${pos.z})" }
        val locations = waypoints + memory
        val notes = memoryBank.allNotes().map { (k, v) -> "$k: $v" }
        val diary = episodicMemory?.toCompactText(limit = 8).orEmpty()
        if (locations.isEmpty() && notes.isEmpty() && diary.isEmpty()) {
            return if (episodicMemory == null) "No waypoints or notes saved" else "No waypoints, notes, or memories saved"
        }
        return buildString {
            if (locations.isNotEmpty()) appendLine("Waypoints:\n${locations.joinToString("\n")}")
            if (notes.isNotEmpty()) appendLine("Notes:\n${notes.joinToString("\n")}")
            if (diary.isNotEmpty()) appendLine("Memories:\n$diary")
        }.trim()
    }
}
