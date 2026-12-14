package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.coroutines.launch
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.PackHealth
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.slf4j.LoggerFactory
import java.text.SimpleDateFormat
import java.util.Date
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus

class GapRecorder(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftGaps")
    private val recent = ArrayDeque<Pair<String, Long>>()
    private val screensSeen = HashSet<String>()
    @Volatile private var lastFixCheck = System.currentTimeMillis()
    @Volatile private var lastFileTime = 0L
    private var ticks = 0

    private val botName: String get() = agent.profile.name

    fun onTool(tool: Tool, args: Map<String, Any?>, result: ToolResult) {
        if (tool is PackTool && tool.packId.endsWith(ModPack.AUTO_SUFFIX)) tool.spec.file?.let { file ->
            val scriptFault = result.status == ToolStatus.FAILED && result.code in SCRIPT_CODES
            agent.scope.launch {
                runCatching { PackHealth.record(tool.packId.removeSuffix(ModPack.AUTO_SUFFIX), file, result.text.takeIf { scriptFault }, botName) }.onFailure { logger.warn("pack health record failed: {}", it.toString()) }
                    .onSuccess { rb ->
                        if (rb != null) {
                            logger.warn("Rolled back {}'s {} to v{} after repeated script errors", rb.mod, rb.file, rb.version)
                            agent.packs.reload()
                        }
                    }
                    .onFailure { logger.debug("health recording failed: {}", it.toString()) }
            }
        }
        if (result.status != ToolStatus.FAILED && result.status != ToolStatus.BLOCKED) return
        if (result.code in IGNORED_CODES) return
        val evidence = "${tool.name}(${args.entries.joinToString { "${it.key}=${it.value}" }.take(200)}) -> ${result.text.take(350)}"
        runCatching {
            if (tool is PackTool && result.code in SCRIPT_CODES) {
                record(tool.packId.removeSuffix(ModPack.AUTO_SUFFIX), "scriptError", "tool ${tool.name}", evidence)
                return
            }
            val item = (args["item"] ?: args["block"])?.toString()?.let(ItemNames::resolve)
            item?.let { RecipeIndex.data().unhandled[it] }?.forEach { type ->
                val ns = type.substringBefore(':', "")
                if (ns.isNotEmpty() && ns != "minecraft") record(ns, "recipeType", "recipe type $type", evidence)
            }
            val ids = modIds(args.values.mapNotNull { it?.toString() } + result.text.take(400)) + listOfNotNull(item?.toString()?.takeIf { isMod(it) })
            ids.distinct().take(2).forEach { id -> record(id.substringBefore(':'), "toolFailed", "${tool.name} $id", evidence) }
        }.onFailure { logger.debug("gap recording failed: {}", it.toString()) }
    }

    fun report(mod: String, kind: String, what: String): Gap = record(mod, kind, what, what)

    fun shadowed(mod: String, entry: String) {
        record(mod, "shadowed", entry, entry)
    }

    fun onTaskBlocked(reason: String) {
        val now = System.currentTimeMillis()
        val ids = synchronized(recent) { recent.filter { now - it.second < RECENT_MS }.map { it.first }.toSet() }
        if (ids.isEmpty()) return
        runCatching { Gaps.blocked(ids, now) }
            .onFailure { logger.debug("gap blocked recording failed: {}", it.toString()) }
        logger.info("Task given up on ({}); counted against gap(s) {}", reason.take(80), ids)
    }

    fun tick() {
        if (++ticks % 20 != 0) return
        runCatching { checkScreen() }.onFailure { logger.debug("screen check failed: {}", it.toString()) }
        if (ticks % 200 == 0) agent.scope.launch {
            runCatching { checkFixed() }.onFailure { logger.debug("fix check failed: {}", it.toString()) }
            runCatching { whisperOwner() }.onFailure { logger.warn("owner whisper failed: {}", it.toString()) }
        }
    }

    private fun whisperOwner() {
        val cfg = agent.config.packDev
        val owner = cfg.owner.trim()
        if (!cfg.whisper || owner.isEmpty() || System.currentTimeMillis() - lastWhisper < WHISPER_GAP_MS) return
        val connection = agent.client.player?.connection ?: return
        if (connection.getPlayerInfo(owner) == null) return
        val item = Inbox.open().firstOrNull { it.blocking && !it.whispered } ?: return
        Inbox.update(item.id) { it.copy(whispered = true) } ?: return
        lastWhisper = System.currentTimeMillis()
        val text = "[pack dev] ${item.title.take(160)}; see the dashboard's Pack inbox"
        agent.client.execute { connection.sendCommand("msg $owner $text") }
    }

    private fun checkScreen() {
        val menu = agent.client.player?.containerMenu ?: return
        val type = runCatching { menu.type }.getOrNull() ?: return
        val id = BuiltInRegistries.MENU.getKey(type) ?: return
        if (id.namespace == "minecraft" || !screensSeen.add(id.toString())) return
        val menuClass = menu.javaClass.name
        agent.scope.launch {
            runCatching {
                val index = ModCode.index(id.namespace) ?: return@launch
                val holder = ModLinks.menus(index).firstOrNull { it.name == menuClass } ?: return@launch
                if (holder.syncsData) record(id.namespace, "screen", "screen $id ($menuClass)",
                    "menu $menuClass syncs values the slots do not show; getters: ${holder.getters.take(8).joinToString()}")
            }.onFailure { logger.debug("screen inspection failed: {}", it.toString()) }
        }
    }

    fun reconcileOfflineFixes() {
        val paused = agent.goalManager.getAllGoals().any { g ->
            g.status == GoalStatus.PAUSED ||
                g.subGoals.any { it.status == GoalStatus.PAUSED }
        }
        if (!paused) return
        val resumedEvents = reconcileOfflineFixes(agent.goalManager, Gaps.all())
        if (resumedEvents.isNotEmpty()) {
            agent.selfPrompter.resetBackoff()
            for (msg in resumedEvents) {
                agent.onSystemEvent("PACK DEV", msg)
            }
        }
    }

    private fun checkFixed() {
        val modified = Gaps.lastModified()
        if (modified == lastFileTime) return
        lastFileTime = modified
        val since = lastFixCheck
        lastFixCheck = System.currentTimeMillis()
        val fmt = SimpleDateFormat("HH:mm")
        for (g in Gaps.all()) {
            val at = g.fixedAt ?: continue
            if (g.status != Gap.FIXED || at <= since) continue
            val isMyGap = botName in g.bots
            val resumed = unparkGoalsForGap(agent.goalManager, g.id, g.mod)
            if (!isMyGap && resumed.isEmpty()) continue
            if (resumed.isNotEmpty()) agent.selfPrompter.resetBackoff()
            val hit = g.evidence.lastOrNull { it.bot == botName }?.time?.let { " (you hit it at ${fmt.format(Date(it))})" }.orEmpty()
            val message = formatFixedEvent(g.mod, g.subject, g.fixedIn, hit, g.notes.lastOrNull(), resumed)
            agent.onSystemEvent("PACK DEV", message)
        }
    }

    private fun record(mod: String, kind: String, subject: String, evidence: String): Gap {
        val g = Gaps.record(mod, kind, subject, botName, evidence)
        synchronized(recent) {
            recent.addLast(g.id to System.currentTimeMillis())
            while (recent.size > 50) recent.removeFirst()
        }
        if (g.count == 1) logger.info("New gap {} [{}] {}: {}", g.id, kind, mod, subject)
        return g
    }

    private fun isMod(id: String): Boolean {
        val ns = id.substringBefore(':', "")
        return ns.isNotEmpty() && ns != "minecraft" && ns != "c" && Platform.INSTANCE.isModLoaded(ns)
    }

    private fun modIds(texts: List<String>): List<String> =
        texts.flatMap { t -> ID.findAll(t).map { it.value }.toList() }.filter(::isMod)

    companion object {
        private const val WHISPER_GAP_MS = 10 * 60 * 1000L
        @Volatile private var lastWhisper = 0L
        private const val RECENT_MS = 10 * 60 * 1000L
        private val ID = Regex("""\b[a-z0-9_.-]+:[a-z0-9_/.-]+\b""")
        private val IGNORED_CODES = setOf(ToolCodes.UNKNOWN_TOOL, ToolCodes.NOT_GRANTED, ToolCodes.BAD_ARGS, ToolCodes.INTERRUPTED, ToolCodes.CANCELLED)
        private val SCRIPT_CODES = setOf(ToolCodes.ERROR, ToolCodes.ACTION_TIMEOUT)

        internal fun unparkGoalsForGap(goals: GoalManager, gapId: String, mod: String): List<Goal> {
            val note = "unblocked by pack fix for $mod (gap $gapId)"
            val resumed = LinkedHashMap<String, Goal>()
            // pass prefixed tokens so cross-prefix ones (question:<id>) don't match by accident
            for (token in listOf("gap:$gapId", "mod:$mod")) {
                for (goal in goals.resumeWaitingOn(token, note)) {
                    resumed.putIfAbsent(goal.id, goal)
                }
            }
            return resumed.values.toList()
        }

        internal fun reconcileOfflineFixes(goals: GoalManager, allGaps: List<Gap>): List<String> {
            val fixed = allGaps.filter { it.status == Gap.FIXED && it.fixedAt != null }
                .sortedBy { it.fixedAt }
            if (fixed.isEmpty()) return emptyList()
            val events = mutableListOf<String>()
            for (g in fixed) {
                val fixedAt = g.fixedAt ?: continue
                // mod-level waits need fixedAt >= createdAt so old fixes don't unpark newer goals
                val hasWaitingGap = goals.getAllGoals().any { root ->
                    matchesOfflineGap(root, g.id, g.mod, fixedAt)
                }
                if (!hasWaitingGap) continue
                val note = "unblocked by pack fix for ${g.mod} (gap ${g.id}, fixed while offline)"
                val resumed = LinkedHashMap<String, Goal>()
                for (goal in goals.resumeWaitingOn("gap:${g.id}", note)) resumed.putIfAbsent(goal.id, goal)
                if (goals.getAllGoals().any { matchesOfflineMod(it, g.mod, fixedAt) }) {
                    for (goal in goals.resumeWaitingOn("mod:${g.mod}", note)) resumed.putIfAbsent(goal.id, goal)
                }
                if (resumed.isNotEmpty()) {
                    events += formatFixedEvent(g.mod, g.subject, g.fixedIn, " (fixed while offline)", g.notes.lastOrNull(), resumed.values.toList())
                }
            }
            return events
        }

        private fun matchesOfflineGap(goal: Goal, gapId: String, mod: String, fixedAt: Long): Boolean {
            val self = goal.status == GoalStatus.PAUSED && (
                GoalManager.matchesWaitingToken(goal.waitingOn, "gap:$gapId") ||
                    (fixedAt >= goal.createdAt && GoalManager.matchesWaitingToken(goal.waitingOn, "mod:$mod"))
                )
            return self || goal.subGoals.any { matchesOfflineGap(it, gapId, mod, fixedAt) }
        }

        private fun matchesOfflineMod(goal: Goal, mod: String, fixedAt: Long): Boolean {
            val self = goal.status == GoalStatus.PAUSED &&
                fixedAt >= goal.createdAt &&
                GoalManager.matchesWaitingToken(goal.waitingOn, "mod:$mod")
            return self || goal.subGoals.any { matchesOfflineMod(it, mod, fixedAt) }
        }

        internal fun formatFixedEvent(
            mod: String,
            subject: String,
            fixedIn: Int?,
            hitNote: String,
            lastNote: String?,
            resumed: List<Goal>
        ): String {
            val base = "$mod: fixed \"$subject\" in the bot layer v$fixedIn$hitNote. ${lastNote.orEmpty()}".trim()
            if (resumed.isEmpty()) return base
            val list = resumed.joinToString("; ") { "[${it.id}] ${it.description}" }
            return "$base Resumed paused goal(s): $list"
        }
    }
}
