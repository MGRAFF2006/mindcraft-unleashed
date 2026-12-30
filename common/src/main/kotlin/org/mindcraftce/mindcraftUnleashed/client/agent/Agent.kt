package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.ItemTags
import net.minecraft.world.Difficulty
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.ModeRunner
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.NightContext
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.NightSchedule
import org.mindcraftce.mindcraftUnleashed.client.knowledge.GapRecorder
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Knowledge
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.PackDevLane
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchBot
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.api.PlanningService
import org.mindcraftce.mindcraftUnleashed.client.llm.LlmProvider
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.BotProfile
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.client.config.ConfigValidation
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.config.SettingsUpdate
import org.mindcraftce.mindcraftUnleashed.core.decision.Answer
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.roundTo
import org.mindcraftce.mindcraftUnleashed.core.decision.HttpDecisionClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmCaller
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.SwappableLlmClient
import org.mindcraftce.mindcraftUnleashed.client.llm.LlmTranscripts
import org.mindcraftce.mindcraftUnleashed.client.training.TrainingService
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStorage
import org.mindcraftce.mindcraftUnleashed.client.persistence.SavedActionStore
import org.mindcraftce.mindcraftUnleashed.client.persistence.SessionLogger
import org.mindcraftce.mindcraftUnleashed.core.persistence.UsageFormat
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackManager
import org.mindcraftce.mindcraftUnleashed.client.scripting.ScriptEngine
import org.mindcraftce.mindcraftUnleashed.client.skills.*
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SurvivalAssistTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.PlannerGoalTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SpeakTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.UseToolTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.WorkspaceTool
import org.mindcraftce.mindcraftUnleashed.client.vision.VisionService
import org.mindcraftce.mindcraftUnleashed.core.voice.Intercepted
import org.mindcraftce.mindcraftUnleashed.core.voice.Transcript
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceHost
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceOutput
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceFilter
import org.mindcraftce.mindcraftUnleashed.core.voice.VoiceService
import org.mindcraftce.mindcraftUnleashed.client.world.BotState
import org.mindcraftce.mindcraftUnleashed.client.world.WorldReader
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.mindcraftce.mindcraftUnleashed.core.agent.Brain
import org.mindcraftce.mindcraftUnleashed.core.agent.BrainHost
import org.mindcraftce.mindcraftUnleashed.core.agent.ChatAddressing
import org.mindcraftce.mindcraftUnleashed.core.agent.ChatRepeats
import org.mindcraftce.mindcraftUnleashed.core.agent.Chattiness
import org.mindcraftce.mindcraftUnleashed.core.agent.DriveEngine
import org.mindcraftce.mindcraftUnleashed.core.agent.DriveSnapshot
import org.mindcraftce.mindcraftUnleashed.core.agent.EndedDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.EpisodicMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.EnchantedGearGoal
import org.mindcraftce.mindcraftUnleashed.core.agent.InventoryGoals
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalTarget
import org.mindcraftce.mindcraftUnleashed.core.agent.History
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import org.mindcraftce.mindcraftUnleashed.core.agent.ReflectionContext
import org.mindcraftce.mindcraftUnleashed.core.agent.Reflector
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldAssessment
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldSense
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldSenseInput
import org.mindcraftce.mindcraftUnleashed.core.config.Playstyle
import org.mindcraftce.mindcraftUnleashed.core.config.PlaystyleState
import org.mindcraftce.mindcraftUnleashed.core.agent.RelationshipTracker
import org.mindcraftce.mindcraftUnleashed.core.agent.RpAgent
import org.mindcraftce.mindcraftUnleashed.core.agent.SocialAgent
import org.mindcraftce.mindcraftUnleashed.core.agent.SocialOutcome
import org.mindcraftce.mindcraftUnleashed.core.agent.Spoken
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskHost
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskRoutine
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskLoop
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetDayFile
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetGuard
import org.mindcraftce.mindcraftUnleashed.core.agent.ModelDemand
import kotlin.math.abs
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore

