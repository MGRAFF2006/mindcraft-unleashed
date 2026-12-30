package org.mindcraftce.mindcraftUnleashed.client.hud

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

internal enum class HudMode(val label: String) {
    COMPACT("Compact"), DETAILED("Detailed"), HIDDEN("Hidden")
}

internal class HudDisplay {
    private var lastVisible = HudMode.COMPACT
    var mode = HudMode.COMPACT
        set(value) {
            if (value != HudMode.HIDDEN) lastVisible = value
            field = value
        }

    fun toggle() {
        mode = if (mode == HudMode.HIDDEN) lastVisible else HudMode.HIDDEN
    }
}

private val wordBoundary = Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])")

internal fun actionLabel(action: String?, ageMs: Long, paused: Boolean, busy: Boolean): String {
    if (action.isNullOrBlank()) return when {
        paused -> "Paused"
        busy -> "Planning"
        else -> "Idle"
    }
    val words = when (action) {
        "mine" -> "Mining"
        "obtain" -> "Getting supplies"
        "goToYLevel" -> "Changing depth"
        "craft" -> "Crafting"
        "smelt" -> "Smelting"
        "enchant" -> "Enchanting"
        "equip" -> "Equipping gear"
        else -> wordBoundary.replace(action, " ").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
    }
    val running = if (ageMs < 1000) words else "$words  ${ageMs / 1000}s"
    return if (paused) "$running · Pause next" else running
}

// Bound work even for a pasted 4,000-character goal. Painter.fit measures every prefix.
internal fun Painter.singleLine(value: String, width: Int): String {
    val text = value.replace('\n', ' ').replace('\r', ' ')
    val prefix = tr.plainSubstrByWidth(text, width)
    return if (prefix == text) text else tr.plainSubstrByWidth(prefix, width - tr.width("…")) + "…"
}

internal fun taskLabel(objective: String, paused: Boolean) =
    if (paused) "Paused · $objective" else objective

internal fun displayGoal(agent: Agent): String? =
    agent.goalManager.getActiveGoal()?.let { goal ->
        agent.inventoryProgress(goal.id)?.let { "$it · ${goal.description}" } ?: goal.description
    } ?: agent.goalManager.failedDelivery()?.let { "Lost on death · ${it.description}" }
        ?: agent.currentObjective ?: agent.selfPrompter.currentGoal

internal fun drawCompact(p: Painter, agent: Agent, margin: Int): Int {
    val maxWidth = minOf(200, p.ctx.guiWidth() / 2)
    val action = p.singleLine(HudManager.actionText(agent), maxWidth)
    val detail = displayGoal(agent)?.takeIf { it.isNotBlank() }?.let { p.singleLine(it, maxWidth) }
    val width = maxOf(p.width(action), detail?.let(p::width) ?: 0)
    val bottom = margin + 7 + p.lineH * if (detail == null) 1 else 2
    p.fill(margin, margin, margin + width + 12, bottom, 0xD0141817.toInt())
    p.text(action, margin + 6, margin + 4, if (BrainEventBus.isPaused.get()) HudTheme.GOLD else HudTheme.FG0)
    if (detail != null) p.text(detail, margin + 6, margin + 4 + p.lineH, 0xFFB9CBC1.toInt())
    return bottom
}
