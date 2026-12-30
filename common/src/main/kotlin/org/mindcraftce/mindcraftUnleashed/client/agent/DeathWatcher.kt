package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.minecraft.client.gui.screens.DeathScreen
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.world.entity.EntityType
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.slf4j.LoggerFactory
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.EnchantedGear
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.RecoveryPolicy
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathArg
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathMessages
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.ParsedDeath
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

class DeathWatcher(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftDeath")
    private val client get() = agent.client
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private var wasDead = false
    @Volatile private var respawning = false
    @Volatile private var request = Any()
    private data class Cause(val parsed: ParsedDeath, val key: String = "")

    internal fun revokePending() { request = Any() }

    // snapshot while alive, server clears the inventory before the client sees the death
    @Volatile private var aliveInventory: Map<String, Int> = emptyMap()
    private var snapshotTicks = 0
    private var aliveGear: EnchantedGear? = null
    private var settleTicks = 0

    // latest death broadcast, can come a bit before or after health hits 0
    @Volatile private var lastOwnDeath: Pair<Long, Cause>? = null

    internal class Recovery(val death: DeathRecord, val directive: TaskDirective, val deadlineAt: Long) {
        fun owns(record: DeathRecord, current: TaskDirective?) = death === record && directive === current

        // A later death may skip recovery entirely, even at the exact same coordinates.
        fun forLatestDeath(latest: DeathRecord?): Recovery? = takeIf { death === latest }

        @Volatile var scanNote: String? = null
            private set

        fun observeScan(here: WorldPos, radius: Int, visible: Boolean, now: Long): String? {
            if (here.dimension != death.dimension || death.distanceTo(here.x, here.y, here.z) > 2.0) return null
            if (visible) {
                scanNote = null
                return null
            }
            // Time alone cannot establish despawn. Require a wide scan at the site as well.
            if (radius < 16 || now < deadlineAt) return null
            val note = "Death site (${death.x}, ${death.y}, ${death.z}) already searched. " +
                "No loose items were visible within $radius blocks. Check inventory and replace missing gear. " +
                "Do not return for these drops without new evidence."
            scanNote = note
            return note
        }
    }

    @Volatile private var recovery: Recovery? = null
    @Volatile private var trip: RecoveryTrip? = null

    internal fun activeTrip(): RecoveryTrip? {
        val directive = recovery?.directive ?: return null
        return trip?.takeIf { agent.currentDirective === directive && agent.taskLoop.ownsRoutine(directive) }
    }

    internal fun guardReturn(target: net.minecraft.core.BlockPos): String? =
        if (agent.privateAssists()) trip?.travelRefusal(target) else null

    fun tick() {
        val player = client.player
        if (player == null) {
            wasDead = false
            return
        }
        val dead = player.isDeadOrDying || player.health <= 0f
        val privateHelper = agent.inventoryOps.privateSurvivalHelper()
        if (dead && !wasDead && privateHelper) {
            val counts = aliveInventory.mapKeys { (id, _) -> if (':' in id) id else "minecraft:$id" }
            if (agent.goalManager.beginDeathCheck(counts, aliveGear)) settleTicks = 30
        }
        when {
            dead && !wasDead && !respawning -> {
                wasDead = true
                respawning = true
                val paused = agent.taskLoop.stopRequested || agent.selfPrompterDormant || BrainEventBus.isPaused.get()
                val goal = agent.goalManager.getActiveGoal()
                val local = privateDeath(agent.privateAssists(), goal != null, paused)
                val previous = recovery?.takeIf {
                    it.inFlight() || trip?.window?.recentlyInterrupted(System.currentTimeMillis()) == true
                }?.death
                val doing = agent.currentDirective?.objective ?: agent.actionManager.currentAction
                if (local) {
                    agent.brain.invalidateAutomaticDecision()
                    // A late worker response from before death must not act on the empty inventory.
                    agent.stopTask()
                }
                trip = null
                val pos = player.blockPosition()
                val at = System.currentTimeMillis()
                val death = PendingDeath(
                    at, pos.x, pos.y, pos.z,
                    dimension = client.level?.dimension()?.identifier()?.path ?: "unknown",
                    timeOfDay = agent.worldReader.getTimeOfDay(),
                    doing = doing, inventory = aliveInventory, recovering = previous,
                    local = local, goal = goal.takeUnless { paused }, token = request, generation = agent.brain.currentGeneration(),
                )
                scope.launch { handleDeath(death) }
            }
            !dead -> {
                wasDead = false
                activeTrip()?.tick()
                // Wait for respawn inventory packets, including when the player respawns manually.
                if (privateHelper || ++snapshotTicks >= 10 || settleTicks > 0) {
                    snapshotTicks = 0
                    val stacks = InventorySnapshot.take(player)
                    aliveInventory = stacks.mapKeys { idString(it.key) }
                    aliveGear = if (privateHelper) agent.botState.enchantedGear() else null
                    if (settleTicks > 0 && --settleTicks == 0)
                        agent.goalManager.afterDeath(stacks.mapKeys { it.key.toString() })
                }
            }
        }
    }

    fun onSystemMessage(raw: String, component: Component?) {
        val parsed = component?.let(::parseComponent) ?: DeathMessages.fromText(raw, selfNames()) ?: return
        lastOwnDeath = System.currentTimeMillis() to Cause(parsed, deathKey(component))
    }

    private class PendingDeath(
        val at: Long, val x: Int, val y: Int, val z: Int,
        val dimension: String, val timeOfDay: Long, val doing: String?, val inventory: Map<String, Int>,
        val recovering: DeathRecord?,
        val local: Boolean, val goal: Goal?, val token: Any, val generation: Int,
    )

    private fun pending(death: PendingDeath) = pendingRecovery(
        death.token, request, death.generation, agent.brain.currentGeneration(), death.goal, agent.goalManager.getActiveGoal()
    ) && !agent.llmPaused && !BrainEventBus.isPaused.get() && !client.isPaused && client.player?.isAlive == true

    private suspend fun handleDeath(death: PendingDeath) {
        try {
            if (!death.local && death.token === request) agent.actionManager.interrupt()

            val (parsed, key) = awaitCause(death.at)
            val players = client.level?.players()?.map { it.name.string }?.toSet().orEmpty()
            val where = "(${death.x}, ${death.y}, ${death.z})"
            BrainEventBus.emit("death", mapOf(
                "cause" to parsed.cause,
                "killer" to (parsed.killer ?: ""),
                "killer_type" to (parsed.killerType ?: ""),
                "x" to death.x.toString(),
                "y" to death.y.toString(),
                "z" to death.z.toString()
            ))
            logger.info("Bot died (${parsed.cause}) at $where")
            agent.packs.fire("death", mapOf("cause" to parsed.cause, "killer" to parsed.killer, "x" to death.x, "y" to death.y, "z" to death.z))

            if (!agent.config.behavior.autoRespawn) {
                val rec = record(death, parsed, players, death.inventory)
                agent.memoryBank.recordDeath(rec)
                agent.onDeathRecorded(rec.cause)
                agent.onSystemEvent(
                    "SYSTEM",
                    "You DIED -- ${parsed.cause} -- at $where. Auto-respawn is disabled, so you are stuck " +
                        "on the death screen. Let the players know what happened."
                )
                return
            }

            awaitUntil(5_000) { client.currentScreen() is DeathScreen || client.player?.isDeadOrDying != false }
            onMainThread {
                client.player?.respawn()
                if (client.currentScreen() is DeathScreen) client.showScreen(null)
            }

            val alive = awaitUntil(20_000) {
                val p = client.player
                p != null && !p.isDeadOrDying && p.health > 0f
            }
            delay(1_500) // let spawn load

            val now = onMainThread { client.player?.let { InventorySnapshot.take(it).mapKeys { e -> idString(e.key) } }.orEmpty() }
            val lost = death.inventory.mapValues { (item, n) -> n - (now[item] ?: 0) }.filterValues { it > 0 }
            val record = record(death, parsed, players, lost)
            val earlier = agent.memoryBank.recentDeaths()
            agent.memoryBank.recordDeath(record)
            agent.onDeathRecorded(record.cause)

            if (!alive) {
                agent.onSystemEvent("SYSTEM", "You DIED -- ${parsed.cause} -- and respawning is taking longer than " +
                    "expected. Keep trying to get back into the world.")
                return
            }
            if (death.local) {
                onMainThread {
                    if (!pending(death) || death.goal == null || agent.currentDirective != null || !agent.privateAssists())
                        return@onMainThread
                    startPrivate(record, earlier, death, key)
                }
            } else if (onMainThread { pending(death) }) applyRecoveryPolicy(record, earlier, death)
        } catch (e: Exception) {
            logger.warn("Respawn handling failed: ${e.message}")
        } finally {
            respawning = false
        }
    }

    private fun missedBed(here: WorldPos): String {
        val anchor = agent.memoryBank.world.respawnAnchor() ?: return ""
        if (anchor.pos.sameDimension(here) && anchor.pos.horizontalDist(here) <= 24.0) return ""
        agent.memoryBank.world.markRespawnBroken()
        return " You did not respawn at your recorded ${anchor.kind} ${anchor.pos.shortText(true)}. Check the bed."
    }

    // Main thread. Retain the old distance, repeat death, dimension and time vetoes.
    // Darkness is handled by the gear check before travel and checked again en route.
    private fun startPrivate(record: DeathRecord, earlier: List<DeathRecord>, death: PendingDeath, key: String) {
        val here = agent.currentWorldPos() ?: return
        val goal = death.goal ?: return
        val risk = ReturnRisk.assess(record, here, key, !RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()))
        val decision = RecoveryPolicy.decide(record, earlier, death.recovering, System.currentTimeMillis(),
            Triple(here.x, here.y, here.z), here.dimension, isDay = true)
        val where = "(${record.x}, ${record.y}, ${record.z})"
        val died = "Died at $where. ${record.cause}. Lost: ${DeathRecord.formatItems(record.itemsLost)}. " +
            "Lost items are NOT in inventory. Trust the current inventory, including for pickaxes." + missedBed(here)
        val refusal = when (decision) {
            is RecoveryPolicy.Decision.Skip -> decision.reason
            is RecoveryPolicy.Decision.Abandon -> decision.reason
            is RecoveryPolicy.Decision.Recover -> if (risk.avoid) "Death site may still be lethal." else null
        }
        val kind = when {
            decision is RecoveryPolicy.Decision.Abandon -> "abandoned"
            refusal != null -> "skip"
            else -> "recover"
        }
        BrainEventBus.emit("death_recovery", mapOf("decision" to kind, "reason" to refusal.orEmpty(),
            "x" to record.x.toString(), "y" to record.y.toString(), "z" to record.z.toString()))
        logger.info("Death recovery: {} {}", kind, refusal.orEmpty())
        if (refusal != null || decision !is RecoveryPolicy.Decision.Recover) {
            recovery = null
            agent.onSystemEvent("SYSTEM", "$died Do not return now. $refusal Get safe and replace missing equipment.")
            return
        }
        val route = RecoveryTrip(agent, goal, record, decision.deadlineAt, risk)
        agent.brain.noteEvent("SYSTEM", "$died Checking equipment and safety before recovering the drops.")
        agent.submitRoutine(TaskDirective("Recover lost items at $where", died), valid = { pending(death) }) { next ->
            recovery = Recovery(record, next, decision.deadlineAt)
            trip = route
            route.bind(next)
        }
    }

    private suspend fun applyRecoveryPolicy(record: DeathRecord, earlier: List<DeathRecord>, death: PendingDeath) {
        val player = client.player ?: return
        val here = player.blockPosition()
        val respawnDim = WorldPos.normalizeDimension(client.level?.dimension()?.identifier()?.path)
        val respawnWorldPos = WorldPos(here.x, here.y, here.z, respawnDim)
        val brokenBedNote = missedBed(respawnWorldPos)
        val decision = RecoveryPolicy.decide(
            record, earlier, death.recovering, System.currentTimeMillis(),
            respawn = Triple(here.x, here.y, here.z),
            respawnDimension = respawnDim,
            isDay = RecoveryPolicy.isDay(agent.worldReader.getTimeOfDay()),
        )
        val where = "(${record.x}, ${record.y}, ${record.z})"
        val lost = DeathRecord.formatItems(record.itemsLost)
        val died = "You just DIED -- ${record.cause} -- at $where and respawned at (${here.x}, ${here.y}, ${here.z}).$brokenBedNote"
        val (kind, reason) = when (decision) {
            is RecoveryPolicy.Decision.Recover -> "recover" to ""
            is RecoveryPolicy.Decision.Skip -> "skip" to decision.reason
            is RecoveryPolicy.Decision.Abandon -> "abandoned" to decision.reason
        }
        BrainEventBus.emit("death_recovery", mapOf("decision" to kind, "reason" to reason, "x" to record.x.toString(),
            "y" to record.y.toString(), "z" to record.z.toString()))
        logger.info("Death recovery: {}{}", kind, if (reason.isEmpty()) "" else " ($reason)")

        val reactPrompt = if (agent.config.behavior.agentMode == AgentMode.HELPER) {
            "Report the death briefly and factually"
        } else {
            "React briefly in chat in character"
        }
        when (decision) {
            is RecoveryPolicy.Decision.Abandon -> {
                recovery?.let { r -> if (agent.currentDirective === r.directive) agent.stopTask() }
                recovery = null
                agent.onSystemEvent("SYSTEM", "$died ${reason.replaceFirstChar { it.uppercase() }}. The items " +
                    "from both deaths are lost; do NOT go back for them. $reactPrompt, " +
                    "then get somewhere safe before carrying on.")
            }
            is RecoveryPolicy.Decision.Skip -> {
                recovery = null
                agent.onSystemEvent("SYSTEM", "$died Your items ($lost) dropped there, but don't go back for " +
                    "them: $reason. $reactPrompt, then carry on with what you were " +
                    "doing, staying safe.")
            }
            is RecoveryPolicy.Decision.Recover -> startRecovery(record, decision.deadlineAt, died, reactPrompt, death)
        }
    }

    private suspend fun startRecovery(record: DeathRecord, deadlineAt: Long, died: String, reactPrompt: String, death: PendingDeath) {
        val where = "(${record.x}, ${record.y}, ${record.z})"
        val secondsLeft = (deadlineAt - System.currentTimeMillis()) / 1000
        val objective = "Recover the items you dropped when you died at $where"
        val briefing = "You died there (${record.cause}) and lost: ${DeathRecord.formatItems(record.itemsLost)}. " +
            "The drops despawn in about ${secondsLeft}s. STEPS: goToBlock ${record.x} ${record.y} ${record.z}, then " +
            "collect with radius 8 to pick the drops up, then taskDone saying what you got back. GOTCHAS: if the " +
            "drops are gone or the spot can't be reached in time, taskBlocked. Don't stop to fight unless attacked."
        if (!agent.config.behavior.brainEnabled) {
            agent.onSystemEvent("SYSTEM", "$died $objective. $briefing")
            return
        }
        // Bind the normalized directive under the assignment lock. A retask can win before submission returns.
        onMainThread {
            if (!pending(death)) return@onMainThread
            agent.submitRoutine(TaskDirective(objective, briefing), valid = { pending(death) }) { next ->
                recovery = Recovery(record, next, deadlineAt)
                null
            }
        }
        val assigned = recovery ?: return
        if (!assigned.owns(record, agent.currentDirective)) return
        // A chat reaction on the same local model can stall the worker while drops despawn.
        if (agent.config.behavior.fastMacros && sharesRecoveryModel(agent.config, agent.llmConfig, agent.taskLlmConfig)) {
            val generation = agent.brain.currentGeneration()
            val quiet = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
            // Stop, reset or a replacement during the check invalidates either notification.
            if (agent.brain.currentGeneration() != generation || recovery !== assigned || !assigned.inFlight()) return
            if (quiet) {
                agent.brain.noteEvent("SYSTEM", "$died The Task was assigned to recover the drops at $where.")
                return
            }
        }
        agent.onSystemEvent("SYSTEM", "$died A recovery task is already running, the only one for this death: " +
            "\"$objective\". Do not directTask for it again; send corrections with injectNote. $reactPrompt.")
    }

    private fun Recovery.inFlight() = agent.currentDirective === directive && System.currentTimeMillis() < deadlineAt

    val recoveryInFlight: Boolean get() = recovery?.inFlight() == true
    internal val recoveryDirective: TaskDirective? get() = recovery?.directive

    // A long return through unloaded chunks can outlast the estimated despawn time.
    // Use the actual assignment here without extending the recovery deadline or blocking retasks.
    internal fun canNoteRetreat(): Boolean {
        val assigned = recovery ?: return false
        val player = client.player ?: return false
        return agent.config.behavior.brainEnabled && agent.config.behavior.fastMacros &&
            agent.inventoryOps.privateSurvivalHelper() && sharesRecoveryModel(agent.config, agent.llmConfig, agent.taskLlmConfig) &&
            busyRecovering(assigned.directive, agent.currentDirective, agent.isProcessing, player.health, player.foodData.foodLevel)
    }

    internal fun observeCollection(radius: Int, visible: Boolean): String? {
        val r = recovery?.forLatestDeath(agent.memoryBank.recentDeaths().lastOrNull()) ?: return null
        if (!agent.config.behavior.fastMacros || !agent.inventoryOps.privateSurvivalHelper()) return null
        val here = agent.currentWorldPos() ?: return null
        return r.observeScan(here, radius, visible, System.currentTimeMillis())
    }

    fun recoveryStatus(): String? {
        val r = recovery?.forLatestDeath(agent.memoryBank.recentDeaths().lastOrNull()) ?: return null
        val local = trip
        if (local != null && local.stillRelevant() && agent.privateAssists()) {
            val state = if (r.inFlight()) local.status else r.scanNote ?: "Recovery stopped. Last status: ${local.status}"
            return "$state Only live inventory proves you have gear. If your pickaxe is missing, rebuild from wood before mining."
        }
        if (!r.inFlight()) return r.scanNote?.takeIf {
            agent.config.behavior.fastMacros && agent.inventoryOps.privateSurvivalHelper()
        }
        return "Death recovery in flight: the Task is fetching the drops at (${r.death.x}, ${r.death.y}, ${r.death.z}); " +
            "they despawn in ${(r.deadlineAt - System.currentTimeMillis()) / 1000}s. Don't re-task it; injectNote only."
    }

    private fun record(death: PendingDeath, parsed: ParsedDeath, players: Set<String>, lost: Map<String, Int>) = DeathRecord(
        at = death.at, cause = parsed.cause, killer = parsed.killer, killerType = parsed.killerType,
        killedByMob = parsed.killedByMob(players), x = death.x, y = death.y, z = death.z,
        dimension = death.dimension, timeOfDay = death.timeOfDay, doing = death.doing, itemsLost = lost,
    )

    private suspend fun awaitCause(deathAt: Long): Cause {
        fun fresh() = lastOwnDeath?.takeIf { it.first >= deathAt - CAUSE_WINDOW_MS }?.second
        awaitUntil(CAUSE_WINDOW_MS, intervalMs = 100) { fresh() != null }
        val broadcast = fresh()
        if (broadcast != null && broadcast.key.isNotBlank()) return broadcast
        return onMainThread {
            val fallback = deathScreenCause() ?: runCatching { client.player?.combatTracker?.deathMessage }.getOrNull()
            val parsed = broadcast?.parsed ?: fallback?.let(::parseComponent)
                ?: fallback?.let { DeathMessages.fromText(it.string, selfNames()) }
                ?: ParsedDeath(fallback?.string?.trim()?.takeIf(String::isNotEmpty) ?: "unknown cause")
            Cause(parsed, deathKey(fallback))
        }
    }

    // causeOfDeath is private, 26.x is unobfuscated so the field name is stable
    private fun deathScreenCause(): Component? = runCatching {
        val screen = client.currentScreen() as? DeathScreen ?: return null
        val field = DeathScreen::class.java.getDeclaredField("causeOfDeath").apply { isAccessible = true }
        field.get(screen) as? Component
    }.getOrNull()

    private fun parseComponent(component: Component): ParsedDeath? {
        val contents = component.contents as? TranslatableContents ?: return null
        val args = contents.args.map { arg ->
            if (arg !is Component) return@map DeathArg(arg.toString())
            val entity = (arg.style.hoverEvent as? HoverEvent.ShowEntity)?.entity()
            DeathArg(arg.string, entity?.let { EntityType.getKey(it.type).path }, entity?.uuid?.toString())
        }
        return DeathMessages.fromTranslation(contents.key, component.string, args, selfNames(), client.player?.uuid?.toString())
    }

    private fun selfNames(): Set<String> = setOfNotNull(client.user.name, client.player?.name?.string)

    fun reset() {
        revokePending()
        settleTicks = 0
        aliveGear = null
        aliveInventory = emptyMap()
        trip = null
        lastOwnDeath = null
        recovery = null
    }

    fun shutdown() {
        scope.cancel()
    }

    companion object {
        internal fun deathKey(component: Component?): String =
            (component?.contents as? TranslatableContents)?.key?.takeIf { it.startsWith("death.") }.orEmpty()

        private const val CAUSE_WINDOW_MS = 2_000L

        // Preserve the ordinary recovery path for goal-less tasks. A deliberate pause
        // is handled privately so the ordinary model-driven path cannot restart it.
        internal fun pendingRecovery(
            captured: Any, current: Any, generation: Int, now: Int, goal: Goal?, active: Goal?
        ) = captured === current && generation == now && goal === active

        internal fun privateDeath(helper: Boolean, hasGoal: Boolean, paused: Boolean) =
            helper && (hasGoal || paused)

        internal fun busyRecovering(
            assigned: TaskDirective, current: TaskDirective?, processing: Boolean, health: Float, food: Int
        ) = assigned === current && processing && health >= 14f && food >= 8

        internal fun sharesRecoveryModel(config: MindcraftConfig, brain: LlmConfig, worker: LlmConfig): Boolean =
            !config.brainModelSelection.enabled && !config.modelSelection.enabled &&
                CoreTools.useCompactSchema(brain) && CoreTools.useCompactSchema(worker) &&
                LlmProviders.resolveBaseUrl(brain) == LlmProviders.resolveBaseUrl(worker)
    }
}
