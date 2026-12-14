package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.Proactiveness

data class DriveSnapshot(
    val nowMs: Long,
    val isBusy: Boolean,
    val hasActiveGoal: Boolean,
    val hasActiveDirective: Boolean,
    val inDeathRecovery: Boolean,
    val llmPaused: Boolean,
    val foodCount: Int,
    val healthRatio: Double,
    val hasBedOrHome: Boolean,
    val isDuskOrNight: Boolean,
    val nearbyPlayers: List<String>,
    val otherPlayersOnline: Int,
    val proactiveness: Proactiveness = Proactiveness.BALANCED,
    val playstyle: Playstyle = Playstyle.CHILL,
    val freeInventorySlots: Int = 18,
    val totalInventorySlots: Int = 36,
    val hasHome: Boolean = hasBedOrHome,
    val atHome: Boolean = false,
    val hasActiveRelocation: Boolean = false,
    val lowDurabilityGear: List<String> = emptyList(),
    val isSafeMode: Boolean = false
)

data class SocialSignal(
    val type: String,
    val description: String,
    val timestampMs: Long
)

// picks idle inner-thought prompts for the brain with exponential backoff
class DriveEngine(
    @Volatile var enabled: Boolean = true,
    private val baseIdleMs: Long? = null,
    private val maxIdleMs: Long? = null,
    private val emptyServerMinIdleMs: Long? = null,
    private val signalCooldownMs: Long = DEFAULT_SIGNAL_COOLDOWN_MS,
    private val signalTtlMs: Long = DEFAULT_SIGNAL_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val signals = ArrayDeque<SocialSignal>()
    private var projectIdea: String? = null
    private var lastActivityMs: Long = clock()
    private var lastFireMs: Long = Long.MIN_VALUE
    private var lastSignalFireMs: Long = Long.MIN_VALUE
    private var consecutiveIdleFires: Int = 0
    private var consecutiveSignalFires: Int = 0

    @Synchronized
    fun recordSignal(type: String, description: String, nowMs: Long = clock()) {
        val cleanType = type.trim().lowercase().ifEmpty { "event" }
        val cleanDesc = description.replace(Regex("\\s+"), " ").trim()
        if (cleanDesc.isEmpty()) return
        signals.removeAll { it.type == cleanType && it.description.equals(cleanDesc, ignoreCase = true) }
        signals.addLast(SocialSignal(cleanType, cleanDesc, nowMs))
        while (signals.size > MAX_QUEUED_SIGNALS) signals.removeFirst()
    }

    @Synchronized
    fun setProjectIdea(idea: String?) {
        projectIdea = idea?.trim()?.takeIf { it.isNotEmpty() }
    }

    @Synchronized
    fun pendingProjectIdea(): String? = projectIdea

    @Synchronized
    fun noteActivity(nowMs: Long = clock()) {
        lastActivityMs = nowMs
        lastFireMs = Long.MIN_VALUE
        consecutiveIdleFires = 0
        consecutiveSignalFires = 0
    }

    @Synchronized
    fun reset(nowMs: Long = clock()) {
        signals.clear()
        projectIdea = null
        lastActivityMs = nowMs
        lastFireMs = Long.MIN_VALUE
        lastSignalFireMs = Long.MIN_VALUE
        consecutiveIdleFires = 0
        consecutiveSignalFires = 0
    }

    @Synchronized
    fun currentIdleThresholdMs(
        otherPlayersOnline: Int,
        proactiveness: Proactiveness = Proactiveness.BALANCED
    ): Long {
        if (!proactiveness.allowsIdleInitiative) return Long.MAX_VALUE
        val effectiveBase = baseIdleMs ?: proactiveness.baseIdleMs
        val effectiveMax = maxIdleMs ?: proactiveness.maxIdleMs
        val effectiveEmptyFloor = emptyServerMinIdleMs ?: proactiveness.emptyServerMinIdleMs
        val shift = consecutiveIdleFires.coerceIn(0, 10)
        val backoff = (effectiveBase shl shift).coerceAtMost(effectiveMax)
        return if (otherPlayersOnline <= 0) maxOf(backoff, effectiveEmptyFloor) else backoff
    }

    @Synchronized
    fun evaluate(snapshot: DriveSnapshot): String? {
        if (!enabled || !snapshot.proactiveness.allowsIdleInitiative) return null
        if (snapshot.isBusy || snapshot.hasActiveGoal || snapshot.hasActiveDirective ||
            snapshot.inDeathRecovery || snapshot.llmPaused
        ) {
            return null
        }

        val effectiveMax = maxIdleMs ?: snapshot.proactiveness.maxIdleMs

        while (signals.isNotEmpty() && snapshot.nowMs - signals.first().timestampMs > signalTtlMs) {
            signals.removeFirst()
        }
        if (signals.isNotEmpty()) {
            val signalShift = consecutiveSignalFires.coerceIn(0, 5)
            val effectiveSignalCooldown = (signalCooldownMs shl signalShift).coerceAtMost(effectiveMax)
            val canFireSignal = lastSignalFireMs == Long.MIN_VALUE || snapshot.nowMs - lastSignalFireMs >= effectiveSignalCooldown
            if (canFireSignal) {
                val batch = ArrayList<SocialSignal>(signals.size)
                while (signals.isNotEmpty()) batch.add(signals.removeFirst())
                val unique = batch.distinctBy { it.type to it.description.lowercase() }.takeLast(MAX_SIGNAL_SUMMARY_ITEMS)
                lastSignalFireMs = snapshot.nowMs
                lastFireMs = snapshot.nowMs
                consecutiveSignalFires++
                val summary = unique.joinToString("; ") { it.description }
                return "While idle you noticed: $summary. React, say something, or stay quiet."
            }
        }

        val anchor = if (lastFireMs == Long.MIN_VALUE) lastActivityMs else maxOf(lastActivityMs, lastFireMs)
        val idleMs = snapshot.nowMs - anchor
        val threshold = currentIdleThresholdMs(snapshot.otherPlayersOnline, snapshot.proactiveness)
        if (idleMs < threshold) return null

        val thought = pickIdleThought(snapshot, idleMs)
        lastFireMs = snapshot.nowMs
        consecutiveIdleFires++
        return thought
    }

    private fun pickIdleThought(snapshot: DriveSnapshot, idleMs: Long): String =
        survivalThought(snapshot) ?: relocationThought(snapshot) ?: inventoryThought(snapshot)
            ?: upkeepThought(snapshot) ?: projectThought() ?: idleThought(snapshot, idleMs)

    private fun survivalThought(s: DriveSnapshot): String? = when {
        s.isSafeMode -> null
        s.foodCount < LOW_FOOD_THRESHOLD ->
            "You are low on food (${s.foodCount} items). Gather, farm or cook some before heading out."
        s.healthRatio < LOW_HEALTH_RATIO ->
            "Your health is low (${(s.healthRatio * 100.0).toInt().coerceIn(0, 100)}%). Eat, rest or find shelter."
        s.isDuskOrNight && !s.hasBedOrHome ->
            "It is getting dark and you have no bed or home yet. Find shelter or craft a bed."
        else -> null
    }

    private fun relocationThought(s: DriveSnapshot): String? =
        if (s.hasActiveRelocation && s.playstyle != Playstyle.AGGRESSIVE)
            "Your base move is still in progress. Keep packing and hauling, or finish/cancel it with basePlan."
        else null

    private fun inventoryThought(s: DriveSnapshot): String? {
        val bags = "${(s.totalInventorySlots - s.freeInventorySlots).coerceAtLeast(0)}/${s.totalInventorySlots} slots"
        if (s.freeInventorySlots <= FULL_BAGS_FREE_SLOTS) return when {
            s.playstyle == Playstyle.AGGRESSIVE -> "Inventory nearly full ($bags). Drop clutter (drop junk=true) to stay mobile."
            s.atHome -> "Inventory nearly full ($bags) at home. Stash loot in your chests (container action=stash) or craft another chest."
            s.hasHome -> "Inventory nearly full ($bags) away from home. Head back and bank your haul."
            else -> "Inventory nearly full ($bags) and no base chests yet. Place a chest for a camp or drop clutter."
        }
        val crowdedAtHome = s.atHome && s.freeInventorySlots <= CROWDED_HOME_FREE_SLOTS
        return if (crowdedAtHome && s.playstyle == Playstyle.CHILL && s.proactiveness.anticipatesUpkeep)
            "You are home with crowded bags ($bags). Bank spare materials in your chests before the next trip."
        else null
    }

    private fun upkeepThought(s: DriveSnapshot): String? = when {
        !s.proactiveness.anticipatesUpkeep || s.isSafeMode -> null
        s.lowDurabilityGear.isNotEmpty() ->
            "Gear nearly broken: ${s.lowDurabilityGear.joinToString()}. Craft or repair replacements before the next trip."
        !s.hasHome && s.playstyle == Playstyle.CHILL ->
            "You have no home base yet. Find a flat spot near wood and water and set up a bed, crafting table and chest (basePlan setHome)."
        else -> null
    }

    private fun projectThought(): String? = projectIdea?.let { idea ->
        projectIdea = null
        "You have been thinking about a project: $idea. Start it now or leave it for later."
    }

    private fun idleThought(s: DriveSnapshot, idleMs: Long): String {
        val idleSec = (idleMs / 1000L).coerceAtLeast(1L)
        if (s.nearbyPlayers.isNotEmpty()) {
            val who = s.nearbyPlayers.take(3).joinToString(", ")
            val verb = if (s.nearbyPlayers.size == 1) "is" else "are"
            val options = when (s.playstyle) {
                Playstyle.AGGRESSIVE -> "check in, prep combat gear, or move on to the next objective"
                Playstyle.EXPEDITION -> "check in, check your way back, or continue the trip"
                Playstyle.CHILL -> "check in, tidy chests and gear, improve the base, or explore nearby"
            }
            return "Idle for ${idleSec}s and $who $verb nearby. You could $options, or wait."
        }
        if (s.proactiveness == Proactiveness.AUTONOMOUS) {
            val options = when (s.playstyle) {
                Playstyle.AGGRESSIVE -> "upgrade gear, gather combat and travel supplies, or push to the next milestone"
                Playstyle.EXPEDITION -> "keep scouting and gathering, or go home to bank loot"
                Playstyle.CHILL -> "improve the base, expand storage or farms, gather materials, or explore nearby"
            }
            return "Idle for ${idleSec}s with no task. You could $options, or wait if all is fine."
        }
        return "Idle for ${idleSec}s with no task. You could explore, prepare supplies, improve the camp, or wait."
    }

    companion object {
        const val DEFAULT_BASE_IDLE_MS = 90_000L
        const val DEFAULT_MAX_IDLE_MS = 15 * 60_000L
        const val DEFAULT_EMPTY_SERVER_MIN_IDLE_MS = 30 * 60_000L
        const val DEFAULT_SIGNAL_COOLDOWN_MS = 15_000L
        const val DEFAULT_SIGNAL_TTL_MS = 3 * 60_000L
        private const val MAX_QUEUED_SIGNALS = 12
        private const val MAX_SIGNAL_SUMMARY_ITEMS = 4
        private const val LOW_FOOD_THRESHOLD = 5
        private const val LOW_HEALTH_RATIO = 0.6
        private const val FULL_BAGS_FREE_SLOTS = 4
        private const val CROWDED_HOME_FREE_SLOTS = 10
    }
}
