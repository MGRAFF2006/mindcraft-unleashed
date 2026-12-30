package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.skills.Threats
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

/** Per-session exceptions. Never enable a behavior disabled by the operator. */
internal class SurvivalAssists(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Feature { COMBAT, REFILL, QUIET, BUILD, SHIELD, BANK, TRIP, DETOUR }

    private val pausedUntil = mutableMapOf<Feature, Long>()
    private var lastRetreat: Long? = null

    @Synchronized fun paused(feature: Feature) = pausedUntil[feature]?.let { clock() < it } == true

    @Synchronized fun update(feature: Feature, action: String): String? {
        when (action) {
            "pause" -> pausedUntil[feature] = clock() + 120_000L
            "resume" -> pausedUntil.remove(feature)
            "status" -> Unit
            else -> return null
        }
        val remaining = (pausedUntil[feature] ?: clock()) - clock()
        val state = if (remaining > 0) "paused for ${(remaining + 999) / 1000}s" else "following operator settings"
        return "${feature.name.lowercase()} $state"
    }

    fun localDefense(hasGoal: Boolean) = hasGoal || paused(Feature.COMBAT)

    // Classify at the start of a retreat. A second encounter follows the normal alert path.
    @Synchronized fun noteOnly(health: Float, food: Int, threats: List<Threats.Seen>, isolatedAndUnarmed: Boolean): Boolean {
        val now = clock()
        val previous = lastRetreat
        lastRetreat = now
        val mob = threats.singleOrNull() ?: return false
        if (!isolatedAndUnarmed || mob.baby || mob.type !in setOf("zombie", "zombie_villager", "spider", "slime")) return false
        return !paused(Feature.QUIET) && health >= 16f && food >= 14 &&
            (previous == null || now - previous >= 30_000L)
    }

    @Synchronized fun reset() {
        pausedUntil.clear()
        lastRetreat = null
    }
}

internal fun Agent.privateAssists() = config.behavior.fastMacros && config.behavior.brainEnabled &&
    inventoryOps.privateSurvivalHelper() && !disconnected

internal fun Agent.assistsActive() = privateAssists() && !client.isPaused && !BrainEventBus.isPaused.get() &&
    client.player?.isAlive == true && goalManager.getActiveGoal() != null

// A temporary combat pause also covers the gap between goals.
internal fun Agent.localDefense() = privateAssists() && assists.localDefense(goalManager.getActiveGoal() != null)
