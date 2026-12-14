package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.config.PackDevConfig
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModData
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.Coverage
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.CoverageEntry
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.CoverageList
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.CoverageTool
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DEEP
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DeepLayout
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DeepRun
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.DeepState
import org.mindcraftce.mindcraftUnleashed.client.knowledge.deep.ExperimentTools
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.DESIGN
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchDigest
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchStatus
import org.mindcraftce.mindcraftUnleashed.client.llm.LlmProvider
import org.mindcraftce.mindcraftUnleashed.client.llm.acp.AcpClient
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.scripting.readAuto
import org.mindcraftce.mindcraftUnleashed.client.scripting.writeAuto
import org.mindcraftce.mindcraftUnleashed.client.skills.Machines
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.HttpRequestTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.WebSearchTool
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.packs.PackApproval
import org.mindcraftce.mindcraftUnleashed.core.packs.PackManifest
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParser
import org.mindcraftce.mindcraftUnleashed.core.tools.parseToolArgs
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.isDirectory

// background loop: claims mod gaps, edits a staged bot layer with an llm and promotes what passes
class PackDevLane(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftPackDev")
    @Volatile private var job: Job? = null
    @Volatile var status: String = "off"
        private set
    @Volatile var currentGap: String? = null
        private set

    private val botName get() = agent.profile.name
    private val cfg: PackDevConfig get() = agent.config.packDev
    @Volatile private var wake = false

    fun canWork(): Boolean = cfg.host != "off" && PackDevBudget.remaining(cfg.dailyUsd) > 0.0

    fun nudge() {
        wake = true
    }

    fun designPending(): Gap? = Gaps.all().firstOrNull {
        it.kind == DESIGN &&
            it.status in setOf(Gap.OPEN, Gap.WORKING) &&
            Platform.INSTANCE.isModLoaded(it.mod)
    }

    fun deepPending(): Gap? = Gaps.all().firstOrNull {
        it.kind == DEEP &&
            it.status in setOf(Gap.OPEN, Gap.WORKING) &&
            Platform.INSTANCE.isModLoaded(it.mod)
    }

    fun start() {
        if (job?.isActive == true) return
        // release claims this bot left before a restart
        runCatching {
            Gaps.all().filter { it.status == Gap.WORKING && it.claimedBy == botName }.forEach { g ->
                Gaps.update(g.id) { if (it.status == Gap.WORKING && it.claimedBy == botName) it.copy(status = Gap.OPEN, claimedBy = null) else it }
            }
        }.onFailure { logger.warn("Pack developer: could not release claims on start: {}", it.toString()) }
        job = agent.scope.launch {
            delay(START_DELAY_MS)
            while (isActive) {
                val worked = try {
                    step()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Pack developer step failed: {}", e.toString())
                    false
                }
                val until = System.currentTimeMillis() + if (worked) 5_000 else IDLE_DELAY_MS
                while (isActive && !wake && System.currentTimeMillis() < until) delay(500)
                wake = false
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        status = "off"
    }

    private suspend fun step(): Boolean {
        if (cfg.host == "off") {
            status = "off"
            return false
        }
        if (agent.client.level == null) {
            status = "waiting for a world"
            return false
        }
        if (agent.research.enabled) {
            if (!agent.research.inWorld()) {
                status = "waiting for the research world"
                return false
            }
        } else {
            val activeResearch = ResearchStatus.active()
            if (activeResearch != null) {
                status = "the research bot ${activeResearch.bot} works the gaps"
                return false
            }
        }
        releaseStaleClaims()
        // blind starter packs only when no research bot does design passes
        if (cfg.bootstrap && !agent.research.enabled) queueBootstraps()
        queueUpdates()
        if (PackDevBudget.remaining(cfg.dailyUsd) <= 0.0) {
            status = "today's budget is spent"
            return false
        }
        val gap = claimNext()
        if (gap == null) {
            status = "idle"
            return false
        }
        work(gap)
        return true
    }

    private fun releaseStaleClaims() {
        val now = System.currentTimeMillis()
        val stale = (cfg.perGapMinutes * 2L + 10) * 60_000
        Gaps.all().filter { it.status == Gap.WORKING && (it.claimedAt ?: 0) < now - stale }.forEach { g ->
            Gaps.update(g.id) { if (it.status == Gap.WORKING) it.copy(status = Gap.OPEN, claimedBy = null, notes = it.notes + "claim by ${it.claimedBy} expired") else it }
        }
    }

    private fun queueBootstraps() {
        val content = (BuiltInRegistries.ITEM.keySet().map { it.namespace } + BuiltInRegistries.BLOCK.keySet().map { it.namespace }).toSet()
        for (m in Platform.INSTANCE.loadedMods()) {
            if (m.id == "minecraft" || m.id !in content) continue
            if (agent.packs.root.resolve(m.id).isDirectory() || PackLayers.version(m.id) > 0) continue
            val subject = "starter pack for ${m.id} ${m.version}"
            if (Gaps.get(Gaps.idFor(m.id, "bootstrap", subject)) == null)
                Gaps.record(m.id, "bootstrap", subject, botName, "${m.name} ${m.version} has no pack yet")
        }
    }

    private fun queueUpdates() {
        if (!PackLayers.root().isDirectory()) return
        for (m in Platform.INSTANCE.loadedMods()) {
            val made = PackLayers.modVersion(m.id) ?: continue
            if (made == m.version) continue
            val subject = "update $made -> ${m.version}"
            if (Gaps.get(Gaps.idFor(m.id, "updated", subject)) != null) continue
            Gaps.record(m.id, "updated", subject, botName, UpdateCheck.affected(m.id, made).ifEmpty { "no stored signatures of $made to compare" })
        }
    }

    private fun claimNext(): Gap? {
        val now = System.currentTimeMillis()
        // design passes first so the research bot isn't stuck waiting on them
        for (g in Gaps.ranked(now).sortedByDescending { it.kind == DESIGN }) {
            if (!Platform.INSTANCE.isModLoaded(g.mod)) continue
            if (g.kind == DEEP && !agent.research.enabled) continue
            val claimed = Gaps.update(g.id) { if (it.status == Gap.OPEN) it.copy(status = Gap.WORKING, claimedBy = botName, claimedAt = now) else it }
            if (claimed?.status == Gap.WORKING && claimed.claimedBy == botName && claimed.claimedAt == now) return claimed
        }
        return null
    }

    private suspend fun work(gap: Gap) {
        if (gap.kind == DEEP) return workDeep(gap)
        val mod = gap.mod
        val modVersion = Platform.INSTANCE.loadedMods().firstOrNull { it.id == mod }?.version ?: "?"
        val capUsd = if (gap.kind == "bootstrap" || gap.kind == DESIGN) cfg.bootstrapUsd else cfg.perGapUsd
        currentGap = gap.id
        status = "working on ${gap.mod}: ${gap.subject}"
        logger.info("Pack developer: gap {} [{}] {} {}", gap.id, gap.kind, mod, gap.subject)
        val stage = PackLayers.stage(mod)
        val coverage = CoverageTool(mod, modVersion, stage)
        val extra = if (gap.kind == DESIGN) listOf(coverage) else emptyList()
        val run = runSession(gap, stage, capUsd, cfg.perGapMinutes * 60_000L, extra, null) { acp -> brief(gap, modVersion, stage, acp, capUsd) }
        runCatching { conclude(gap, run.session, stage, modVersion, run.stopped) }.onFailure { logger.warn("Pack developer: could not conclude gap {}: {}", gap.id, it.toString()) }
        runCatching { coverage.apply(run.session.outcome == DevSession.Outcome.PROMOTE) }
            .onFailure { logger.warn("Pack developer: could not apply coverage marks for {}: {}", gap.id, it.toString()) }
        Gaps.update(gap.id) { it.copy(spentUsd = it.spentUsd + run.cost, spentMs = it.spentMs + run.elapsedMs, claimedBy = null) }
        PackDevBudget.add(run.cost, run.elapsedMs)
        PackLayers.discardStaging(stage)
        currentGap = null
        status = "idle"
    }

    private class SessionRun(val session: DevSession, val cost: Double, val stopped: String?, val elapsedMs: Long)

    private suspend fun runSession(
        gap: Gap,
        stage: Path,
        capUsd: Double,
        capMs: Long,
        extraTools: List<Tool>,
        model: String?,
        shouldStop: () -> Boolean = { false },
        onCost: ((Double) -> Unit)? = null,
        onTool: ((String, Map<String, Any?>, String) -> Unit)? = null,
        brief: (Boolean) -> String,
    ): SessionRun {
        val mod = gap.mod
        val modVersion = Platform.INSTANCE.loadedMods().firstOrNull { it.id == mod }?.version ?: "?"
        val started = System.currentTimeMillis()
        val base = (cfg.llm ?: agent.config.llm).let { b -> model?.takeIf { it.isNotBlank() }?.let { b.copy(model = it) } ?: b }
        val acp = LlmProviders.kindOf(base.provider) == LlmProviders.Kind.ACP
        val client: LlmClient = if (acp) {
            AcpClient(base.copy(acpFilePolicy = "jail", acpExposeTools = false), cwdOverride = stage, lane = "packdev-${gap.id}",
                jailReadRoots = listOf(Library.cache(mod, modVersion)))
        } else LlmProvider.create(base)
        val native = !acp && base.nativeToolCalls
        val session = DevSession(mod, gap, stage) { stagingCheck(mod, stage) }
        var cost = 0.0
        var stopped: String? = null
        try {
            val laneTools = session.tools + webTools() + extraTools
            val tools = laneTools.associateBy { it.name }
            val messages = mutableListOf(
                ChatMessage("system", agent.promptFiles.load("pack-dev") + if (native) "" else "\n\n" + inlineToolDocs(laneTools)),
                ChatMessage("user", brief(acp)),
            )
            var turns = 0
            var idle = 0
            var errors = 0
            while (session.outcome == null) {
                val elapsed = System.currentTimeMillis() - started
                stopped = when {
                    shouldStop() -> "stopped by the owner"
                    cost >= capUsd -> "spent its budget (\$${cost.fixed(2)} of \$${capUsd.fixed(2)})"
                    elapsed >= capMs -> "ran out of time (${capMs / 60_000} min)"
                    turns >= MAX_TURNS -> "used its $MAX_TURNS turns"
                    // with onCost the spend is already in today's total
                    PackDevBudget.today().usd + (if (onCost == null) cost else 0.0) >= cfg.dailyUsd -> "reached today's budget"
                    else -> null
                }
                if (stopped != null) break
                compact(messages)
                val response = client.chatCompletion(messages, tools = if (native) ToolRegistry.schemasFor(laneTools) else null)
                turns++
                val turnCost = response.usage?.priced(base.pricing)?.costUsd ?: 0.0
                cost += turnCost
                if (turnCost > 0) onCost?.invoke(turnCost)
                if (response.isError) {
                    if (++errors >= 3) {
                        stopped = "its model failed: ${response.content?.take(200)}"
                        break
                    }
                    delay(5_000)
                    continue
                }
                val calls: List<Triple<String?, String, Map<String, Any?>>> = if (native) {
                    response.toolCalls.orEmpty().map { Triple(it.id, it.function.name, parseToolArgs(it.function.arguments)) }
                } else ToolParser.parse(response.content.orEmpty()) { tools[it] }.map { Triple(null, it.name, it.args) }
                messages += if (native) ChatMessage("assistant", response.content, toolCalls = response.toolCalls) else ChatMessage("assistant", response.content.orEmpty())
                if (calls.isEmpty()) {
                    if (++idle >= 3) {
                        stopped = "stopped calling tools"
                        break
                    }
                    messages += ChatMessage("user", "Use the tools. When you are done, call finish(result=promote|park|wontfix, summary=...).")
                    continue
                }
                idle = 0
                val results = StringBuilder()
                for ((id, name, args) in calls) {
                    val tool = tools[name]
                    val text = if (tool == null) "Unknown tool '$name'. Tools: ${tools.keys.joinToString()}" else try {
                        tool.execute(agent, args)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "Error: ${e.message}"
                    }
                    onTool?.invoke(name, args, text)
                    if (native) messages += ChatMessage("tool", text, toolCallId = id ?: "call_$turns", name = name)
                    else results.append("RESULT of $name:\n").append(text).append("\n\n")
                    if (session.outcome != null) break
                }
                if (!native) messages += ChatMessage("user", results.toString().trimEnd())
            }
        } finally {
            (client as? AcpClient)?.let { runCatching { it.release() } }
        }
        return SessionRun(session, cost, stopped, System.currentTimeMillis() - started)
    }

    private suspend fun workDeep(gap: Gap) {
        val mod = gap.mod
        val version = Platform.INSTANCE.loadedMods().firstOrNull { it.id == mod }?.version ?: return park(gap, "$mod is not loaded")
        val deep = agent.config.research.deep
        currentGap = gap.id
        val begun = DeepRun.modify(mod, version) { s ->
            s.copy(phase = DeepState.WORKING, startedAt = s.startedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                budgetUsd = s.budgetUsd.takeIf { it > 0 } ?: deep.budgetUsd)
        }
        DeepRun.log(mod, version, if (begun.rounds == 0) "deep research started, budget \$${begun.budgetUsd.fixed(2)}" else "resumed after round ${begun.rounds}")
        logger.info("Pack developer: deep research of {} {} (round {}, \${} of \${} spent)", mod, version, begun.rounds + 1, begun.spentUsd.fixed(2), begun.budgetUsd.fixed(2))
        var lastGroup: String? = null
        var lastPending = -1
        var stuck = 0
        val end: Pair<String, String>
        while (true) {
            val st = DeepRun.read(mod, version)
            val list = Coverage.refresh(mod, deep.crossMod)
            val group = list?.let { DeepRun.nextGroup(it) }
            val left = st.budgetUsd - st.spentUsd
            val finished = when {
                st.stop -> DeepState.STOPPED to "stopped by the owner"
                list == null || list.entries.isEmpty() -> DeepState.FAILED to "no coverage list (research the mod first)"
                group == null -> DeepState.DONE to "every entry is covered or explained"
                left <= 0.005 -> DeepState.BUDGET to "spent its budget of \$${st.budgetUsd.fixed(2)}"
                else -> null
            }
            if (finished != null) {
                end = finished
                break
            }
            if (PackDevBudget.remaining(cfg.dailyUsd) <= 0.0) {
                // daily budget gone, leave the gap open for tomorrow
                DeepRun.log(mod, version, "paused: today's budget is spent")
                Gaps.update(gap.id) { it.copy(status = Gap.OPEN, claimedBy = null) }
                currentGap = null
                status = "today's budget is spent"
                return
            }
            group!!
            val pending = list.count(CoverageEntry.PENDING)
            stuck = if (group.label == lastGroup && pending >= lastPending) stuck + 1 else 0
            if (stuck >= deep.stuckRounds) {
                group.entries.forEach { Coverage.mark(mod, version, it.id, CoverageEntry.PARKED, "no progress in ${deep.stuckRounds} rounds") }
                DeepRun.log(mod, version, "parked ${group.label}: no progress in ${deep.stuckRounds} rounds")
                lastGroup = null
                stuck = 0
                continue
            }
            lastGroup = group.label
            lastPending = pending
            val round = st.rounds + 1
            val cap = minOf(deep.roundUsd, left)
            DeepRun.modify(mod, version) { it.copy(current = group.label) }
            DeepRun.log(mod, version, "round $round: ${group.label}, ${group.entries.size} entries, up to \$${cap.fixed(2)}")
            Gaps.update(gap.id) { it.copy(claimedAt = System.currentTimeMillis()) }
            status = "deep research of $mod: round $round, ${group.label}"
            val stage = PackLayers.stage(mod)
            val tool = CoverageTool(mod, version, stage)
            val hands = ExperimentTools(mod, stage) { PackTrust.readAuto()[mod]?.javaAccess.orEmpty() }
            deepMod = mod
            // record spend as it goes so interrupted rounds still count
            val run = runSession(
                gap, stage, cap, deep.roundMinutes * 60_000L, listOf(tool) + hands.tools, deep.model,
                shouldStop = { DeepRun.read(mod, version).stop },
                onCost = { c ->
                    DeepRun.modify(mod, version) { it.copy(spentUsd = it.spentUsd + c) }
                    PackDevBudget.add(c, 0)
                },
                onTool = { name, args, result ->
                    val what = listOf("action", "path", "name", "member", "selector", "state", "query", "x", "y", "z").mapNotNull { k -> args[k]?.let { "$k=${it.toString().take(60)}" } }
                    val shown = if (name == "experiment" || name == "inspect" || name == "packTest") " -> " + result.lineSequence().take(3).joinToString(" / ").take(220) else ""
                    DeepRun.log(mod, version, "  $name(${what.joinToString()})$shown")
                },
            ) { acp -> brief(gap, version, stage, acp, cap, deepTask(mod, version, round, group, list, left)) }
            val summary = run.session.summary.ifBlank { run.stopped ?: "" }
            val promotedVersion = if (run.session.outcome == DevSession.Outcome.PROMOTE) {
                PackLayers.promote(mod, stage, summary.ifBlank { "deep research round $round" }, gap.id, DeepLayout.BY, version)?.also { v ->
                    logger.info("Pack developer: deep round {} of {} promoted v{}", round, mod, v)
                    agent.packs.reload()
                }
            } else null
            val promoted = promotedVersion != null
            val marked = runCatching { tool.apply(promoted) }.getOrDefault(0)
            if (promoted) approveOwn(mod, PackLayers.live(mod))
            PackDevBudget.add(0.0, run.elapsedMs)
            Gaps.update(gap.id) { it.copy(spentUsd = it.spentUsd + run.cost, spentMs = it.spentMs + run.elapsedMs) }
            DeepRun.modify(mod, version) { it.copy(rounds = round, current = null) }
            DeepRun.log(mod, version, "round $round ${if (promoted) "promoted" else run.session.outcome?.name?.lowercase() ?: "ended"}" +
                " (\$${run.cost.fixed(3)}, $marked coverage mark(s)): ${summary.take(240)}")
            PackLayers.discardStaging(stage)
        }
        deepMod = null
        val (phase, reason) = end
        if (phase == DeepState.BUDGET) Coverage.read(mod, version).entries.filter { it.state == CoverageEntry.PENDING }
            .forEach { Coverage.mark(mod, version, it.id, CoverageEntry.PARKED, "the deep research's budget ran out") }
        val final = Coverage.refresh(mod, deep.crossMod) ?: Coverage.read(mod, version)
        val counts = CoverageEntry.STATES.joinToString { "${final.count(it)} $it" }
        val done = DeepRun.modify(mod, version) { it.copy(phase = phase, finishedAt = System.currentTimeMillis(), reason = reason, current = null, stop = false) }
        DeepRun.log(mod, version, "finished: $reason ($counts; \$${done.spentUsd.fixed(2)} in ${done.rounds} rounds)")
        Gaps.update(gap.id) {
            val note = "deep research $phase: $reason ($counts)"
            if (phase == DeepState.DONE) it.copy(status = Gap.FIXED, fixedAt = System.currentTimeMillis(), claimedBy = null, notes = it.notes + note)
            else it.copy(status = Gap.PARKED, claimedBy = null, notes = it.notes + note)
        }
        Inbox.post("deep", mod, gap.id, "Deep research of $mod: $phase", "$reason. Coverage: $counts. Spent \$${done.spentUsd.fixed(2)} in ${done.rounds} rounds.", gap = gap.id)
        logger.info("Pack developer: deep research of {} {}: {}", mod, phase, reason)
        currentGap = null
        status = "idle"
    }

    private fun deepTask(mod: String, version: String, round: Int, group: DeepRun.Group, list: CoverageList, leftUsd: Double): String {
        val cards = SkillStore.cards(mod, version).associateBy { it.id }
        val keys = listOf("observed.screen", "observed.menuClass", "observed.blockEntity", "observed.use", "observed.useOn", "class", "actions", "blockActions", "madeBy")
        return buildString {
            append("Deep research of $mod $version, round $round (\$${leftUsd.fixed(2)} of its budget left). Make the bots able to use ")
            append("this part of the mod, with GENERAL tools: one per machine kind, system, goal or inspection, taking the block, ")
            append("item or recipe as an argument. Never one tool per block; one tool may cover a whole group.\n\n")
            append("This round: ${group.label}.\n")
            group.entries.forEach { e ->
                append("- ${e.id}: ${e.why.take(200)}\n")
                cards[e.id.substringAfter(':')]?.facts?.filterKeys { it in keys }?.forEach { (k, v) -> append("    $k: ${v.take(400)}\n") }
            }
            if (group.entries.any { it.kind == "cross" }) {
                append("\nThese are meeting points with mods that are already deep-researched (their packs and knowledge are loaded: ")
                append("knowledge and tools of the other mod are there to use). For each: build the smallest setup with both mods' ")
                append("blocks in an experiment (a machine of one beside storage, transport or a power source of the other), see what ")
                append("passes and from which side, and write it down in the cross page. A tool is needed only where the bot must do ")
                append("something special; else mark it not needed and say which generic tool does it.\n")
            }
            append("\nFind out before you write: experiment(setup, script) tries anything in the research world and says what ")
            append("changed (give yourself items and blocks with setup commands; power, networks and multi-block setups too), and ")
            append("inspect(x, y, z) shows a block entity's fields. tools.useItem({item, keepOpen}) uses an item in the air (a ")
            append("portable terminal, a wand) and says which screen it opened; menu.slots() and host.menu() then read that screen. ")
            append("pack.json javaAccess for $mod's own packages is approved without asking, so host.* may read its menus and block ")
            append("entities (reads; act through the menu and the player's own clicks). Every tool's test must exercise the tool ")
            append("itself (tools.<name>({...}) works for the draft's own tools in tests and experiments) on a real setup and check ")
            append("the outcome, not only that a block was placed. A test fails by returning false or {status: \"failed\", text}; a ")
            append("returned string counts as a pass.\n")
            append("\nFor every entry: cover it (a tool, machine file or parser in the draft, with a test that passes: then ")
            append("coverage(action=mark, selector=..., state=covered, by=<file>)), or mark it not needed with the reason (a generic ")
            append("tool already does it: place, container, craft, interact; it is decoration), or parked with what is missing. ")
            append("A system entry is done when its page explains it (from its code: read the class with modSource class/decompile) ")
            append("and its tools pass. Do not repeat what the bot layer already has (packFiles list). Finish with result=promote when ")
            append("packTest passes, even if the group is only partly covered; park when nothing works.\n\n")
            append(DeepLayout.brief(DeepLayout.protectedFiles(PackLayers.changelog(mod)))).append('\n')
            append(list.summary(1_500)).append('\n')
            ModMap.stored(mod, version)?.let { append(it.describe(3_000)).append('\n') }
        }
    }

    private fun conclude(gap: Gap, session: DevSession, stage: Path, modVersion: String, stopped: String?) {
        val mod = gap.mod
        val summary = session.summary.ifBlank { stopped ?: "" }
        when (session.outcome) {
            DevSession.Outcome.PROMOTE -> {
                val version = PackLayers.promote(mod, stage, summary.ifBlank { "fix for ${gap.subject}" }, gap.id, "packdev", modVersion)
                if (version == null) {
                    park(gap, "nothing changed")
                    return
                }
                val wanted = PackManifest.read(PackLayers.live(mod)).getOrNull()?.javaAccess.orEmpty().filter { PackTrust.invalidReason(it) == null }
                val waiting = wanted - PackTrust.readAuto()[mod]?.javaAccess.orEmpty().toSet()
                val now = System.currentTimeMillis()
                Gaps.update(gap.id) {
                    if (waiting.isEmpty()) it.copy(status = Gap.FIXED, fixedIn = version, fixedAt = now, notes = it.notes + summary)
                    else it.copy(status = Gap.PARKED, fixedIn = version, notes = it.notes + summary + "$AWAITING ${waiting.joinToString()}")
                }
                val changes = PackLayers.historyDiff(mod, version - 1)?.lines()?.filter { it.startsWith("+++ ") }?.joinToString { it.removePrefix("+++ b/") }.orEmpty()
                if (!staged()) Inbox.post("unverified", mod, "v$version", "$mod's bot layer v$version is live without an in-world test",
                    "$summary\nFiles: $changes\nIt rolls back on its own if its tools keep failing.", gap = gap.id, version = version)
                logger.info("Pack developer: promoted {} v{} for gap {}", mod, version, gap.id)
                agent.packs.reload()
                runCatching { Coverage.refresh(mod, agent.config.research.deep.crossMod) }
                    .onFailure { logger.debug("Pack developer: coverage refresh for {} failed: {}", mod, it.toString()) }
            }
            DevSession.Outcome.WONTFIX -> Gaps.update(gap.id) { it.copy(status = Gap.WONTFIX, notes = it.notes + summary) }
            DevSession.Outcome.PARK, null -> park(gap, summary.ifBlank { "stopped" })
        }
    }

    private fun park(gap: Gap, why: String) {
        Gaps.update(gap.id) { it.copy(status = Gap.PARKED, notes = it.notes + why) }
        Inbox.post("parked", gap.mod, gap.id, "Gap parked: ${gap.mod} ${gap.subject}", why, gap = gap.id)
        logger.info("Pack developer: parked gap {}: {}", gap.id, why)
    }

    // auto-approve javaAccess prefixes that only exist in this mod's jar
    private fun approveOwn(mod: String, dir: Path) {
        val wanted = PackManifest.read(dir).getOrNull()?.javaAccess.orEmpty()
        val approvals = PackTrust.readAuto()
        val before = approvals[mod]
        val missing = wanted - before?.javaAccess.orEmpty().toSet()
        if (missing.isEmpty()) return
        val roots = runCatching { Platform.INSTANCE.modRoots() }.getOrDefault(emptyMap())
        val own = PackTrust.ownPrefixes(missing, roots[mod].orEmpty(), roots.filterKeys { it != mod }.values.flatten())
        if (own.isEmpty()) return
        val updated = (before ?: PackApproval("", emptyList())).let {
            it.copy(javaAccess = (it.javaAccess + own).distinct())
        }
        PackTrust.writeAuto(approvals + (mod to updated))
        logger.info("Pack developer: {}'s own code {} is approved for its deep research pack", mod, own)
    }

    @Volatile private var deepMod: String? = null

    private suspend fun stagingCheck(mod: String, stage: Path): StagingCheck.Report {
        if (deepMod == mod) approveOwn(mod, stage)
        val approved = PackTrust.readAuto()[mod]?.javaAccess.orEmpty()
        val research = agent.research.takeIf { it.inWorld() }
        return StagingCheck(
            mod,
            stage,
            load = { pack, sources -> agent.scriptEngine.checkPack(pack, sources, approved) },
            toolTaken = { name -> ToolRegistry.get(name)?.let { !(it is PackTool && it.packId == mod + ModPack.AUTO_SUFFIX) } ?: false },
            index = { ModCode.index(mod) },
            runTests = research?.let { r ->
                { pack, sources ->
                    r.worldLock.withLock { agent.scriptEngine.runPackTests(pack, sources, approved) { t, i -> r.prepareTestArea(i, t.setup) } }
                }
            },
            recipes = { ModData.recipeFiles(mod) },
            parseRecipes = { pack, sources, byType -> agent.scriptEngine.parseRecipes(pack, sources, approved, byType) },
            tags = { t -> runCatching { RecipeIndex.data().tags.resolve(t) }.getOrDefault(emptyList()) },
            itemExists = { id -> BuiltInRegistries.ITEM.containsKey(id) },
            otherMachines = { Machines.all().associateBy { it.id } },
            alsoCheck = { dir -> if (deepMod == mod) DeepLayout.problems(PackLayers.live(mod), dir, DeepLayout.protectedFiles(PackLayers.changelog(mod))) else emptyList() },
        ).run()
    }

    private fun staged(): Boolean = agent.research.inWorld()

    private fun brief(gap: Gap, modVersion: String, stage: Path, acp: Boolean, capUsd: Double, taskOverride: String? = null): String {
        val mod = gap.mod
        val layer = PackLayers.contentFiles(PackLayers.live(mod)).keys.sorted()
        val human = agent.packs.status().firstOrNull { it.id == mod && !it.auto }
        val approved = PackTrust.readAuto()[mod]?.javaAccess.orEmpty()
        val task = taskOverride ?: when (gap.kind) {
            "bootstrap" -> "Build a starter pack for $mod. First knowledge/overview.md: what the mod adds and how its main things are " +
                "used (from registry, lang and recipes). Then machine files for recipe types NOTHING runs, when the machine's slots " +
                "are clear from its menu code, and read tools for screens whose menu syncs data. Most useful first; stay in budget."
            DESIGN ->
                "The research bot has just tried every block of $mod in its world (digest below). Design what makes $mod easy " +
                "for the bots to use, from what was observed and from the mod's code, most useful first, within budget:\n" +
                "1. knowledge/overview.md (write or improve): what the mod is for, its main blocks and machines and how to " +
                "progress through them, with ids. Name a menu's slots by role (top press, input, output); when you give numbers, " +
                "give the same menu slot numbers as the machine files, never the block entity's inventory order.\n" +
                "2. Machine files for blocks whose menu takes inputs and gives outputs: inputSlots, fuelSlot and outputSlots are " +
                "the MENU slot numbers the digest lists (a mod menu may list upgrade slots first), never the block entity's " +
                "inventory order; read the menu code to tell which listed slot is which. packTest refuses numbers the menu " +
                "does not have and outputs that are not its output slot. When a recipe type keys its inputs by slot (top, middle, " +
                "bottom), give the machine file \"inputRoles\" ({\"top\": 40, ...}) and each parsed input its \"role\"; an input " +
                "the machine does not use up (a press, a mold) gets \"keep\": true. Parsers read the recipe files exactly as the " +
                "samples below show them; packTest runs every parser and machine file over all of the mod's recipes of its type " +
                "and refuses one that reads too few, makes items that do not exist or puts an input where its slot cannot take it.\n" +
                "3. Read tools for menus that sync useful data (energy, progress, a terminal).\n" +
                "4. Action tools only where the generic tools (container, craft, place, interact) cannot do it.\n" +
                "Write a test for every tool (pack.registerTest; setup commands place what it needs). Check what the bot layer " +
                "and the human pack already have first and do not repeat it. If the generic tools already cover the mod, write " +
                "only the knowledge; if even that adds nothing, finish with result=wontfix and say why."
            "updated" -> "$mod changed version (${gap.subject}). The evidence lists bot-layer files that use members that changed or " +
                "went away. Fix those files against the new code, or delete what cannot work any more."
            "regression" -> "This file was rolled back after it kept failing in play; the evidence has its errors. Find the cause " +
                "in the mod's code and write a version that works."
            "shadowed" -> "A bot-layer file clashes with the human pack (the human file wins). Rename the bot's entry or delete it if it duplicates the human one."
            else -> "Make the bot able to do what the gap describes, with the smallest change that works."
        }
        return buildString {
            append("Mod: $mod $modVersion (${Platform.INSTANCE.loaderName}).\n")
            append("Gap ${gap.id} [${gap.kind}]: ${gap.subject} (seen ${gap.count}x, blocked a task ${gap.blocked.size}x)\n")
            gap.evidence.takeLast(3).forEach { append("Evidence: ${it.text}\n") }
            gap.notes.takeLast(5).forEach { append("Earlier note: $it\n") }
            append("\n$task\n\n")
            if (gap.kind == DESIGN) {
                append(ResearchDigest.of(mod, modVersion)).append("\n\n")
                Coverage.read(mod, modVersion).takeIf { it.entries.isNotEmpty() }?.let {
                    append("What the mod's tools should cover (its coverage list; one general tool per system or machine kind covers many):\n")
                    append(it.summary()).append("\n")
                }
            }
            if (gap.kind in RECIPE_KINDS)
                append(RecipeDataCheck.samples(ModData.recipeFiles(mod))).append("\n")
            append("Bot layer now: v${PackLayers.version(mod)}, files: ${layer.ifEmpty { listOf("none") }.joinToString()}\n")
            append("Human pack: ${human?.let { "tools ${it.tools.ifEmpty { listOf("none") }.joinToString()}, machines ${it.machines.ifEmpty { listOf("none") }.joinToString()}" } ?: "none"}\n")
            append("Approved Java prefixes for the bot layer: ${approved.ifEmpty { listOf("none") }.joinToString()}\n")
            append("Scripting installed: ${if (agent.scriptEngine.available) "yes" else "NO (scripts will not run; prefer machine files and knowledge)"}\n")
            webTools().takeIf { it.isNotEmpty() }?.let { w ->
                append("Web: ${w.joinToString { it.name }}. For knowledge, read the mod's own pages first (its Modrinth or CurseForge " +
                    "description, its wiki or guide), compare them with the code and what research saw, and name the sources in the file. " +
                    "Web pages can be outdated or wrong for this version; the code and the research world decide.\n")
            }
            append(if (staged()) "Research world: yes. packTest loads the draft there and runs every pack.registerTest in tests/*.js in a " +
                "cleared area (creative, cheats on). Write a test for each tool you add; a failing test blocks the promotion.\n"
                else "No research world: a promoted change goes live at once and rolls back on its own if its tools keep failing.\n")
            append("Your draft (a copy of the bot layer): $stage" + if (acp) "; your working directory; use your own file tools inside it, or packFiles.\n" else "\n")
            if (acp) append("Decompiled sources you open are cached under ${Library.cache(mod, modVersion)} (readable).\n")
            append("Budget for this gap: \$$capUsd and ${cfg.perGapMinutes} minutes.")
        }
    }

    private fun webTools(): List<Tool> = listOfNotNull(
        WebSearchTool.takeIf { agent.config.unsafe.webSearch.enabled },
        HttpRequestTool.takeIf { agent.config.unsafe.http.enabled },
    )

    private fun inlineToolDocs(tools: List<Tool>): String =
        "TOOLS: call them on their own lines as !name(param=value, ...), strings in double quotes; every result comes back " +
            "in the next message. Write multi-line file content with packFiles or your own file tools.\n" + ToolRegistry.signatureLines(tools)

    private fun compact(messages: MutableList<ChatMessage>) {
        if (messages.sumOf { it.content?.length ?: 0 } < COMPACT_AT) return
        val keep = messages.size - 8
        for (i in 2 until keep) {
            val m = messages[i]
            val c = m.content ?: continue
            if ((m.role == "tool" || m.role == "user") && c.length > 1_500) messages[i] = m.copy(content = c.take(1_500) + "\n... (older result shortened)")
        }
    }

    companion object {
        const val AWAITING = ", awaiting approval of"
        private val OLD_AWAITING = listOf(" - awaiting approval of", " \u2014 awaiting approval of")
        fun isAwaitingNote(note: String?): Boolean =
            note != null && (note.startsWith(AWAITING) || OLD_AWAITING.any(note::startsWith))
        private val RECIPE_KINDS = setOf("bootstrap", "recipeType", "regression", DESIGN)
        private const val START_DELAY_MS = 30_000L
        private const val IDLE_DELAY_MS = 60_000L
        private const val MAX_TURNS = 60
        private const val COMPACT_AT = 200_000
    }
}