class Agent(
    val config: MindcraftConfig,
    val profile: BotProfile,
    val client: Minecraft,
    val budget: BudgetGuard = createBudget(config, client.gameDirectory.toPath())
) : TaskHost<Tool>, BrainHost<Tool> {
    private val logger = LoggerFactory.getLogger("MindcraftAgent")
    override val events = BrainEventBus
    internal val firstEventBoundary = BrainEventBus.lastEventId

    val configRefs: ConfigRefs get() = config.references

    val gameDir: Path = client.gameDirectory.toPath()
    val dataDir: Path = gameDir.resolve("mindcraft")

    internal val planner = PlanningService(budget) { LlmProvider.create(it) }
    internal val operator = OperatorSession(this)
    override val llmPaused: Boolean get() = budget.paused

    // has to exist before llms since it wraps every role's client
    val training = TrainingService(this)

    private val roster = LlmRoster(config, profile.name, budget, training, ::withProfile) { vision.partsOf(it)?.source }

    @Volatile private var llms = roster.build(null)
    val llmConfig: LlmConfig get() = llms.brainConfig
    val taskLlmConfig: LlmConfig get() = llms.taskConfig
    val rpLlmConfig: LlmConfig get() = llms.rpConfig
    override val brainLlm: LlmClient = SwappableLlmClient { llms.brain }
    override fun brainLlmFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>): LlmClient =
        llms.brainRouter.clientFor(demand, requireVision = hasVisionFrame, excludeIds = excludeModelIds)
    override fun brainModelIdFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>): String? =
        llms.brainRouter.idFor(demand, requireVision = hasVisionFrame, excludeIds = excludeModelIds)
    override fun brainNativeToolCallsFor(demand: ModelDemand, hasVisionFrame: Boolean, excludeModelIds: Set<String>): Boolean =
        llms.brainRouter.configFor(demand, requireVision = hasVisionFrame, excludeIds = excludeModelIds).nativeToolCalls
    override val brainSummarizer: LlmClient get() = summaryLlm
    val taskLlm: LlmClient = SwappableLlmClient { llms.task }
    private val rpLlm: LlmClient = SwappableLlmClient { llms.rpRouter.clientFor(ModelDemand.CREATIVE) }
    private val socialLlm: LlmClient = SwappableLlmClient { llms.socialRouter.clientFor(ModelDemand.SOCIAL) }
    private val reflectorLlm: LlmClient = SwappableLlmClient { llms.reflectorRouter.clientFor(ModelDemand.REFLECT) }
    private val summaryLlm: LlmClient = SwappableLlmClient { llms.summary }
    private val modelRouter get() = llms.router

    private fun buildDecisions() = HttpDecisionClient.create(config.decisions,
        caller = LlmCaller("decision", profile.name, roster.session) { vision.partsOf(it)?.source }).let { (client, problem) ->
        if (config.decisions.enabled && problem != null) logger.warn("Decisions disabled: {}", problem)
        DecisionService(config.decisions, client, events, budget, training::recordDecision)
    }
    @Volatile private var decisionService = buildDecisions()
    override val decisions: DecisionService get() = decisionService
    private val settingsLock = config

    @Volatile var fairPlay = false
        private set
    internal val sightMemory = SurvivalMemory()
    val worldReader = WorldReader(client) { fairPlay }
    val botState = BotState(client, worldReader)
    val navigation = Navigation(client, { fairPlay }, worldReader::canSee)
    internal val pickups = PickupRoutes(client, navigation)
    val blockInteraction = BlockInteraction(client)
    val menuOps = MenuOps(client)
    val inventoryOps = InventoryOps(client) { config.behavior.agentMode == AgentMode.HELPER }
    val building = Building(client, navigation, blockInteraction, inventoryOps)
    val combat = Combat(client, inventoryOps, navigation, building)
    val crafting = Crafting(client, navigation, blockInteraction, inventoryOps, worldReader, building)
    val entityInteraction = EntityInteraction(client, navigation)
    val trading = Trading(client, entityInteraction)
    val memoryBank = MemoryBank()
    val containerMemory = ContainerMemory(memoryBank.world)
    val playstyle = PlaystyleState()

    val promptFiles = PromptFiles(dataDir.resolve("prompts"))

    // fixed at startup so system prompts cache
    val character: String = buildString {
        append(profile.personality.trim().ifEmpty { promptFiles.load("character") })
        if (profile.examples.isNotEmpty()) {
            append("\n\nExamples of how you talk:")
            profile.examples.forEach { append("\n- ").append(it.trim()) }
        }
    }
    private val promptPrefix = profile.systemPromptPrefix.trim()

    fun withPrefix(prompt: String): String = if (promptPrefix.isEmpty()) prompt else "$promptPrefix\n\n$prompt"

    val relationships = RelationshipTracker()
    val prompter = Prompter(this)
    override val history = History({ config.behavior.historyWindowSize }, events) { summaryLlm }
    val actionManager = ActionManager(this)
    override val goalManager = GoalManager(botState::enchantedGear, InventoryGoals(
        known = { BuiltInRegistries.ITEM.containsKey(Identifier.parse(it)) },
        enabled = inventoryOps::privateSurvivalHelper,
        count = { id -> client.player?.takeIf { it.isAlive }?.let { inventoryOps.countItem(Identifier.parse(id)) } },
    ))

    // Only the client tick reads stacks. HUD, planner and HTTP readers share one goal-scoped value.
    @Volatile private var holdings: Pair<String, String>? = null
    internal fun inventoryProgress(id: String) = holdings?.takeIf { it.first == id }?.second

    private fun refreshHoldings() {
        val goal = goalManager.getActiveGoal()
        val player = client.player
        holdings = if (goal == null || player == null) null
        else if (goalManager.checkingInventory(goal)) goal.id to "Checking inventory after death…"
        else if (!player.isAlive) null
        else {
            val owned = player.inventory.nonEmptyStacks().mapTo(mutableSetOf()) { it.value.itemId.toString() }
            goalManager.inventoryProgress(goal, owned)?.let { goal.id to it }
        }
    }

    val selfPrompter = SelfPrompter(this)
    val episodicMemory = EpisodicMemory()
    val driveEngine = DriveEngine()
    val rpAgent = RpAgent(rpLlm, promptFiles, relationships, character, events, ::withPrefix)
    val socialAgent = SocialAgent(socialLlm, promptFiles, relationships, profile.name, character, events, ::withPrefix)
    val reflector = Reflector(
        llm = reflectorLlm,
        promptFiles = promptFiles,
        episodicMemory = episodicMemory,
        relationships = relationships,
        events = events,
        onProjectIdea = { driveEngine.setProjectIdea(it) },
        withPrefix = ::withPrefix
    )
    val modeRunner = ModeRunner(this)
    internal val assists = SurvivalAssists()
    internal val playerHabits = PlayerHabits()
    internal val shieldRoutine = ShieldRoutine()
    internal val expeditionBank = ExpeditionBank()
    private val refill = HotbarRefill()
    val idleLook = IdleLook(this)
    val scriptEngine = ScriptEngine(this)
    val storage = BotStorage(this)
    val savedActions = SavedActionStore(this)
    val packs = PackManager(this)
    val gaps = GapRecorder(this)
    val packDev = PackDevLane(this)
    val knowledge = Knowledge(this)
    val research = ResearchBot(this)
    private var researchMailTicks = 0
    val deathWatcher = DeathWatcher(this)
    val sessionLogger = SessionLogger(this)
    private val brainPrompter by lazy {
        BrainPrompter(this, KnowledgeLibrary(promptFiles, gameDir, packs::knowledge, packs::knowledgeOverview, { config.knowledge.maxPromptChars }, ::knowledgeLine))
    }

    @Volatile private var cachedKnowledgeKey: Any? = null
    @Volatile private var cachedKnowledgeLine: String = ""

    private fun knowledgeLine(): String {
        if (!config.knowledge.enabled) return ""
        val fp = runCatching { SkillStore.fingerprint() }.getOrNull()
        if (fp != null && fp == cachedKnowledgeKey) return cachedKnowledgeLine
        val counts = runCatching { knowledge.cards() }.getOrDefault(emptyList()).groupingBy { it.mod }.eachCount()
        val line = if (counts.isEmpty()) "" else
            "Knowledge cards (look up with knowledge(query); the Task has the tool too): " +
                counts.entries.sortedBy { it.key }.joinToString { "${it.key} (${it.value})" }
        cachedKnowledgeKey = fp
        cachedKnowledgeLine = line
        return line
    }
    val brain = Brain(this)
    val vision = VisionService(this)

    @Volatile
    override var currentDirective: TaskDirective? = null
        private set

    @Volatile
    var lastDirective: EndedDirective? = null
        private set
    private val directiveLock = Any()
    private val toolGrants = ToolGrants()

    @Volatile
    override var lastDirectiveAt = 0L
        private set

    @Volatile
    var lastSpoken: Spoken? = null
        private set

    @Volatile
    var sheltered = false

    override val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    // after scope because VoiceService launches coroutines on it
    val voice = VoiceService(object : VoiceHost {
        override val voiceConfig get() = config.voice
        override val scope get() = this@Agent.scope
        override fun playerName(id: UUID) = client.connection?.getPlayerInfo(id)?.profile?.name()
        override fun selfId() = client.player?.uuid
        override fun knownNames() = (listOf(profile.name) + client.level?.players()?.map { it.name.string }.orEmpty()).distinct()
        // off the client thread, world can change under us
        override fun playerDistances(): Map<String, Double> = runCatching {
            val self = client.player ?: return@runCatching emptyMap()
            client.level?.players().orEmpty().filter { it !== self }.associate { it.name.string to self.distanceTo(it).toDouble() }
        }.getOrDefault(emptyMap())
        override fun intercept(t: Transcript): Intercepted? = packs.interceptVoice(t)
        override suspend fun meaningful(t: Transcript): Boolean? {
            if (!decisions.enabled) return null
            val p = decisions.voiceClear(t.speaker.name, t.text, rpAgent.recentLines(6), t.utterance.durationMs,
                VoiceFilter.voicedMs(t.utterance.pcm, config.voice.segmenter.voicedRms)) ?: return null
            return p >= VOICE_CLEAR_MIN
        }
        override fun deliver(batch: List<Transcript>) = batch.forEach(::onVoiceMessage)
        override fun event(type: String, data: Map<String, Any?>) = onVoiceEvent(type, data)
    })
    internal val taskLoop = TaskLoop(this).also {
        it.onWorkerFailure = brain::discardStepFor
        it.onWorkerCheckpoint = brain::readyStepFor
    }
    // start() runs on every join, only tell about saved goals on the first one
    private val firstStart = AtomicBoolean(true)

    private val lastBlockerRef = AtomicReference<String?>(null)
    @Volatile private var lastBlockedReason: String? = null

    // captureView frame for the next user msg, some servers reject images in tool results
    private val pendingVisionFrameRef = AtomicReference<ImageAttachment?>(null)
    private val pendingBrainVisionFrameRef = AtomicReference<ImageAttachment?>(null)

    private data class ChatLine(val sender: String, val message: String, val pre: ChatAddressing.PreCheck)
    private val chatQueue = Channel<ChatLine>(Channel.UNLIMITED)

    val chattiness: Chattiness = Chattiness.parse(profile.chattiness)
        ?: Chattiness.NORMAL.also { logger.warn("Profile chattiness '{}' is not quiet, normal or chatty; using normal", profile.chattiness) }

    @Volatile private var lastGoalCheckAt = 0L

    internal data class WorldPulseSnapshot(
        val stats: String,
        val equipment: String,
        val inventory: String,
        val nearby: String,
        val worldSense: WorldAssessment? = null,
        val gearProgress: String? = null,
        val emptyPickupRadius: Int? = null
    ) {
        // A recovery can start between pulses and can stay assigned past the despawn estimate.
        fun workerNearby(current: TaskDirective?, recovery: TaskDirective?): String {
            if (emptyPickupRadius == null || current == null || current === recovery) return nearby
            return "$nearby\nNo pickup candidates within $emptyPickupRadius blocks. Skip collect here."
        }
    }

    @Volatile private var worldPulse: WorldPulseSnapshot? = null
    private var pulseTickCounter = 0
    private var checkpointTicks = 0

    // Change the rules only between jobs: an existing Baritone process already has its targets.
    internal fun selectFairPlay(enabled: Boolean): String? {
        if (disconnected || (enabled && !inventoryOps.privateSurvivalHelper())) return "Private survival Helper only."
        if (isProcessing || actionManager.currentAction != null || modeRunner.isRunning || navigation.isPathing ||
            brain.isThinking || currentDirective != null || recoveryInFlight)
            return "Finish or stop the task before switching Fair play."
        fairPlay = enabled
        worldPulse = null
        memoryBank.survival.suspendSampling()
        sightMemory.suspendSampling()
        navigation.forgetFailedTargets(keepHazards = true)
        return null
    }

    internal fun worldPulseSnapshot(): WorldPulseSnapshot? = worldPulse

    fun currentDimension(): String =
        WorldPos.normalizeDimension(client.level?.dimension()?.identifier()?.path)

    fun currentWorldPos(): WorldPos? {
        val pos = client.player?.blockPosition() ?: return null
        return WorldPos(pos.x, pos.y, pos.z, currentDimension())
    }

    fun activePlaystyle(): Playstyle = playstyle.current(config.behavior.playstyle)

    fun maybeInferPlaystyle(text: String) {
        val changed = playstyle.applyInferred(
            text = text,
            preference = config.behavior.playstyle,
            hasHome = memoryBank.world.home() != null
        )
        if (changed != null) {
            BrainEventBus.emit("playstyle", mapOf("style" to changed.posture.wire, "source" to changed.source, "reason" to changed.reason))
        }
    }

    internal fun assessWorldSenseOnMainThread(): WorldAssessment? {
        val player = client.player ?: return null
        val level = client.level ?: return null
        val feet = player.blockPosition()
        val dim = WorldPos.normalizeDimension(level.dimension().identifier().path)
        val (used, total, items) = botState.getInventorySenseSummary()
        val snap = playstyle.snapshot(config.behavior.playstyle)
        val safeMode = player.isCreative || player.isSpectator || level.difficulty == Difficulty.PEACEFUL
        return WorldSense.assess(
            WorldSenseInput(
                pos = WorldPos(feet.x, feet.y, feet.z, dim),
                timeOfDay = worldReader.getTimeOfDay(),
                biome = worldReader.getBiome(),
                openSky = level.canSeeSky(feet.above()),
                isThundering = level.isThundering,
                isSafeMode = safeMode,
                health = player.health.toDouble(),
                maxHealth = player.maxHealth.toDouble(),
                foodLevel = player.foodData.foodLevel,
                usedSlots = used,
                totalSlots = total,
                items = items,
                memory = memoryBank.world,
                playstyle = snap.posture,
                playstylePreference = config.behavior.playstyle,
                playstyleReason = snap.reason,
                proactiveness = config.behavior.proactiveness,
                activeGoal = goalManager.getActiveGoal()?.description
            )
        )
    }

    private fun refreshWorldPulseOnMainThread() {
        try {
            observeSurvival()
        } catch (e: RuntimeException) {
            (if (fairPlay) sightMemory else memoryBank.survival).suspendSampling()
            logger.warn("Survival observation skipped: {}", e.toString())
        }
        val player = client.player
        if (player == null || client.level == null) {
            worldPulse = null
            return
        }
        worldPulse = try {
            val stats = botState.getCompactStatsText()
            val scan = botState.scanNearby(discarded = pickups::recentDump, canApproach = pickups::canApproach)
            if (stats == "Not connected") null
            else WorldPulseSnapshot(stats, botState.getEquipmentText(), botState.getInventoryText(),
                scan.text, assessWorldSenseOnMainThread(),
                goalManager.getActiveGoal()?.let { goal ->
                    EnchantedGearGoal.parse(goal.description)?.let { requirement ->
                        val owned = player.inventory.nonEmptyStacks().mapTo(mutableSetOf()) { it.value.itemId.toString() }
                        requirement.briefing(botState.enchantedGear(), owned)
                    }
                },
                scan.emptyPickupRadius?.takeIf { config.behavior.fastMacros && activeSurvivalHelper(requireDirective = false) })
        } catch (e: RuntimeException) {
            logger.warn("World pulse refresh failed: {}", e.toString())
            null
        }
    }

    override val isProcessing: Boolean get() = taskLoop.isProcessing
    private var statusTickCounter = 0
    private var goalCheckTickCounter = 0
    private var driveTickCounter = 0
    private var reflectTickCounter = 0
    private var lastObservedHealth = -1f
    private var lastIdleItemCount = -1
    @Volatile private var lastCombatAlertAt = 0L
    @Volatile private var lastRetreatNoteAt = 0L
    @Volatile private var lastPeriodicReflectAt = System.currentTimeMillis()
    @Volatile private var hasActivitySinceLastReflect = false
    private val resetEpoch = AtomicInteger(0)

    init {
        scope.launch {
            for (line in chatQueue) {
                try {
                    routeChat(line.sender, line.message, line.pre)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Chat routing failed for {}", line.sender, e)
                }
            }
        }
    }

    override val behavior get() = config.behavior

    fun saveConfig() = synchronized(settingsLock) { config.save(gameDir) }

    fun updateBehavior(transform: (BehaviorConfig) -> BehaviorConfig): BehaviorConfig = synchronized(settingsLock) {
        val prev = config.behavior
        val next = transform(prev)
        config.behavior = next
        syncBehaviorSubsystems(prev, next)
        runCatching { saveConfig() }.onFailure { logger.warn("saving config failed: {}", it.toString()) }
        next
    }

    private fun syncBehaviorSubsystems(prev: BehaviorConfig, next: BehaviorConfig) {
        rpAgent.enabled = next.rpAgent
        if (next.brainEnabled && !prev.brainEnabled) brain.start()
        val drivesOn = next.brainEnabled && next.effectiveAutonomousDrives
        driveEngine.enabled = drivesOn
        if (!drivesOn && prev.effectiveAutonomousDrives) driveEngine.reset()
        if (!next.effectiveSocialFrontEnd && prev.effectiveSocialFrontEnd) socialAgent.reset()
        if (!next.effectiveReflector && prev.effectiveReflector) reflector.reset()
    }

    fun updateSettings(body: JsonObject): SettingsUpdate.Result = synchronized(settingsLock) {
        val update = SettingsUpdate.apply(config, configRefs, body)
        if (update.changed.isEmpty()) return update
        val next = update.config
        val voiceWas = config.voice
        val behaviorWas = config.behavior
        config.applySettings(update)
        syncBehaviorSubsystems(behaviorWas, next.behavior)
        if (update.changed.any { it in LLM_SETTING_KEYS }) {
            llms = roster.build(llms)
        }
        training.settingsChanged()
        if ("decisions" in update.changed) decisionService = buildDecisions()
        if ("voice" in update.changed) {
            if (config.voice.enabled) ToolRegistry.register(SpeakTool) else ToolRegistry.unregister("speak")
            voice.reconfigure(voiceWas)
        }
        logger.info("Settings changed ({}): brain {}/{}, task {}, rp {}/{}", update.changed.joinToString(),
            llmConfig.provider, llmConfig.model, taskModelLabelFor(currentDirective), rpLlmConfig.provider, rpLlmConfig.model)
        saveConfig()
        update
    }

    override fun taskLlmConfigFor(directive: TaskDirective?): LlmConfig = modelRouter.configFor(directive)

    override fun taskLlmFor(directive: TaskDirective?): LlmClient = modelRouter.clientFor(directive)

    override fun taskModelLabelFor(directive: TaskDirective?): String = modelRouter.labelFor(directive)

    fun availableTaskModelIds(): List<String> = modelRouter.availableIds()

    fun hasMultipleTaskModels() = config.modelSelection.enabled && availableTaskModelIds().size >= 2
    fun brainCanCaptureView(): Boolean =
        config.vision.enabled && config.vision.llmAttach != "off" &&
            (llmConfig.supportsVision || (config.brainModelSelection.enabled && config.brainModelSelection.models.any { it.enabled && it.llm.supportsVision }))
    fun brainIncludeQuickAction(): Boolean = config.behavior.fastMacros
    fun brainIncludeTrust(): Boolean = config.behavior.agentMode != AgentMode.HELPER
    override val brainNativeToolCalls get() = llmConfig.nativeToolCalls
    override fun brainSystemPrompt() = brainPrompter.buildSystemPrompt()
    override suspend fun prepareBrainTurn() {
        try {
            onMainThread { refreshWorldPulseOnMainThread() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("World pulse refresh skipped: {}", e.toString())
        }
    }
    override fun brainStatusNote(wakeNote: String?) = brainPrompter.buildStatusNote(wakeNote)
    override suspend fun limitStepAdvice() = onMainThread {
        config.behavior.fastMacros && inventoryOps.privateSurvivalHelper()
    }
    override fun brainToolSchemas() = BrainToolRegistry.schemas(
        includeModelParameter = hasMultipleTaskModels(),
        includeFollowUp = privateAssists(),
        includeCaptureView = brainCanCaptureView(),
        includeQuickAction = brainIncludeQuickAction(),
        includeTrust = brainIncludeTrust()
    )
    override fun findBrainTool(name: String) = BrainToolRegistry.get(
        name,
        includeModelParameter = hasMultipleTaskModels(),
        includeFollowUp = privateAssists(),
        includeCaptureView = brainCanCaptureView(),
        includeQuickAction = brainIncludeQuickAction(),
        includeTrust = brainIncludeTrust()
    )
    override suspend fun brainVisionFrame(): ImageAttachment? = vision.attachmentForLlm(llmConfig)
    override fun drainBrainVisionFrame(): ImageAttachment? = pendingBrainVisionFrameRef.getAndSet(null)
    fun stashBrainVisionFrame(image: ImageAttachment) = pendingBrainVisionFrameRef.set(image)
    override suspend fun submitBrainDirective(directive: TaskDirective) = submitDirective(directive)
    override suspend fun runBrainTool(tool: Tool, args: Map<String, Any?>): String =
        if (tool is PlannerGoalTool) tool.runAsPlanner(this, args) else tool.execute(this, args)
    override val selfPrompterDormant get() = selfPrompter.dormant
    override val recoveryInFlight get() = deathWatcher.recoveryInFlight
    override val currentObjective get() = currentDirective?.objective
    override val currentAction get() = actionManager.currentAction
    override val currentActionAgeMs get() = actionManager.currentActionAgeMs
    override val actionBusy get() = actionManager.isBusy
    override fun madeProgressWithin(ms: Long) = navigation.madeProgressWithin(ms)

    fun start() {
        worldPulse = null
        navigation.forgetFailedTargets()
        pickups.reset()
        ConfigValidation.warningsFor(config, configRefs.warnings).forEach { logger.warn("Config: {}", it) }
        sessionLogger.start()
        training.start()
        ToolRegistry.registerDefaults()
        assists.reset()
        refill.reset()
        SurvivalAssistTool.syncRegistration(privateAssists())
        if (!scriptEngine.available) listOf("runScript", "saveSkill", "scriptApi").forEach(ToolRegistry::unregister)
        val unsafe = config.unsafe
        if (!unsafe.http.enabled) ToolRegistry.unregister("httpRequest")
        if (!unsafe.webSearch.enabled) ToolRegistry.unregister("webSearch")
        if (!unsafe.workspace.enabled) ToolRegistry.unregister("workspace")
        WorkspaceTool.resetSession()
        ItemNames.reset()
        if (!config.vision.enabled || config.vision.llmAttach == "off") ToolRegistry.unregister("captureView")
        if (!config.voice.enabled) ToolRegistry.unregister("speak")
        vision.start()
        voice.start()
        savedActions.loadAndRegister()
        // reload packs off the client thread since pack scripts may query the world on it
        scope.launch {
            packs.reload()
            knowledge.researchMissing()
        }
        storage.loadIfExists()
        scope.launch { runCatching { gaps.reconcileOfflineFixes() } }
        driveEngine.reset()
        driveEngine.enabled = config.behavior.brainEnabled && config.behavior.effectiveAutonomousDrives
        lastObservedHealth = -1f
        lastIdleItemCount = -1
        configureBaritone()
        scope.launch { RecipeIndex.warm() }
        rpAgent.enabled = config.behavior.rpAgent
        logger.info("Agent '${profile.name}' started (LLM: ${taskLlm.providerName}, model: ${llmConfig.model}, decisions: ${decisions.enabled})")
        if (config.behavior.brainEnabled) brain.start()
        packDev.start()
        research.start()
        if (firstStart.compareAndSet(true, false) && config.behavior.brainEnabled) {
            goalManager.getActiveGoal()?.let { persisted ->
                selfPrompter.dormant = true
                brain.onEvent("SYSTEM",
                    "A goal persisted from a previous session exists: \"${persisted.description}\". " +
                        "Resume with directTask, or pauseGoal with the real blocker. Use goalComplete only for verified success. " +
                        "It stays dormant (no further reminders) until you issue a directive.")
            }
        }
        if (config.behavior.selfPrompter && config.behavior.defaultGoal.isNotBlank()) {
            selfPrompter.start(config.behavior.defaultGoal)
        }
        if (config.behavior.greetOnJoin) greetOnJoin()
    }

    private fun greetOnJoin() {
        scope.launch {
            if (!awaitUntil(20_000) { client.player != null && client.level != null }) return@launch
            delay(2_500)
            val style = if (config.behavior.agentMode == AgentMode.HELPER) "(one short, direct line)" else "(one line, in character)"
            onSystemEvent("SYSTEM",
                "You just joined the server. Greet everyone with a short, friendly introduction " +
                    "$style so they know you have arrived.")
        }
    }

    private fun configureBaritone() {
        if (!navigation.isAvailable) return
        // warm up off the render thread so the first mine/farm doesn't deadlock the client
        scope.launch { navigation.warmRegistry() }
        navigation.maxTravelBlocks = config.behavior.maxTravelBlocks
        navigation.configureBaritone(
            allowSprint = config.behavior.baritoneAllowSprint,
            allowParkour = config.behavior.baritoneAllowParkour,
            allowBreak = config.behavior.baritoneAllowBreak,
            allowPlace = config.behavior.baritoneAllowPlace
        )
        navigation.configureDangerAvoidance()
        navigation.configureElytra()
    }

    fun tick() {
        deathWatcher.tick()
        if (pulseTickCounter == 0 || client.player?.isAlive != true) refreshHoldings()
        SurvivalAssistTool.syncRegistration(privateAssists())
        modeRunner.tick()
        playerHabits.lightTrail(this)
        if (!playerHabits.enabled || assists.paused(SurvivalAssists.Feature.REFILL)) refill.reset() else refill.tick(this)
        idleLook.tick(client)
        packs.tick()
        gaps.tick()
        if (++researchMailTicks >= 200) {
            researchMailTicks = 0
            scope.launch { research.deliver() }
        }
        selfPrompter.tick()
        vision.tick()
        training.tick()
        if (config.behavior.brainEnabled) brain.tick()

        if (++pulseTickCounter >= 10) {
            pulseTickCounter = 0
            refreshWorldPulseOnMainThread()
        }

        // Helper mode has no periodic narrative reflection to save its observations.
        if (++checkpointTicks >= 1_200) {
            checkpointTicks = 0
            if (config.server.persistAgentState && activeSurvivalHelper(requireDirective = false) &&
                !memoryBank.survival.isEmpty) scope.launch(Dispatchers.IO) { storage.checkpoint() }
        }

        if (++goalCheckTickCounter >= 20) {
            goalCheckTickCounter = 0
            val autoCompleted = goalManager.checkAutomaticGoals { target ->
                when (target) {
                    is GoalTarget.InventoryItem -> inventoryOps.countItem(Identifier.parse(target.itemId)) >= target.count
                    is GoalTarget.LocationReached -> client.player?.blockPosition()?.let { pos ->
                        (target.x == null || abs(pos.x - target.x) <= target.tolerance) &&
                            (target.y == null || abs(pos.y - target.y) <= target.tolerance) &&
                            (target.z == null || abs(pos.z - target.z) <= target.tolerance)
                    } == true
                }
            }
            autoCompleted.forEach { logger.info("Auto-completed goal from world state: $it") }
            if (autoCompleted.isNotEmpty()) onGoalCompleted()
        }

        if (++driveTickCounter >= 20) {
            driveTickCounter = 0
            tickAutonomousDrivesOnMainThread()
        }

        if (++reflectTickCounter >= 200) {
            reflectTickCounter = 0
            tickPeriodicReflection()
        }

        if (++statusTickCounter >= 40) {
            statusTickCounter = 0
            val player = client.player ?: return
            memoryBank.evictOutOfRange(player.blockPosition(), dimension = currentDimension())
            val entities = buildJsonArray {
                for (e in worldReader.getNearbyEntities(32.0).take(20)) addJsonObject {
                    put("name", e.name)
                    put("type", e.type)
                    put("x", e.pos.x.toInt())
                    put("y", e.pos.y.toInt())
                    put("z", e.pos.z.toInt())
                    put("health", e.health ?: 0f)
                    put("distance", e.distance.roundTo(1))
                }
            }
            BrainEventBus.emit("status_update", mapOf(
                "health" to player.health.toInt().toString(),
                "max_health" to player.maxHealth.toInt().toString(),
                "food" to player.foodData.foodLevel.toString(),
                "x" to player.blockPosition().x.toString(),
                "y" to player.blockPosition().y.toString(),
                "z" to player.blockPosition().z.toString(),
                "action" to (actionManager.currentAction ?: "idle"),
                "goal" to (goalManager.getActiveGoal()?.description ?: ""),
                "objective" to (currentDirective?.objective ?: ""),
                "task_model" to taskModelLabelFor(currentDirective),
                "dimension" to (client.level?.dimension()?.identifier()?.path ?: "unknown"),
                "biome" to worldReader.getBiome(),
                "time" to worldReader.getTimeOfDayName(),
                "weather" to worldReader.getWeather(),
                "playstyle" to activePlaystyle().wire,
                "proactiveness" to config.behavior.proactiveness.wire,
                "nearby_entities" to entities.toString()
            ))
        }
    }

    fun noteActivity() {
        driveEngine.noteActivity()
        hasActivitySinceLastReflect = true
    }

    fun noteReflectionActivity() {
        hasActivitySinceLastReflect = true
    }

    fun onGoalCompleted() {
        noteActivity()
        triggerReflection("goal_complete", milestone = true)
    }

    fun onDeathRecorded(cause: String) {
        noteReflectionActivity()
        triggerReflection("death: $cause", milestone = true)
    }

    fun onWorldSystemMessage(raw: String, component: Component?) {
        if (!config.behavior.brainEnabled || !config.behavior.effectiveAutonomousDrives) return
        val key = (component?.contents as? TranslatableContents)?.key ?: return
        val selfNames = setOfNotNull(profile.name, client.user.name, client.player?.name?.string)
        if (selfNames.any { it.isNotBlank() && raw.contains(it, ignoreCase = true) }) return
        val subject = extractSystemMessagePlayer(component)
        val relevant = subject == null ||
            relationships.get(subject) != null ||
            runCatching {
                val p = client.player ?: return@runCatching false
                client.level?.players()?.any {
                    it !== p && it.name.string.equals(subject, ignoreCase = true) && p.distanceToSqr(it) <= 48.0 * 48.0
                } == true
            }.getOrDefault(false)
        if (!relevant) return
        when {
            key.startsWith("chat.type.advancement.") ->
                driveEngine.recordSignal("player_advancement", raw.take(160))
            key.startsWith("death.") ->
                driveEngine.recordSignal("player_death", raw.take(160))
        }
    }

    private fun extractSystemMessagePlayer(component: Component): String? {
        val contents = component.contents as? TranslatableContents ?: return null
        val first = contents.args.firstOrNull() ?: return null
        val text = when (first) {
            is Component -> first.string
            else -> first.toString()
        }.trim()
        return text.takeIf { it.isNotEmpty() && !it.contains(' ') }
    }

    private fun tickAutonomousDrivesOnMainThread() {
        val activeDrives = config.behavior.brainEnabled && config.behavior.effectiveAutonomousDrives
        driveEngine.enabled = activeDrives
        val player = client.player
        val level = client.level
        if (!activeDrives || player == null || level == null ||
            player.isDeadOrDying || player.health <= 0f || player.isSleeping || sheltered
        ) {
            lastObservedHealth = -1f
            lastIdleItemCount = -1
            return
        }

        val nearbyPlayerEntities = level.players().filter { it !== player && player.distanceToSqr(it) <= 24.0 * 24.0 }
        val closePlayer = nearbyPlayerEntities.minByOrNull { player.distanceToSqr(it) }
            ?.takeIf { player.distanceToSqr(it) <= 6.0 * 6.0 }

        val health = player.health
        if (lastObservedHealth > 0f && health > 0f && health < lastObservedHealth - 0.5f && closePlayer != null) {
            driveEngine.recordSignal("player_hit", "You took damage while ${closePlayer.name.string} was right beside you.")
        }
        lastObservedHealth = health

        val busy = isProcessing || actionManager.isBusy || modeRunner.isRunning || brain.isThinking
        val stacks = player.inventory.nonEmptyStacks().map { it.value }
        val totalItems = stacks.sumOf { it.count }
        if (!busy && !deathWatcher.recoveryInFlight) {
            if (lastIdleItemCount >= 0 && totalItems > lastIdleItemCount && closePlayer != null) {
                driveEngine.recordSignal("player_gift", "You picked up items while ${closePlayer.name.string} was right next to you.")
            }
            lastIdleItemCount = totalItems
        } else {
            lastIdleItemCount = -1
        }

        val safeMode = player.isCreative || player.isSpectator || level.difficulty == Difficulty.PEACEFUL
        val foodCount = if (safeMode) Int.MAX_VALUE else stacks.filter { it.get(DataComponents.FOOD) != null }.sumOf { it.count }
        val hasHome = memoryBank.world.home() != null
        val hasBedOrHome = stacks.any { it.`is`(ItemTags.BEDS) } ||
            hasHome ||
            memoryBank.world.respawnAnchor() != null ||
            memoryBank.recall("bed") != null
        val feet = player.blockPosition()
        val sense = worldPulse?.worldSense ?: runCatching { assessWorldSenseOnMainThread() }.getOrNull()
        val isDuskOrNight = NightSchedule.needsNightSafety(
            NightContext(
                isCreativeOrSpectator = player.isCreative || player.isSpectator,
                isPeaceful = level.difficulty == Difficulty.PEACEFUL,
                isHard = level.difficulty == Difficulty.HARD,
                isOverworld = level.dimension() == Level.OVERWORLD,
                isThundering = level.isThundering,
                timeOfDay = worldReader.getTimeOfDay(),
                biome = worldReader.getBiome(),
                openSky = level.canSeeSky(feet.above()),
                blockLight = level.getBrightness(LightLayer.BLOCK, feet),
            )
        )
        val onlineTotal = client.connection?.onlinePlayers?.size ?: level.players().size
        val snapshot = DriveSnapshot(
            nowMs = System.currentTimeMillis(),
            isBusy = busy,
            hasActiveGoal = goalManager.getActiveGoal() != null && !selfPrompter.dormant,
            hasActiveDirective = currentDirective != null,
            inDeathRecovery = deathWatcher.recoveryInFlight,
            llmPaused = llmPaused,
            foodCount = foodCount,
            healthRatio = if (safeMode) 1.0 else (health / player.maxHealth.coerceAtLeast(1f)).toDouble().coerceIn(0.0, 1.0),
            hasBedOrHome = hasBedOrHome,
            isDuskOrNight = isDuskOrNight,
            nearbyPlayers = nearbyPlayerEntities.map { it.name.string },
            otherPlayersOnline = (onlineTotal - 1).coerceAtLeast(0),
            proactiveness = config.behavior.proactiveness,
            playstyle = activePlaystyle(),
            freeInventorySlots = sense?.freeSlots ?: 18,
            totalInventorySlots = sense?.totalSlots ?: 36,
            hasHome = hasHome,
            atHome = sense?.atHome == true,
            hasActiveRelocation = memoryBank.world.activeRelocation() != null,
            lowDurabilityGear = sense?.tripKit?.lowDurabilityGear.orEmpty(),
            isSafeMode = safeMode
        )
        driveEngine.evaluate(snapshot)?.let { thought -> brain.onDrive(thought) }
    }

    private fun tickPeriodicReflection() {
        if (!config.behavior.brainEnabled || !config.behavior.effectiveReflector || client.player == null || llmPaused) return
        val now = System.currentTimeMillis()
        if (!hasActivitySinceLastReflect || now - lastPeriodicReflectAt < PERIODIC_REFLECT_INTERVAL_MS) return
        lastPeriodicReflectAt = now
        triggerReflection("periodic", milestone = false) { saved ->
            if (saved) {
                hasActivitySinceLastReflect = false
                lastPeriodicReflectAt = System.currentTimeMillis()
            } else {
                // skipped or empty, retry in 60s
                lastPeriodicReflectAt = System.currentTimeMillis() - PERIODIC_REFLECT_INTERVAL_MS + 60_000L
            }
        }
    }

    fun triggerReflection(trigger: String, milestone: Boolean = false, onDone: ((Boolean) -> Unit)? = null) {
        if (!config.behavior.brainEnabled || !config.behavior.effectiveReflector || llmPaused) {
            onDone?.invoke(false)
            return
        }
        val completed = goalManager.getAllGoals()
            .filter { it.status == GoalStatus.COMPLETED }
            .takeLast(5)
            .map { it.description }
        val ctx = ReflectionContext(
            trigger = trigger,
            recentChat = rpAgent.recentLines(10),
            recentOutcomes = history.recentOutcomes(10).map { it.describe() },
            activeGoals = goalManager.toText(),
            completedGoals = completed,
            relationships = relationships.toText(),
            recentEpisodes = episodicMemory.toCompactText(limit = 6)
        )
        scope.launch {
            val saved = reflector.reflect(ctx, milestone = milestone, llmPaused = llmPaused)
            if (saved != null) {
                withContext(Dispatchers.IO) { storage.save() }
            }
            onDone?.invoke(saved != null)
        }
    }

    fun onChatMessage(sender: String, message: String, whisper: Boolean = false) {
        BrainEventBus.emit("message_received", mapOf("sender" to sender, "content" to message))
        noteActivity()
        voice.noteTextChat(sender)
        packs.fire("chat", mapOf("sender" to sender, "message" to message, "whisper" to whisper))
        val speakers = recentSpeakers()
        rpAgent.recordChat(sender, message)
        relationships.recordInteraction(sender)
        val pre = addressingPreCheck(sender, message, whisper, speakers)
        if (decisions.enabled && decisions.settings.chatTriage) chatQueue.trySend(ChatLine(sender, message, pre))
        else routeByAddressing(sender, message, pre, addressed = null, hint = null)
    }

    private fun onVoiceMessage(t: Transcript) {
        val sender = t.speaker.name
        val message = "(voice) ${t.text}"
        noteActivity()
        val speakers = recentSpeakers()
        rpAgent.recordChat(sender, message)
        relationships.recordInteraction(sender)
        val pre = addressingPreCheck(sender, message, t.utterance.line == "whisper", speakers)
        val overlap = t.utterance.overlapsWith.takeIf { it.isNotEmpty() }?.let { "$sender spoke at the same time as ${it.joinToString()}." }
        if (decisions.enabled && decisions.settings.chatTriage) chatQueue.trySend(ChatLine(sender, message, pre))
        else routeByAddressing(sender, message, pre, addressed = null, hint = overlap)
    }

    private fun onVoiceEvent(type: String, data: Map<String, Any?>) {
        val busType = VOICE_BUS_EVENTS[type] ?: return
        BrainEventBus.emit(busType, data.filterValues { it != null }.mapValues { (_, v) -> if (v is List<*>) v.joinToString() else v.toString() })
        if (type in PACK_VOICE_EVENTS) packs.fire(type, data.filterValues { it != null })
    }

    private fun recentSpeakers(): Set<String> =
        rpAgent.recentLines(10).mapNotNullTo(HashSet()) { it.substringBefore(": ", "").takeIf(String::isNotBlank) }

    private fun addressingPreCheck(sender: String, message: String, whisper: Boolean, speakers: Set<String>): ChatAddressing.PreCheck {
        val bots = setOf(profile.name, client.user.name)
        // self-prompter messages arrive with the bot's own name as sender
        if (sender in bots) return ChatAddressing.PreCheck.ADDRESSED
        val others = client.level?.players()?.map { it.name.string }.orEmpty() + speakers - sender
        return ChatAddressing.preCheck(message, bots, others.toSet(), whisper)
    }

    private suspend fun routeChat(sender: String, message: String, pre: ChatAddressing.PreCheck) {
        val epoch = resetEpoch.get()
        val players = try {
            onMainThread {
                refreshWorldPulseOnMainThread()
                client.level?.players()?.map { it.name.string }.orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val triage = decisions.triageChat(
            bot = profile.name,
            speaker = sender,
            message = message,
            recentChat = rpAgent.recentLines(6),
            botActivity = currentDirective?.objective ?: actionManager.currentAction ?: "idle",
            players = players
        ) ?: run {
            if (resetEpoch.get() != epoch) return
            return routeByAddressing(sender, message, pre, addressed = null, hint = null)
        }
        if (resetEpoch.get() != epoch) return

        applyMood(sender, message, triage.mood)
        val intent = triage.intent?.takeIf { decisions.isConfident(it) }?.choice
        if (intent == DecisionService.INTENT_NOISE && pre != ChatAddressing.PreCheck.ADDRESSED) {
            BrainEventBus.emit("chat_ignored", mapOf("sender" to sender, "content" to message, "by" to "noise"))
            return
        }
        val effChattiness = ChatPolicy.effectiveChattiness(config.behavior.agentMode, chattiness)
        val route = ChatAddressing.route(pre, triage.addressed, effChattiness)

        if (!llmPaused && config.behavior.brainEnabled && config.behavior.effectiveSocialFrontEnd &&
            route != ChatAddressing.Route.IGNORE && intent == DecisionService.INTENT_SOCIAL
        ) {
            val brainGen = brain.currentGeneration()
            val activity = currentDirective?.objective ?: actionManager.currentAction ?: "idle"
            val pulseStats = worldPulse?.stats
            val basePulse = if (pulseStats != null) "$activity | $pulseStats" else activity
            val activityPulse = if (route == ChatAddressing.Route.BRAIN_MAYBE) {
                "$basePulse | note: this message may not be directly addressed to you; reply [SILENT] unless joining in feels natural"
            } else basePulse
            val outcome = withTimeoutOrNull(SOCIAL_FRONT_END_TIMEOUT_MS) {
                socialAgent.respond(sender, message, rpAgent.recentLines(8), activityPulse)
            } ?: SocialOutcome.Escalate
            if (resetEpoch.get() != epoch) return
            when (outcome) {
                is SocialOutcome.Reply -> {
                    if (repeatOf(outcome.text, sender) == null) {
                        deliverLine(outcome.text, sender, fromTask = false, aloud = null, skipRpRewrite = true)
                        brain.noteSocialExchange(sender, message, outcome.text, expectedGeneration = brainGen)
                    }
                    return
                }
                SocialOutcome.Silent -> return
                SocialOutcome.Escalate -> {}
            }
        }

        val preempt = ChatPolicy.shouldPreemptOnChat(
            mode = config.behavior.agentMode,
            route = route,
            intent = intent,
            message = message,
            busy = currentDirective != null || actionManager.isBusy || brain.isThinking,
            botNames = setOf(profile.name, client.user.name)
        )
        if (preempt != PreemptReason.NONE) preemptTask()
        val hint = buildString {
            append("Intuition about $sender's last message (decision model): ")
            append(intent?.let { "intent=$it" } ?: "intent unclear")
            triage.mood?.takeIf { decisions.isConfident(it) }?.let { append(", tone=${MOOD_NAMES[moodLevel(it.score)]}") }
            when (preempt) {
                PreemptReason.STOP -> append(". The Task was already stopped as asked; acknowledge it")
                PreemptReason.NEW_TASK -> append(". The previous Task was preempted for this new instruction")
                PreemptReason.NONE -> {}
            }
            append(".")
        }
        routeByAddressing(sender, message, pre, triage.addressed, hint, alreadyPreempted = preempt != PreemptReason.NONE)
    }

    private fun routeByAddressing(
        sender: String,
        message: String,
        pre: ChatAddressing.PreCheck,
        addressed: Double?,
        hint: String?,
        alreadyPreempted: Boolean = false
    ) {
        val effChattiness = ChatPolicy.effectiveChattiness(config.behavior.agentMode, chattiness)
        val route = ChatAddressing.route(pre, addressed, effChattiness)
        var effectiveHint = hint
        if (!alreadyPreempted) {
            val preempt = ChatPolicy.shouldPreemptOnChat(
                mode = config.behavior.agentMode,
                route = route,
                intent = null,
                message = message,
                busy = currentDirective != null || actionManager.isBusy || brain.isThinking,
                botNames = setOf(profile.name, client.user.name)
            )
            if (preempt != PreemptReason.NONE) {
                preemptTask()
                if (preempt == PreemptReason.STOP) {
                    val stopNote = "The Task was already stopped as asked; acknowledge it."
                    effectiveHint = listOfNotNull(effectiveHint, stopNote).joinToString(" ")
                }
            }
        }
        when (route) {
            ChatAddressing.Route.IGNORE -> BrainEventBus.emit("chat_ignored", mapOf(
                "sender" to sender, "content" to message, "by" to (addressed?.let { "addressed=${it.fixed(2)}" } ?: "precheck")))
            ChatAddressing.Route.BRAIN -> deliverChat(sender, message, effectiveHint)
            ChatAddressing.Route.BRAIN_MAYBE -> deliverChat(sender, message,
                listOfNotNull(effChattiness.maybeHint, effectiveHint).joinToString(" "))
        }
    }

    private fun deliverChat(sender: String, message: String, hint: String?) {
        maybeInferPlaystyle(message)
        if (config.behavior.brainEnabled) {
            val cards = runCatching { knowledge.mentions(message) }.getOrNull()
            brain.onPlayerMessage(sender, message, listOfNotNull(hint, cards).joinToString(" ").ifEmpty { null })
            return
        }
        if (taskLoop.isProcessing) {
            taskLoop.enqueueNote(sender, message)
            return
        }
        scope.launch { taskLoop.run(sender, message) }
    }

    private fun applyMood(sender: String, message: String, mood: Answer.Score?) {
        if (config.behavior.agentMode == AgentMode.HELPER) return
        if (!decisions.settings.social || mood == null || !decisions.isConfident(mood)) return
        val level = moodLevel(mood.score)
        val delta = DecisionService.MOOD_TRUST_DELTA[level]
        if (delta == 0) return
        relationships.adjustTrust(sender, delta, if (level == 0) "was hostile: \"${message.take(80)}\"" else null)
    }

    private fun moodLevel(score: Double) = Math.round(score).toInt().coerceIn(0, MOOD_NAMES.lastIndex)

    fun onSystemEvent(sender: String, content: String) {
        if (config.behavior.brainEnabled) brain.onEvent(sender, content) else injectTaskNote(sender, content)
    }

    // Called on the client thread. SelfDefenseMode already handles the escape and healing.
    fun onCombatAlert(reason: String, detail: String, routine: Boolean = false) {
        val now = System.currentTimeMillis()
        if (now - lastCombatAlertAt < COMBAT_ALERT_COOLDOWN_MS) return
        val message = "Combat retreat ($reason): $detail. Consider gearing up (weapon, shield, armor), eating, or taking shelter before continuing."
        if (routine || (!assists.paused(SurvivalAssists.Feature.QUIET) && deathWatcher.canNoteRetreat())) {
            // A later emergency must still be able to wake the Brain during this cooldown.
            if (now - lastRetreatNoteAt >= COMBAT_ALERT_COOLDOWN_MS) {
                lastRetreatNoteAt = now
                brain.noteEvent("SYSTEM", message)
            }
            return
        }
        lastCombatAlertAt = now
        onSystemEvent("SYSTEM", message)
    }

    fun injectTaskNote(sender: String, content: String) {
        brain.discardStep()
        taskLoop.enqueueNote(sender, content)
    }

    fun submitDirective(directive: TaskDirective): String? = submitRoutine(directive, bind = null)

    internal fun submitRoutine(
        directive: TaskDirective, valid: () -> Boolean = { true }, bind: ((TaskDirective) -> TaskRoutine?)?
    ): String? {
        brain.discardStep()
        noteReflectionActivity()
        val (prevActive, prevEnded) = synchronized(directiveLock) { currentDirective to lastDirective }
        val (escalated, autoEscNote) = TaskEscalation.resolveAutoEscalation(
            autoEscalate = config.behavior.autoEscalateTaskModel,
            directive = directive,
            previous = prevActive ?: prevEnded?.directive,
            previousOutcome = prevEnded?.outcome,
            lastBlockedReason = lastBlockedReason,
            router = modelRouter
        )
        val (resolvedModelId, modelWarning) = modelRouter.normalize(escalated.modelId)
        val next = if (escalated.modelId != resolvedModelId) escalated.copy(modelId = resolvedModelId) else escalated
        val previousAt = lastDirectiveAt
        val hadActiveDirective: Boolean
        val previous: TaskDirective?
        synchronized(directiveLock) {
            if (!valid()) return "The assignment was superseded."
            hadActiveDirective = currentDirective != null
            previous = currentDirective ?: lastDirective?.directive
            deathWatcher.revokePending()
            taskLoop.setRoutine(bind?.invoke(next))
            taskLoop.stopRequested = false
            currentDirective = next
            lastDirective = null
            lastDirectiveAt = System.currentTimeMillis()
        }
        lastBlockedReason = null
        if (hadActiveDirective || actionManager.isBusy) actionManager.interrupt()
        var warning: String? = listOfNotNull(autoEscNote, modelWarning).joinToString("\n").takeIf { it.isNotBlank() }
        if (previous != null) {
            taskLoop.removeQueuedNotesFrom("BRAIN")
            val outcome = history.compactForRetask(previous.objective)
            val progressed = goalManager.lastProgressAtMs > previousAt
            if (!progressed && TaskEscalation.similarObjectives(previous.objective, next.objective)) {
                val duplicate = "you already issued a near-identical directive (\"${previous.objective}\") " +
                    "and it ended without goal progress (outcome: $outcome). Change the approach " +
                    "or the briefing instead of re-issuing it."
                warning = listOfNotNull(warning, duplicate).joinToString("\n").takeIf { it.isNotBlank() }
            }
        }
        synchronized(directiveLock) {
            if (currentDirective === next && !taskLoop.stopRequested) {
                selfPrompter.resetBackoff()
                taskLoop.continueDirective("Begin the assigned task.")
            }
        }
        return warning
    }

    private fun preemptTask() {
        brain.preempt()
        stopTask()
    }

    fun stopTask() {
        stopWorker()
        actionManager.interrupt()
    }

    internal fun stopWorker() {
        synchronized(directiveLock) { deathWatcher.revokePending() }
        brain.discardStep()
        planner.cancelBrief()
        taskLoop.stop()
        retireDirective(currentDirective, "stopped")
        lastBlockedReason = null
    }

    private fun retireDirective(directive: TaskDirective?, outcome: String) {
        synchronized(directiveLock) {
            if (directive == null || directive !== currentDirective) return
            lastDirective = EndedDirective(directive, outcome, System.currentTimeMillis())
            currentDirective = null
        }
    }

    fun resumeLastDirective(): Boolean {
        synchronized(directiveLock) {
            if (currentDirective != null) return true
            val last = lastDirective?.takeIf { it.outcome != "stopped" } ?: return false
            currentDirective = last.directive
            lastDirective = null
            return true
        }
    }

    suspend fun reset(): Pair<Long, Boolean> {
        resetEpoch.incrementAndGet()
        socialAgent.reset()
        reflector.reset()
        driveEngine.reset()
        stopTask()
        selfPrompter.stop()
        selfPrompter.dormant = false
        taskLoop.reset()
        brain.reset()
        val settled = awaitUntil(10_000, 100) { !actionManager.isBusy && !taskLoop.isProcessing }
        if (!settled) logger.warn("Reset: task or action ({}) was still running after 10s, clearing anyway", actionManager.currentAction ?: "none")
        taskLoop.reset()
        brain.reset()
        socialAgent.reset()
        reflector.reset()
        driveEngine.reset()
        while (chatQueue.tryReceive().isSuccess) continue
        synchronized(directiveLock) {
            currentDirective = null
            lastDirective = null
        }
        lastDirectiveAt = System.currentTimeMillis()
        history.clear()
        goalManager.clear()
        memoryBank.clear()
        sightMemory.load(null)
        playstyle.reset()
        episodicMemory.clear()
        reflector.reset()
        socialAgent.reset()
        driveEngine.reset()
        lastObservedHealth = -1f
        lastIdleItemCount = -1
        lastCombatAlertAt = 0L
        lastRetreatNoteAt = 0L
        lastPeriodicReflectAt = System.currentTimeMillis()
        hasActivitySinceLastReflect = false
        deathWatcher.reset()
        modeRunner.reset()
        assists.reset()
        refill.reset()
        idleLook.reset()
        containerMemory.clear()
        toolGrants.clear()
        modelRouter.reset()
        relationships.clear()
        rpAgent.clearChat()
        navigation.forgetFailedTargets()
        pickups.reset()
        lastBlockerRef.set(null)
        lastBlockedReason = null
        lastSpoken = null
        worldPulse = null
        try {
            onMainThread { refreshWorldPulseOnMainThread() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("World pulse refresh skipped: {}", e.toString())
        }
        pendingVisionFrameRef.set(null)
        pendingBrainVisionFrameRef.set(null)
        lastGoalCheckAt = 0L
        LlmTranscripts.rewind()
        budget.reset("session")
        budget.reset("hour")
        storage.save()
        BrainEventBus.emit("reset")
        logger.info("Agent reset")
        return BrainEventBus.lastEventId to settled
    }

    suspend fun speak(message: String, target: String? = null, fromTask: Boolean = false, voice: Boolean? = null): Boolean =
        deliverLine(message, target, fromTask, voice)

    fun taskStatusDigest(): String {
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        sb.appendLine("Task running: ${isProcessing || actionManager.isBusy}")
        val current = currentDirective
        val ended = lastDirective
        sb.appendLine("Current objective: " + (current?.objective?.let { "$it (assigned ${(now - lastDirectiveAt) / 1000}s ago)" } ?: "(none)"))
        if (current != null) {
            sb.appendLine("Task model: ${taskModelLabelFor(current)}")
            toolGrants.describe(current)?.let { sb.appendLine(it) }
        }
        else ended?.let { sb.appendLine("Last objective: ${it.directive.objective} (${it.outcome} ${(now - it.endedAt) / 1000}s ago)") }
        val action = actionManager.currentAction
        if (action != null) {
            val ageS = actionManager.currentActionAgeMs.coerceAtLeast(0) / 1000
            val pathing = if (navigation.madeProgressWithin(5_000)) "making pathing progress" else "no pathing progress in the last 5s"
            sb.appendLine("Current action: $action (running ${ageS}s, $pathing)")
        } else {
            sb.appendLine("Current action: idle")
        }
        if (goalManager.lastProgressAtMs > 0) sb.appendLine("Last goal progress: ${(now - goalManager.lastProgressAtMs) / 1000}s ago")
        val recent = history.recentOutcomes(6)
        val warning = TaskEscalation.repeatedFailureWarning(recent)
        if (recent.isEmpty()) {
            sb.appendLine("No actions taken yet this task.")
        } else {
            sb.appendLine("Recent action results (oldest first):")
            recent.forEach { sb.appendLine("  - ${it.describe(160)}") }
            if (warning != null) sb.appendLine(warning)
        }
        TaskEscalation.escalationHintFor(
            current = current,
            lastEnded = ended,
            repeatedToolWarning = warning != null,
            lastBlockedReason = lastBlockedReason,
            router = modelRouter
        )?.let { sb.appendLine(it) }
        return sb.toString().trim()
    }

    override fun noteBlocker(text: String) = lastBlockerRef.set(text)

    override fun consumeLastBlocker(): String? = lastBlockerRef.getAndSet(null)

    override suspend fun routineTaskStatus(): String? {
        if (!decisions.enabled) return null
        val directive = currentDirective ?: return null
        val doing = actionManager.currentAction?.let { "(still running $it, ${actionManager.currentActionAgeMs.coerceAtLeast(0) / 1000}s)" }
        val recent = history.recentOutcomes(6).map { it.describe() }
        val status = decisions.taskStatus(directive.objective, doing ?: history.lastAssistantText().orEmpty().take(400),
            recent, inventoryText(), decisionFrame())
        return status?.takeIf { decisions.isConfident(it) }?.choice
    }

    override fun continueTask(note: String) = taskLoop.continueDirective(note)

    fun stashVisionFrame(image: ImageAttachment) = pendingVisionFrameRef.set(image)

    override fun drainPendingVisionFrame(): ImageAttachment? = pendingVisionFrameRef.getAndSet(null)

    override suspend fun decisionFrame(): ImageAttachment? {
        if (!decisions.settings.attachVision || !config.vision.enabled) return null
        val frame = vision.captureNow(maxAgeMs = 3_000) ?: return null
        vision.noteConsumed()
        return vision.toAttachment(frame)
    }

    override fun signalTaskComplete(summary: String?) {
        noteActivity()
        taskLoop.turnHandoff = "done"
        taskLoop.turnDirective?.let {
            modelRouter.recordOutcome(it.objective, it.modelId, succeeded = true)
            packs.fire("taskDone", mapOf("objective" to it.objective, "summary" to summary))
        }
        lastBlockedReason = null
        retireDirective(taskLoop.turnDirective, "done")
        summary?.let { s -> goalManager.getActiveGoal()?.let { g -> goalManager.updateProgress(g.id, "task done: $s") } }
    }

    override fun signalTaskBlocked(reason: String) {
        noteReflectionActivity()
        taskLoop.turnHandoff = "blocked"
        taskLoop.turnDirective?.let {
            modelRouter.recordOutcome(it.objective, it.modelId, succeeded = false)
            packs.fire("taskFailed", mapOf("objective" to it.objective, "reason" to reason))
        }
        lastBlockedReason = reason
        retireDirective(taskLoop.turnDirective, "blocked")
        lastBlockerRef.set("taskBlocked: $reason")
        gaps.onTaskBlocked(reason)
    }

    override fun scheduleGoalCheck() {
        if (!decisions.enabled || !decisions.settings.goalCheck) return
        val now = System.currentTimeMillis()
        if (now - lastGoalCheckAt < GOAL_CHECK_INTERVAL_MS) return
        lastGoalCheckAt = now
        scope.launch {
            val (active, candidates, evidence) = onMainThread {
                val goal = goalManager.getActiveGoal() ?: return@onMainThread null
                val checks = (goal.subGoals + goal).filter(goalManager::needsModelCheck)
                if (checks.isEmpty()) return@onMainThread null
                Triple(goal, checks, buildJsonObject {
                    put("stats", botState.getStatsText())
                    put("inventory", botState.getInventoryText())
                    put("equipment", botState.getEquipmentText())
                    putJsonArray("recent_action_results") {
                        history.recentOutcomes(8).forEach { add(it.describe()) }
                    }
                    putJsonArray("goal_progress_log") { goal.progressLog.takeLast(6).forEach { add(it) } }
                })
            } ?: return@launch
            val achieved = decisions.goalsAchieved(candidates.associate { it.id to it.description }, evidence, decisionFrame())
            var anyCompleted = false
            for (goal in candidates) {
                val p = achieved[goal.id]
                if (!decisions.isYes(p)) continue
                if (!onMainThread { goalManager.completeIfActive(active.id, goal.id) }) continue
                goalManager.updateProgress(goal.id, "verified complete by decision model (p=${p?.fixed(2)})")
                anyCompleted = true
                logger.info("Goal completed by decision model: ${goal.description}")
            }
            if (anyCompleted) onGoalCompleted()
        }
    }

    override fun buildSystemPrompt(directive: TaskDirective?) = prompter.buildSystemPrompt(directive)
    override fun buildDirectiveMessage(directive: TaskDirective) = prompter.buildDirectiveMessage(directive)
    override fun buildStateSnapshot() = prompter.buildStateSnapshot()
    override fun inventoryText() = botState.getInventoryText()
    override suspend fun autoVisionFrame(config: LlmConfig) = vision.attachmentForLlm(config)
    fun taskCanCaptureView(directive: TaskDirective?): Boolean =
        config.vision.enabled && config.vision.llmAttach != "off" && taskLlmConfigFor(directive).supportsVision
    fun coreSchemaTools(directive: TaskDirective?): Set<String> =
        CoreTools.workerTools(
            config = directive?.let(::taskLlmConfigFor),
            scriptAvailable = scriptEngine.available,
            includeCaptureView = taskCanCaptureView(directive)
        ).let { tools ->
            if (ToolRegistry.get(SurvivalAssistTool.name) !== SurvivalAssistTool) tools
            else CoreTools.survivalTools(tools + SurvivalAssistTool.name, directive, assists.paused(SurvivalAssists.Feature.BUILD))
        }
    override fun toolSchemas(directive: TaskDirective?) =
        if (directive == null) ToolRegistry.toSchemas(null) else CoreTools.schemas(coreSchemaTools(directive))
    override fun availableTools(directive: TaskDirective?): Set<String>? = null
    override fun findTool(name: String) = ToolRegistry.get(name)
    suspend fun runTool(tool: Tool, args: Map<String, Any?>): ToolResult {
        val rawResult = if (tool.isAction) actionManager.execute(tool, args) else tool.perform(this, args)
        val result = if (tool is SavedActionTool) recordSavedActionOutcome(tool, rawResult) else rawResult
        if (tool !== UseToolTool) {
            gaps.onTool(tool, args, result)
        }
        return result
    }

    fun recordSavedActionOutcome(tool: SavedActionTool, rawResult: ToolResult): ToolResult {
        if (rawResult.status == ToolStatus.CANCELLED) return rawResult
        val err = rawResult.text.take(200).takeIf { !rawResult.succeeded }
        val updated = savedActions.recordOutcome(tool.name, rawResult.succeeded, err)
            ?: packs.recordActionOutcome(tool.name, rawResult.succeeded, err)
        return SavedActionTool.decorateResult(rawResult, updated)
    }

    override suspend fun runTaskTool(tool: Tool, args: Map<String, Any?>): ToolResult = runTool(tool, args)

    fun requestTools(names: List<String>, reason: String): String {
        val d = taskLoop.turnDirective ?: currentDirective
            ?: return "Every tool is already available (no directive)."
        val current = coreSchemaTools(d) + d.allowedTools.orEmpty() + toolGrants.of(d)
        val result = toolGrants.request(d, names, reason, current) { ToolRegistry.get(it) != null }
        val normalized = names.map(ToolGrants::normalizeToolName).filter { it.isNotBlank() }.distinct()
        val resolved = normalized.mapNotNull { name ->
            val granted = name in d.allowedTools.orEmpty()
            val allowed = (name !in ToolGrants.BRAIN_ONLY || granted) && (name !in ToolGrants.BRAIN_OWNED || granted)
            if (allowed) ToolRegistry.get(name) else null
        }
        val full = if (resolved.isEmpty()) result else buildString {
            appendLine(result)
            appendLine("Tool signatures (invoke via useTool(name=..., args='{...}') or directly; core schemas stay frozen):")
            append(ToolRegistry.signatureLines(resolved))
        }.trim()
        BrainEventBus.emit("tools_requested", mapOf("names" to names.joinToString(), "reason" to reason, "result" to full))
        return full
    }

    override suspend fun sendChatRp(message: String, targetPlayer: String?, fromTask: Boolean): Boolean =
        deliverLine(message, targetPlayer, fromTask, null)

    private suspend fun deliverLine(
        message: String,
        targetPlayer: String?,
        fromTask: Boolean,
        aloud: Boolean?,
        skipRpRewrite: Boolean = false
    ): Boolean {
        val rewrite = !skipRpRewrite && ChatPolicy.shouldRewriteWithRp(config.behavior, fromTask, rpAgent.enabled)
        if (fromTask && rewrite && decisions.enabled && decisions.settings.social &&
            decisions.isNo(decisions.worthSaying(message, rpAgent.recentLines(6)))
        ) {
            BrainEventBus.emit("rp_suppressed", mapOf("intended" to message, "target" to (targetPlayer ?: "everyone"), "by" to "decision"))
            return false
        }
        val transformed = if (rewrite) {
            rpAgent.transform(message, targetPlayer) ?: return false
        } else {
            message.trim().takeIf { it.isNotEmpty() } ?: return false
        }
        rpAgent.recordChat(profile.name, transformed)
        val reply = when (aloud) {
            true -> VoiceService.Reply.VOICE
            false -> VoiceService.Reply.CHAT
            null -> voice.replyChannel(targetPlayer)
        }
        val spoken = reply.voice && voice.canSpeak && voice.say(transformed, VoiceOutput.Priority.NORMAL, voice.replyLine(targetPlayer), "agent") >= 0
        if (reply.chat || !spoken) sendChat(transformed)
        lastSpoken = Spoken(targetPlayer, message, transformed, System.currentTimeMillis())
        return true
    }

    suspend fun speakAloud(
        message: String,
        target: String?,
        priority: VoiceOutput.Priority,
        fromTask: Boolean = false
    ): String {
        val transformed = if (ChatPolicy.shouldRewriteWithRp(config.behavior, fromTask, rpAgent.enabled)) {
            rpAgent.transform(message, target) ?: return "Suppressed by the voice filter; nothing was said."
        } else {
            message.trim().takeIf { it.isNotEmpty() } ?: return "Suppressed by the voice filter; nothing was said."
        }
        rpAgent.recordChat(profile.name, transformed)
        lastSpoken = Spoken(target, message, transformed, System.currentTimeMillis())
        if (voice.canSpeak && voice.say(transformed, priority, voice.replyLine(target), "agent") >= 0) return "Saying aloud: $transformed"
        sendChat(transformed)
        return "Voice is unavailable (no voice chat or text-to-speech); sent as chat instead: $transformed"
    }

    suspend fun repeatOf(message: String, target: String?): Spoken? {
        val last = lastSpoken?.takeIf {
            (it.target == null || target == null || it.target.equals(target, ignoreCase = true)) &&
                System.currentTimeMillis() - it.at < ChatRepeats.WINDOW_MS
        } ?: return null
        if (ChatRepeats.similar(last.intended, message)) return last
        val judged = decisions.enabled && decisions.settings.social &&
            decisions.isNo(decisions.worthSaying(message, rpAgent.recentLines(6)))
        return last.takeIf { judged }
    }

    fun sendChat(message: String) {
        val cleaned = message.filter { it.code in 32..126 || (it.code in 160..254 && it.code != 167) }
            .let { if (it.length > 256) it.take(253) + "..." else it }
        if (cleaned.isNotBlank()) client.player?.connection?.sendChat(cleaned)
    }

    // unchanged returns the original so dashboard edits still apply
    fun withProfile(c: LlmConfig): LlmConfig =
        if (profile.modelOverride.isNullOrBlank() && profile.temperatureOverride == null) c
        else c.copy(model = profile.modelOverride?.takeIf { it.isNotBlank() } ?: c.model).also { copy ->
            profile.temperatureOverride?.let { copy.temperature = it }
        }

    @Volatile internal var disconnected = false
        private set

    fun shutdown() {
        disconnected = true
        planner.close()
        storage.save()
        preemptTask()
        packDev.stop()
        research.stop()
        packs.unload()
        deathWatcher.shutdown()
        brain.shutdown()
        vision.stop()
        voice.stop()
        training.shutdown()
        sessionLogger.close()
        chatQueue.close()
        scope.cancel()
        logger.info("Agent '${profile.name}' shut down")
    }

    companion object {
        internal fun createBudget(config: MindcraftConfig, gameDir: Path) = BudgetGuard(
            { config.llm.budget },
            store = BudgetDayFile(gameDir.resolve("mindcraft/budget.json")),
            onChange = ::onBudgetChange
        )

        private fun onBudgetChange(change: BudgetGuard.Change) {
            val logger = LoggerFactory.getLogger("MindcraftAgent")
            fun number(limit: String, v: Double) = if (limit == "tokensPerHour") v.toLong().toString() else v.toString()
            fun amount(limit: String, v: Double) = if (limit == "tokensPerHour") "${v.toLong()} tokens" else UsageFormat.cost(v, 4)
            when (change) {
                is BudgetGuard.Change.Warning -> {
                    logger.warn("LLM budget: {} of {} {} used", amount(change.limit, change.used), change.limit, amount(change.limit, change.max))
                    BrainEventBus.emit("budget_warning", mapOf("limit" to change.limit, "used" to number(change.limit, change.used), "max" to number(change.limit, change.max)))
                }
                is BudgetGuard.Change.Paused -> {
                    logger.warn("LLM budget {} reached ({}), pausing Brain and Task", change.limit, amount(change.limit, change.max))
                    BrainEventBus.emit("budget_paused", mapOf("limit" to change.limit, "used" to number(change.limit, change.used), "max" to number(change.limit, change.max)))
                    // Planning shares the budget. Keep limit notifications local to the log and dashboard.
                }
                BudgetGuard.Change.Resumed -> {
                    logger.info("LLM budget: calls resume")
                    BrainEventBus.emit("budget_resumed")
                }
            }
        }

        private const val GOAL_CHECK_INTERVAL_MS = 20_000L
        private const val PERIODIC_REFLECT_INTERVAL_MS = 12 * 60_000L
        private const val SOCIAL_FRONT_END_TIMEOUT_MS = 8_000L
        private val MOOD_NAMES = listOf("hostile", "rude", "neutral", "friendly", "warm")
        private const val VOICE_CLEAR_MIN = 0.5
        private val VOICE_BUS_EVENTS = mapOf("voiceStart" to "voice_start", "voiceEnd" to "voice_end", "voice" to "voice_transcript",
            "voiceDropped" to "voice_dropped",
            "speechStart" to "voice_speak", "speechDone" to "voice_speech_done")
        private val PACK_VOICE_EVENTS = setOf("voiceStart", "voiceEnd", "voice", "speechDone")
        private val LLM_SETTING_KEYS = setOf("brain", "task", "rp", "modelSelection", "brainModelSelection", "rpModelSelection")
        private const val COMBAT_ALERT_COOLDOWN_MS = 30_000L
    }
}
