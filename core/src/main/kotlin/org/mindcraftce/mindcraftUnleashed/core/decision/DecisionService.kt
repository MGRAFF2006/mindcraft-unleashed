package org.mindcraftce.mindcraftUnleashed.core.decision

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ImageAttachment
import org.slf4j.LoggerFactory

class DecisionService(
    private val config: DecisionConfig,
    private val client: DecisionClient?,
    private val events: AgentEvents,
    private val meter: SpendMeter? = null,
    private val onAnswered: ((String, DecisionRequest, DecisionResult, Long) -> Unit)? = null
) {
    private val logger = LoggerFactory.getLogger("MindcraftDecisions")

    val enabled: Boolean get() = config.enabled && client != null
    val settings: DecisionConfig get() = config

    fun isYes(p: Double?): Boolean = p != null && p >= config.minProbability
    fun isNo(p: Double?): Boolean = p != null && p <= 1 - config.minProbability
    fun isConfident(answer: Answer.Choice?): Boolean = answer != null && answer.confidence >= config.minConfidence
    fun isConfident(answer: Answer.Score?): Boolean = answer != null && answer.confidence >= config.minConfidence

    suspend fun ask(purpose: String, request: DecisionRequest): DecisionResult? {
        val client = client?.takeIf { config.enabled } ?: return null
        if (meter?.paused == true) return null
        val started = System.currentTimeMillis()
        return try {
            withTimeout(config.timeoutMs) { client.decide(request.copy(purpose = purpose)) }.also { result ->
                meter?.record(result.costUsd, 0)
                onAnswered?.let {
                    try {
                        it(purpose, request, result, System.currentTimeMillis() - started)
                    } catch (e: Exception) {
                        logger.warn("Decision callback failed for '{}': {}", purpose, e.toString())
                    }
                }
                events.emit("decision", buildMap {
                    put("purpose", purpose)
                    put("answers", describe(result))
                    put("latency_ms", (System.currentTimeMillis() - started).toString())
                    result.model?.let { put("model", it) }
                    result.costUsd?.let { put("cost_usd", it.toString()) }
                })
            }
        } catch (e: Exception) {
            // rethrow caller cancellation, treat timeouts as fallback
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            logger.warn("Decision '{}' failed: {}", purpose, e.message)
            events.emit("decision_error", mapOf("purpose" to purpose, "message" to (e.message ?: e.toString())))
            null
        }
    }

    data class ChatTriage(val addressed: Double?, val intent: Answer.Choice?, val mood: Answer.Score?)

    suspend fun triageChat(
        bot: String,
        speaker: String,
        message: String,
        recentChat: List<String>,
        botActivity: String,
        players: List<String>
    ): ChatTriage? {
        if (!config.chatTriage) return null
        val state = buildJsonObject {
            put("bot", bot)
            put("speaker", speaker)
            put("message", message)
            putJsonArray("recent_chat") { recentChat.forEach { add(it) } }
            put("bot_is_doing", botActivity)
            putJsonArray("players_online") { players.forEach { add(it) } }
        }
        val result = ask("chat_triage", DecisionRequest(state, CHAT_QUESTIONS)) ?: return null
        return ChatTriage(result.yesNo("addressed"), result.choice("intent"), result.score("mood"))
    }

    suspend fun taskStatus(
        objective: String,
        lastReply: String,
        recentResults: List<String>,
        inventory: String,
        image: ImageAttachment?
    ): Answer.Choice? {
        if (!config.taskStatus) return null
        val state = buildJsonObject {
            put("objective", objective)
            put("bot_last_reply", lastReply)
            putJsonArray("recent_action_results") { recentResults.forEach { add(it) } }
            put("inventory", inventory)
        }
        return ask("task_status", DecisionRequest(state, TASK_QUESTIONS, image.takeIf { config.attachVision }))
            ?.choice("status")
    }

    suspend fun goalsAchieved(goals: Map<String, String>, evidence: JsonElement, image: ImageAttachment?): Map<String, Double> {
        if (!config.goalCheck || goals.isEmpty()) return emptyMap()
        val questions = goals.entries.associate { (id, description) ->
            "goal_$id" to Question.YesNo(
                "Has the goal \"$description\" been fully achieved, judging only by the state, inventory and recent results?",
                ifYes = "There is clear evidence the goal is done",
                ifNo = "It is not done yet, or there is no clear evidence")
        }
        val result = ask("goal_check", DecisionRequest(evidence, questions, image.takeIf { config.attachVision }))
            ?: return emptyMap()
        return goals.keys.mapNotNull { id -> result.yesNo("goal_$id")?.let { id to it } }.toMap()
    }

    suspend fun worthSaying(message: String, recentChat: List<String>): Double? {
        if (!config.social) return null
        val state = buildJsonObject {
            put("message", message)
            putJsonArray("recent_chat") { recentChat.forEach { add(it) } }
        }
        return ask("worth_saying", DecisionRequest(state, WORTH_SAYING_QUESTIONS))?.yesNo("say")
    }

    suspend fun voiceClear(speaker: String, transcript: String, recentChat: List<String>, audioMs: Long? = null, voicedMs: Long? = null): Double? {
        if (!config.voiceCheck) return null
        val state = buildJsonObject {
            put("speaker", speaker)
            put("transcript", transcript)
            audioMs?.let { put("audio_ms", it) }
            voicedMs?.let { put("loud_speech_ms", it) }
            putJsonArray("recent_chat") { recentChat.forEach { add(it) } }
        }
        return ask("voice_check", DecisionRequest(state, VOICE_CHECK_QUESTIONS))?.yesNo("clear")
    }

    private fun describe(result: DecisionResult): String = result.answers.entries.joinToString(" ") { (id, a) ->
        when (a) {
            is Answer.YesNo -> "$id=${a.probability.fixed(2)}"
            is Answer.Choice -> "$id=${a.choice}(${a.confidence.fixed(2)})"
            is Answer.Score -> "$id=${a.score.fixed(2)}(${a.confidence.fixed(2)})"
        }
    }

    companion object {
        const val INTENT_TASK = "task"
        const val INTENT_QUESTION = "question"
        const val INTENT_STOP = "stop"
        const val INTENT_SOCIAL = "social"
        const val INTENT_NOISE = "noise"

        // trust change from hostile (0) to warm (4)
        val MOOD_TRUST_DELTA = listOf(-6, -3, 0, 1, 2)

        private val CHAT_QUESTIONS = mapOf(
            "addressed" to Question.YesNo(
                "Is `message` meant for the bot named in `bot`: addressed to it by name, replying to something it " +
                    "said, or a request only the bot could act on, rather than talk between other players?",
                ifYes = "The bot should read and respond to it",
                ifNo = "It is chat between other players, or not aimed at anyone"),
            "intent" to Question.Choice(
                "What does `speaker` want from the bot with `message`?",
                mapOf(
                    INTENT_TASK to "Wants the bot to do something in the world: gather, craft, build, go somewhere, fight, follow, give items",
                    INTENT_QUESTION to "Asks for information, an opinion, or the bot's status",
                    INTENT_STOP to "Tells the bot to stop, cancel, wait, or stay where it is",
                    INTENT_SOCIAL to "Greeting, thanks, banter, praise or complaints with no request",
                    INTENT_NOISE to "Spam, gibberish, or not a real message")),
            "mood" to Question.Score(
                "How does `speaker` treat the bot in `message`?",
                listOf("hostile or insulting", "rude or impatient", "neutral", "friendly", "warm or grateful"))
        )

        const val STATUS_DONE = "done"
        const val STATUS_BLOCKED = "blocked"
        const val STATUS_CONTINUE = "continue"

        private val TASK_QUESTIONS = mapOf(
            "status" to Question.Choice(
                "The bot paused while working on `objective`. Judging by its recent action results, its last " +
                    "reply and its inventory, what is the state of the objective?",
                mapOf(
                    STATUS_DONE to "The objective is achieved; nothing essential remains",
                    STATUS_BLOCKED to "It cannot progress: a prerequisite it cannot obtain, or the same failure repeating with no other approach",
                    STATUS_CONTINUE to "More steps are needed and the bot can still take them"))
        )

        private val VOICE_CHECK_QUESTIONS = mapOf(
            "clear" to Question.YesNo(
                "`transcript` is speech-to-text of what `speaker` said on voice chat in a Minecraft game. Is it a clear, " +
                    "meaningful message a person said (a request, question, answer, greeting or remark that makes sense)?",
                ifYes = "Coherent words that make sense on their own or after `recent_chat`",
                ifNo = "Noise turned into text: coughing, breathing or background sound, gibberish, random characters, " +
                    "a garbled or misheard fragment that means nothing, a stock caption, or a phrase speech-to-text " +
                    "invents from silence (YouTube-style lines like 'thanks for watching', 'see you in the next video', " +
                    "'I'm going to go to the next video'), especially when `loud_speech_ms` is small for the words")
        )

        private val WORTH_SAYING_QUESTIONS = mapOf(
            "say" to Question.YesNo(
                "Should a Minecraft bot post `message` in public chat?",
                ifYes = "It answers or informs a player, greets, warns, or is socially meaningful",
                ifNo = "It narrates the bot's own routine actions, repeats recent chat, or is internal reasoning")
        )
    }
}
