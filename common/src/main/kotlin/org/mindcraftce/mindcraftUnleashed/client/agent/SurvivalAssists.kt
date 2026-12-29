package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

/** Per-session exceptions. Never enable a behavior disabled by the operator. */
internal class SurvivalAssists(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Feature { COMBAT, REFILL, QUIET }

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

    // Only the first ordinary encounter is quiet. A pursuit or serious damage needs help.
    @Synchronized fun noteOnly(health: Float, food: Int, threats: Int, urgent: Boolean): Boolean {
        val now = clock()
        val previous = lastRetreat
        lastRetreat = now
        return !paused(Feature.QUIET) && !urgent && threats == 1 && health >= 16f && food >= 14 &&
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
