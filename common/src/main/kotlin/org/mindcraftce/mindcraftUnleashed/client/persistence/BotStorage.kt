package org.mindcraftce.mindcraftUnleashed.client.persistence

import org.mindcraftce.mindcraftUnleashed.core.FileJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystyleSnapshot
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.*

class BotStorage(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftStorage")

    private val stateFile: Path
        get() = agent.dataDir.resolve("bot-state.json")

    fun save() {
        try {
            val state = BotStateData(
                version = 7,
                name = agent.profile.name,
                memoryBank = agent.memoryBank.toJson(),
                relationships = agent.relationships.toJson(),
                historySummary = agent.history.getSummary(),
                brainSummary = agent.brain.getSummary(),
                goals = agent.goalManager.toSerializable(),
                containerMemory = agent.containerMemory.toJson(),
                episodicMemory = agent.episodicMemory.toJson(),
                playstyle = agent.playstyle.snapshot(),
                lastSaved = Instant.now().toString()
            )
            stateFile.parent.createDirectories()
            stateFile.writeText(FileJson.encodeToString(BotStateData.serializer(), state))
            logger.info("Bot state saved to $stateFile")
        } catch (e: Exception) {
            logger.error("Failed to save bot state", e)
        }
    }

    fun loadIfExists() {
        if (!stateFile.exists()) return
        try {
            val state = FileJson.decodeFromString(BotStateData.serializer(), stateFile.readText())
            agent.memoryBank.loadFromJson(state.memoryBank)
            state.relationships?.let { agent.relationships.loadFromJson(it) }
            state.containerMemory?.let { agent.memoryBank.world.importLegacyContainers(it) }
            state.historySummary?.let { agent.history.restoreSummary(it) }
            state.brainSummary?.let { agent.brain.restoreSummary(it) }
            state.episodicMemory?.let { agent.episodicMemory.loadFromJson(it) }
            state.playstyle?.let { agent.playstyle.restore(it) }
            if (state.goals.isNotEmpty()) agent.goalManager.loadFrom(state.goals)
            logger.info("Bot state loaded from $stateFile")
        } catch (e: Exception) {
            logger.error("Failed to load bot state", e)
        }
    }
}

@Serializable
data class BotStateData(
    val version: Int,
    val name: String,
    val memoryBank: JsonObject,
    val relationships: JsonObject? = null,
    val historySummary: String? = null,
    val brainSummary: String? = null,
    val goals: List<Goal> = emptyList(),
    val containerMemory: JsonObject? = null,
    val episodicMemory: JsonObject? = null,
    val playstyle: PlaystyleSnapshot? = null,
    val lastSaved: String
)
