package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import java.util.concurrent.ConcurrentHashMap

internal object ModeArbitration {
    // lower index = higher priority, lower exclusive modes yield
    fun canStart(candidatePriority: Int, candidateExclusive: Boolean, activeExclusivePriorities: Collection<Int>): Boolean {
        if (!candidateExclusive) return true
        return activeExclusivePriorities.none { it <= candidatePriority }
    }

    fun toPreempt(candidatePriority: Int, candidateExclusive: Boolean, activeExclusivePriorities: Collection<Int>): List<Int> {
        if (!candidateExclusive) return emptyList()
        return activeExclusivePriorities.filter { it > candidatePriority }
    }
}

class ModeRunner(private val agent: Agent) {
    private val modes = mutableListOf<Mode>()
    private val autoEat = AutoEatMode()
    private var tickCounter = 0
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val lastTriggeredMs = mutableMapOf<String, Long>()

    val isRunning: Boolean get() = activeJobs.values.any { it.isActive }

    init {
        modes.add(WaterSafetyMode())
        modes.add(DangerAvoidanceMode())
        modes.add(SelfDefenseMode())
        modes.add(autoEat)
        modes.add(NightSafetyMode())
        modes.add(TorchPlaceMode())
        modes.add(AutoCollectMode())
        // last: gearing up yields to every safety mode (one mode fires per check)
        modes.add(EquipGearMode())
    }

    // Called on the client thread between casts, before the next mode tick can claim the hand.
    internal fun mealPending(): Boolean = activeJobs[autoEat.name]?.isActive == true ||
        (autoEat.isEnabled(agent.config.behavior) && autoEat.shouldTrigger(agent))

    fun tick() {
        val player = agent.client.player
        val invulnerableMode = player != null && (player.isCreative || player.isSpectator)
        val busy = agent.actionManager.isBusy
        val now = System.currentTimeMillis()
        val activeExclusive = activeExclusivePriorities()

        for ((index, mode) in modes.withIndex()) {
            if (!mode.urgent || !mode.isEnabled(agent.config.behavior)) continue
            if (invulnerableMode && mode.survivalOnly) continue
            if (busy && !mode.runsWhileBusy) continue
            if (activeJobs[mode.name]?.isActive == true) continue
            if (now - (lastTriggeredMs[mode.name] ?: 0L) < cooldownFor(mode)) continue
            if (!ModeArbitration.canStart(index, mode.exclusive, activeExclusive)) continue
            if (mode.isUrgentCondition(agent)) {
                trigger(index, mode, now, activeExclusive)
                return
            }
        }

        if (++tickCounter % agent.config.behavior.modeCheckIntervalTicks.coerceAtLeast(1) != 0) return

        for ((index, mode) in modes.withIndex()) {
            if (!mode.isEnabled(agent.config.behavior)) continue
            if (invulnerableMode && mode.survivalOnly) continue
            if (busy && !mode.runsWhileBusy) continue
            if (activeJobs[mode.name]?.isActive == true) continue
            if (now - (lastTriggeredMs[mode.name] ?: 0L) < cooldownFor(mode)) continue
            if (!ModeArbitration.canStart(index, mode.exclusive, activeExclusive)) continue
            if (mode.shouldTrigger(agent)) {
                trigger(index, mode, now, activeExclusive)
                break
            }
        }
    }

    suspend fun awaitSafetyIdle(timeoutMs: Long = 12_000L) {
        val escaping = modes.filter { it.isEscaping }.mapNotNull { activeJobs[it.name] }.filter { it.isActive }
        if (escaping.isEmpty()) return
        withTimeoutOrNull(timeoutMs) { escaping.forEach { it.join() } }
    }

    fun reset() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        modes.forEach { it.reset() }
        lastTriggeredMs.clear()
    }

    private fun activeExclusivePriorities(): List<Int> =
        modes.indices.filter { i -> modes[i].exclusive && activeJobs[modes[i].name]?.isActive == true }

    private fun trigger(index: Int, mode: Mode, now: Long, activeExclusive: List<Int>) {
        for (lower in ModeArbitration.toPreempt(index, mode.exclusive, activeExclusive)) {
            activeJobs[modes[lower].name]?.cancel()
        }
        lastTriggeredMs[mode.name] = now
        BrainEventBus.emit("mode_triggered", mapOf("mode_name" to mode.name))
        activeJobs[mode.name] = scope.launch { mode.execute(agent) }
    }

    private fun cooldownFor(mode: Mode): Long =
        if (mode.cooldownMs >= 0) mode.cooldownMs else agent.config.behavior.modeCooldownMs

}
