package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.KnowledgeIndex
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch
import org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev.PackDevBudget
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.core.agent.Goal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.slf4j.LoggerFactory
import kotlin.math.floor

@Serializable
data class ResearchState(
    val bot: String = "",
    val lastSeen: Long = 0,
    val inWorld: Boolean = false,
    val mod: String? = null,
    val current: String? = null,
    val done: Int = 0,
    val total: Int = 0,
    val note: String = "",
    val finished: Boolean = false,
)

object ResearchStatus {
    private val store = LockedJson("research.json", ResearchState.serializer()) { ResearchState() }
    const val FRESH_MS = 3 * 60_000L

    fun read(): ResearchState = store.read()

    fun active(now: Long = System.currentTimeMillis()): ResearchState? = read().takeIf { it.inWorld && now - it.lastSeen < FRESH_MS }

    fun write(state: ResearchState) = store.modify { _ -> state to Unit }
}

class ResearchBot(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftResearch")
    val worldLock = Mutex()
    private val runner = ResearchRunner(agent, this)
    @Volatile private var job: Job? = null
    @Volatile private var lastBeat = 0L
    @Volatile var note: String = "starting"
    @Volatile private var surfaceY: Int? = null
    private var cells = 0
    private var lastDeepCheck = 0L
    private var idleRounds = 0
    @Volatile private var finished = false

    val enabled: Boolean get() = agent.config.research.enabled

    fun inWorld(): Boolean = ResearchWorld.inside(agent.client, agent.config)

    fun start() {
        if (!enabled || job?.isActive == true) return
        runCatching { ResearchQuestions.reopenInterrupted() }
            .onFailure { logger.warn("Research: could not reopen interrupted questions: {}", it.toString()) }
        job = agent.scope.launch {
            while (isActive) {
                try {
                    beat()
                    if (!inWorld()) {
                        surfaceY = null
                        delay(2_000)
                        continue
                    }
                    if (surfaceY == null) worldLock.withLock { prepareWorld() }
                    val answered = answerNext()
                    if (System.currentTimeMillis() - lastDeepCheck > 5_000) {
                        lastDeepCheck = System.currentTimeMillis()
                        runCatching { runner.queueDeep() }.onFailure { logger.warn("Research: deep requests failed: {}", it.toString()) }
                    }
                    // pause trials while deep research runs in this world
                    val deepPending = if (agent.packDev.canWork()) agent.packDev.deepPending() else null
                    if (deepPending != null) {
                        note = "deep research of ${deepPending.mod}"
                        agent.packDev.nudge()
                        if (!answered) {
                            idleRounds = 0
                            delay(5_000)
                            continue
                        }
                    }
                    // wait for the current mod's design pass before starting the next mod
                    val designPending = if (agent.config.research.design && agent.packDev.canWork()) agent.packDev.designPending() else null
                    if (designPending != null) {
                        note = "designing ${designPending.mod}"
                        agent.packDev.nudge()
                        if (!answered) {
                            idleRounds = 0
                            delay(5_000)
                            continue
                        }
                    }
                    val worked = answered || (
                        agent.config.research.runner &&
                            agent.packDev.currentGap == null &&
                            worldLock.withLock { runner.step() }
                        )
                    if (worked) {
                        idleRounds = 0
                        delay(agent.config.research.itemDelayMs)
                        continue
                    }
                    if (finishIfDone()) return@launch
                    delay(5_000)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Research step failed: {}", e.toString())
                    delay(15_000)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun answerNext(): Boolean {
        val q = ResearchQuestions.nextOpen() ?: return false
        ResearchQuestions.update(q.id) { it.copy(status = ResearchQuestion.RESEARCHING) }
        note = "answering ${q.from}: ${q.question.take(60)}"
        beat(force = true)
        try {
            val id = q.item?.let(Identifier::tryParse)
            var tried: String? = null
            if (id != null && BuiltInRegistries.BLOCK.containsKey(id)) {
                tried = runCatching { worldLock.withLock { runner.researchNow(id) } }
                    .exceptionOrNull()
                    ?.let { "Trying it failed: ${it.message}" }
                    ?: "Tried it just now."
            }
            val card = id?.let { i -> agent.knowledge.cards().firstOrNull { it.id == i.toString() } }
            val context = listOfNotNull(
                tried,
                card?.let { agent.knowledge.format(KnowledgeIndex.cardDoc(it)) },
                agent.knowledge.answer(listOfNotNull(q.question, q.item).joinToString(" "), q.mod),
            ).joinToString("\n\n")
            ResearchQuestions.answer(q.id, modelAnswer(q, context) ?: context.take(2500))
            logger.info("Answered {} from {}: {}", q.id, q.from, q.question.take(80))
        } catch (e: CancellationException) {
            ResearchQuestions.update(q.id) { it.copy(status = ResearchQuestion.OPEN) }
            throw e
        } catch (e: Exception) {
            ResearchQuestions.answer(q.id, "The research bot could not answer: ${e.message}", failed = true)
        }
        return true
    }

    private suspend fun modelAnswer(q: ResearchQuestion, facts: String): String? {
        val budget = agent.config.packDev.dailyUsd
        if (PackDevBudget.remaining(budget) <= 0.0) return null
        val started = System.currentTimeMillis()
        val response = runCatching {
            agent.brainLlm.chatCompletion(
                listOf(
                    ChatMessage("system", ANSWER_PROMPT),
                    ChatMessage(
                        "user",
                        "Question from ${q.from}: ${q.question}" +
                            (q.item?.let { " (about $it)" } ?: "") +
                            "\n\nWhat the research world and the mod knowledge say:\n" +
                            facts.take(8000),
                    ),
                ),
                maxTokens = 600,
            )
        }.getOrNull() ?: return null
        val cost = response.usage?.priced(agent.config.llm.pricing)?.costUsd ?: 0.0
        PackDevBudget.add(cost, System.currentTimeMillis() - started)
        return response.content?.trim()?.takeIf { !response.isError && it.isNotEmpty() }
    }

    fun deliver() {
        val me = agent.profile.name
        runCatching {
            for (a in ResearchQuestions.collect(me)) {
                val failed = a.status == ResearchQuestion.FAILED
                val resumed = unparkGoalsForAnswer(agent.goalManager, a.id, failed = failed)
                if (resumed.isNotEmpty()) agent.selfPrompter.resetBackoff()
                val msg = formatAnswerEvent(a.id, a.question, a.answer, resumed)
                agent.onSystemEvent("RESEARCHER", msg)
            }
            if (!enabled) {
                val mods = QuickResearch.contentMods().toSet()
                ResearchQuestions.notesFor(me, mods).forEach { agent.onSystemEvent("RESEARCHER", it.text) }
            }
        }.onFailure { logger.debug("research mail failed: {}", it.toString()) }
    }

    fun beat(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastBeat < 30_000) return
        lastBeat = now
        val p = runner.progress()
        runCatching { ResearchStatus.write(ResearchState(agent.profile.name, now, inWorld(), p.mod, p.current, p.done, p.total, note, finished)) }
            .onFailure { logger.debug("Research: heartbeat write failed: {}", it.toString()) }
    }

    private suspend fun prepareWorld() {
        note = "preparing the research world"
        beat(force = true)
        command("gamerule send_command_feedback false")
        for (rule in WORLD_RULES) command("gamerule $rule")
        val initCommands = listOf(
            "time set 6000",
            "weather clear",
            "difficulty peaceful",
            "gamemode creative @s",
            "effect clear @s",
            "clear @s",
            "kill @e[type=!minecraft:player]",
        )
        for (c in initCommands) command(c)
        delay(500)
        surfaceY = onMainThread { agent.client.player?.blockPosition()?.y } ?: error("no player")
        cells = 0
        idleRounds = 0
        logger.info("Research world ready: rules set, ground at y={}", surfaceY)
    }

    // tp to the next free test cell in a 16-column grid, returns pos 2 east of center
    suspend fun nextCell(): BlockPos {
        val y = surfaceY ?: error("the research world is not prepared")
        val n = cells++
        val cx = CELL_X + (n % 16) * 32
        val cz = CELL_Z + (n / 16) * 32
        command("tp @s $cx.5 $y $cz.5 -90 0")
        if (onMainThread { agent.client.player?.inventory?.isEmpty == false }) command("clear @s")
        val test = BlockPos(cx + 2, y, cz)
        val ok = awaitClient(5_000) { c ->
            val p = c.player ?: return@awaitClient false
            p.blockPosition().x == cx && p.blockPosition().z == cz && c.level?.isLoaded(test) == true
        }
        if (!ok) error("could not reach test cell $n at ($cx, $y, $cz)")
        return test
    }

    suspend fun clearCell(test: BlockPos) {
        command("fill ${test.x - 10} ${test.y} ${test.z - 8} ${test.x + 6} ${test.y + 12} ${test.z + 8} air")
        // only /kill when there are non-player entities so the server doesn't log a failed command
        val others = onMainThread {
            agent.client.level?.entitiesForRendering()?.any {
                it !is Player && it.distanceToSqr(Vec3.atCenterOf(test)) < 32.0 * 32.0
            } == true
        }
        if (others) command("kill @e[type=!minecraft:player,x=${test.x},y=${test.y},z=${test.z},distance=..32]")
    }

    suspend fun awaitClient(timeoutMs: Long, check: (Minecraft) -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (onMainThread { check(agent.client) }) return true
            delay(50)
        }
        return false
    }

    private suspend fun finishIfDone(): Boolean {
        if (++idleRounds < 3) return false
        val stillBusy = ResearchQuestions.nextOpen() != null ||
            agent.packDev.currentGap != null ||
            (agent.packDev.canWork() && (agent.packDev.designPending() != null || agent.packDev.deepPending() != null))
        if (stillBusy) {
            idleRounds = 0
            return false
        }
        finished = true
        note = "finished: every mod researched"
        beat(force = true)
        if (!agent.config.research.exitWhenDone) return false
        logger.info("Research finished: every mod is researched; quitting the game")
        delay(1_000)
        onMainThread { agent.client.stop() }
        return true
    }

    suspend fun command(cmd: String) {
        onMainThread { agent.client.player?.connection?.sendCommand(cmd.removePrefix("/")) }
        delay(150)
    }

    suspend fun prepareTestArea(index: Int, setup: List<String>): Map<String, Any?> {
        check(inWorld()) { "not in the research world" }
        command("clear @s")
        command("tp @s ${TEST_X + index * 32} ${surfaceY ?: "~"} $TEST_Z")
        delay(400)
        command("fill ~-8 ~ ~-8 ~8 ~6 ~8 air")
        command("kill @e[type=item,distance=..24]")
        setup.forEach { command(it) }
        delay(300)
        val p = onMainThread { agent.client.player?.position() } ?: error("no player")
        return mapOf("x" to floor(p.x).toInt(), "y" to floor(p.y).toInt(), "z" to floor(p.z).toInt())
    }

    companion object {
        internal fun unparkGoalsForAnswer(goals: GoalManager, questionId: String, failed: Boolean = false): List<Goal> {
            val note = if (failed) {
                "researcher failed to answer ($questionId); resumed for re-planning"
            } else {
                "unblocked by researcher answer ($questionId)"
            }
            // prefixed token so cross-prefix ones (gap:<id>, mod:<id>) don't match by accident
            // GoalManager.prefixesCompatible matches bare ids and question:/research: too
            return goals.resumeWaitingOn("question:$questionId", note)
        }

        internal fun formatAnswerEvent(questionId: String, question: String, answer: String?, resumed: List<Goal>): String {
            val base = "Answer to your question $questionId (\"${question.take(120)}\"): $answer"
            if (resumed.isEmpty()) return base
            val list = resumed.joinToString("; ") { "[${it.id}] ${it.description}" }
            return "$base Resumed paused goal(s): $list"
        }

        private const val ANSWER_PROMPT = "You are the research bot of a group of Minecraft bots. You try mods' blocks in a private " +
            "creative world and keep notes on every item. Answer the other bot's question in two to five plain sentences from the " +
            "facts given, with ids, so it can act on them. Say what the facts do not tell; never invent numbers or recipes."
        const val TEST_X = 4000
        const val TEST_Z = 4000
        const val CELL_X = 64
        const val CELL_Z = 64
        // 26.x gamerule names for the research world
        val WORLD_RULES = listOf(
            "advance_time false",
            "advance_weather false",
            "random_tick_speed 0",
            "spawn_mobs false",
            "spawn_monsters false",
            "spawn_patrols false",
            "spawn_phantoms false",
            "spawn_wandering_traders false",
            "spawn_wardens false",
            "raids false",
            "block_drops false",
            "entity_drops false",
            "mob_drops false",
            "mob_griefing false",
            "tnt_explodes false",
            "fire_spread_radius_around_player 0",
            "spread_vines false",
            "water_source_conversion false",
            "lava_source_conversion false",
            "log_admin_commands false",
            "command_block_output false",
            "show_advancement_messages false",
        )
    }
}
