package org.mindcraftce.mindcraftUnleashed.client.hud

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.level.LightLayer
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

class HudState(
    val agent: Agent,
    val client: Minecraft,
    val feed: HudFeed,
    val now: Long,
) {
    val player: LocalPlayer? = client.player

    val name: String = agent.profile.name
    private val cfg = agent.config
    val behavior = cfg.behavior
    val brainModel: String = agent.llmConfig.model
    val taskModel: String = agent.taskModelLabelFor(agent.currentDirective)
    val rpModel: String = agent.rpLlmConfig.model

    val paused: Boolean = BrainEventBus.isPaused.get()
    val processing: Boolean = agent.isProcessing
    val acting: Boolean = agent.actionManager.isBusy
    val currentAction: String? = agent.actionManager.currentAction
    val actionAgeMs: Long = agent.actionManager.currentActionAgeMs

    val goal = agent.goalManager.getActiveGoal()
    val goals = agent.goalManager.getAllGoals()
    val directive = agent.currentDirective
    val selfGoal: String? = agent.selfPrompter.currentGoal
    val dormant: Boolean = agent.selfPrompter.dormant

    val baritone: Boolean = agent.navigation.isAvailable
    val pathStatus = if (baritone) agent.navigation.getStatus() else null
    val pathProgressing: Boolean = agent.navigation.madeProgressWithin(5_000)

    val dimension: String = client.level?.dimension()?.identifier()?.path ?: "?"
    val biome: String = agent.worldReader.getBiome()
    val timeRaw: Long = agent.worldReader.getTimeOfDay()
    val timeName: String = agent.worldReader.getTimeOfDayName()
    val weather: String = agent.worldReader.getWeather()
    val pos = player?.blockPosition()
    val yaw: Float = player?.yRot ?: 0f

    val blockLight: Int = run {
        val w = client.level
        val p = pos
        if (w != null && p != null) w.getBrightness(LightLayer.BLOCK, p) else 15
    }

    val stateLabel: String = when {
        paused -> "PAUSED"
        acting -> currentAction ?: "acting"
        processing -> "thinking"
        feed.brainBusy -> "deciding"
        else -> "idle"
    }
    val stateColor: Int = when {
        paused -> HudTheme.GOLD
        acting -> HudTheme.TASK
        processing -> HudTheme.TASK
        feed.brainBusy -> HudTheme.BRAIN
        else -> HudTheme.FG3
    }

    val streaming: Boolean get() = now - feed.lastTokenAt < 450
}
