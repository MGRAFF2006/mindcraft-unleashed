package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.api.AgentEvents
import org.mindcraftce.mindcraftUnleashed.core.arr
import org.mindcraftce.mindcraftUnleashed.core.llm.BudgetedLlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.model.ChatMessage
import org.mindcraftce.mindcraftUnleashed.core.llm.model.Usage
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private val fencedBlockRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
private val positiveJsonIntRegex = Regex("""(:\s*)\+(\d+(?:\.\d+)?)""")

data class ReflectionContext(
    val trigger: String,
    val recentChat: List<String> = emptyList(),
    val recentOutcomes: List<String> = emptyList(),
    val activeGoals: String = "",
    val completedGoals: List<String> = emptyList(),
    val relationships: String = "",
    val recentEpisodes: String = ""
)

data class TrustDelta(
    val player: String,
    val delta: Int,
    val reason: String? = null
)

data class ReflectionOutput(
    val episode: String?,
    val salience: Int = 3,
    val tag: String = "general",
    val players: List<String> = emptyList(),
    val trustUpdates: List<TrustDelta> = emptyList(),
    val projectIdea: String? = null
)

// background reflection pass for rp mode: diary entries, trust updates and idle project ideas
class Reflector(
    private val llm: LlmClient,
    private val promptFiles: PromptFiles,
    private val episodicMemory: EpisodicMemory,
    private val relationships: RelationshipTracker,
    private val events: AgentEvents,
    private val onProjectIdea: (String) -> Unit = {},
    private val withPrefix: (String) -> String = { it },
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val milestoneFloorMs: Long = DEFAULT_MILESTONE_FLOOR_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val logger = LoggerFactory.getLogger("MindcraftReflector")
    private val running = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private val commitLock = Any()
    @Volatile private var lastRunAt: Long = Long.MIN_VALUE

    fun reset() {
        synchronized(commitLock) {
            generation.incrementAndGet()
            lastRunAt = Long.MIN_VALUE
        }
    }

    suspend fun reflect(
        context: ReflectionContext,
        milestone: Boolean = false,
        llmPaused: Boolean = false
    ): Episode? {
        if (llmPaused) return null
        val now = clock()
        val minGap = if (milestone) milestoneFloorMs else cooldownMs
        if (lastRunAt != Long.MIN_VALUE && now - lastRunAt < minGap) return null
        if (!running.compareAndSet(false, true)) return null

        try {
            val recheckedNow = clock()
            if (lastRunAt != Long.MIN_VALUE && recheckedNow - lastRunAt < minGap) return null
            val startGen = generation.get()

            val systemPrompt = withPrefix(promptFiles.load("reflector").ifBlank { DEFAULT_PROMPT })
            val userPrompt = formatContext(context)
            val response = llm.chatCompletion(
                listOf(
                    ChatMessage("system", systemPrompt),
                    ChatMessage("user", userPrompt)
                ),
                maxTokens = DEFAULT_MAX_TOKENS
            )
            if (generation.get() != startGen) return null
            if (response.finishReason == BudgetedLlmClient.PAUSED) return null
            if (response.isError) {
                logger.warn("Reflector LLM failed: {}", response.content?.take(200))
                return null
            }

            val parsed = parseOutput(response.content)
            val savedResult = synchronized(commitLock) {
                if (generation.get() != startGen) return null
                lastRunAt = clock()
                if (parsed == null) {
                    logger.warn("Reflector returned unparseable JSON: {}", response.content?.take(200))
                    return null
                }

                var appliedTrust = 0
                for (update in parsed.trustUpdates) {
                    val player = update.player.trim()
                    val clamped = update.delta.coerceIn(-MAX_TRUST_DELTA, MAX_TRUST_DELTA)
                    if (player.isEmpty() || clamped == 0) continue
                    relationships.adjustTrust(player, clamped, update.reason?.trim()?.takeIf { it.isNotEmpty() })
                    appliedTrust++
                }

                val idea = parsed.projectIdea?.trim()?.takeIf { it.isNotEmpty() }
                if (idea != null) {
                    onProjectIdea(idea)
                }

                val saved = parsed.episode?.trim()?.takeIf { it.isNotEmpty() }?.let { summary ->
                    episodicMemory.record(
                        tag = parsed.tag,
                        summary = summary,
                        players = parsed.players,
                        salience = parsed.salience,
                        timestampMs = clock()
                    )
                }
                Triple(saved, appliedTrust, idea)
            }
            val (saved, appliedTrust, idea) = savedResult

            val usage = (response.usage ?: Usage()).eventFields()
            events.emit(
                "reflection_done",
                mapOf(
                    "trigger" to context.trigger,
                    "episode" to (saved?.summary ?: ""),
                    "tag" to (saved?.tag ?: ""),
                    "salience" to (saved?.salience?.toString() ?: "0"),
                    "trust_updates" to appliedTrust.toString(),
                    "project_idea" to (idea ?: "")
                ) + usage
            )
            return saved
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Reflection pass failed: {}", e.message)
            return null
        } finally {
            running.set(false)
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 5 * 60_000L
        const val DEFAULT_MILESTONE_FLOOR_MS = 60_000L
        const val MAX_TRUST_DELTA = 5
        private const val DEFAULT_MAX_TOKENS = 600

        internal fun formatContext(context: ReflectionContext): String = buildString {
            appendLine("Reflection trigger: ${context.trigger}")
            appendLine()
            appendLine("=== RECENT CHAT ===")
            appendLine(context.recentChat.takeLast(12).joinToString("\n").ifEmpty { "(none)" })
            appendLine()
            appendLine("=== RECENT EVENTS & OUTCOMES ===")
            appendLine(context.recentOutcomes.takeLast(12).joinToString("\n").ifEmpty { "(none)" })
            appendLine()
            appendLine("=== GOALS ===")
            appendLine(context.activeGoals.trim().ifEmpty { "No active goals" })
            if (context.completedGoals.isNotEmpty()) {
                appendLine("Recently completed: ${context.completedGoals.takeLast(5).joinToString("; ")}")
            }
            appendLine()
            appendLine("=== RELATIONSHIPS ===")
            appendLine(context.relationships.trim().ifEmpty { "No known players" })
            appendLine()
            appendLine("=== RECENT DIARY ===")
            append(context.recentEpisodes.trim().ifEmpty { "(none yet)" })
        }

        internal fun parseOutput(raw: String?): ReflectionOutput? {
            if (raw.isNullOrBlank()) return null
            val cleaned = stripThinkingTags(raw)
            if (cleaned.isEmpty()) return null
            val obj = extractJsonObject(cleaned) ?: return null

            val episode = obj.str("episode")?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            val salience = (parseIntLike(obj["salience"]) ?: 3).coerceIn(1, 5)
            val tag = obj.str("tag")?.trim()?.lowercase()
                ?.takeIf { it.isNotEmpty() && it != "null" } ?: "general"
            val players = parseStringList(obj["players"])
            val trustUpdates = parseTrustUpdates(obj.arr("trustUpdates"))
            val projectIdea = obj.str("projectIdea")?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

            return ReflectionOutput(
                episode = episode,
                salience = salience,
                tag = tag,
                players = players,
                trustUpdates = trustUpdates,
                projectIdea = projectIdea
            )
        }

        private fun extractJsonObject(text: String): JsonObject? {
            val candidates = mutableListOf<String>()
            for (match in fencedBlockRegex.findAll(text)) {
                val body = match.groupValues[1].trim()
                if (body.isNotEmpty()) candidates += body
            }
            candidates += text
            for (candidate in candidates) {
                parseBalancedObjects(candidate).forEach { slice ->
                    parseObjectSlice(slice)?.let { return it }
                }
                val start = candidate.indexOf('{')
                val end = candidate.lastIndexOf('}')
                if (start >= 0 && end > start) {
                    parseObjectSlice(candidate.substring(start, end + 1))?.let { return it }
                }
            }
            return null
        }

        private fun parseObjectSlice(slice: String): JsonObject? {
            val normalized = positiveJsonIntRegex.replace(slice, "$1$2")
            return runCatching { LenientJson.parseToJsonElement(normalized).jsonObject }.getOrNull()
        }

        private fun parseBalancedObjects(text: String): List<String> {
            val found = mutableListOf<String>()
            var depth = 0
            var start = -1
            var inString = false
            var escaped = false
            for (i in text.indices) {
                val c = text[i]
                if (inString) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') inString = false
                    continue
                }
                when (c) {
                    '"' -> inString = true
                    '{' -> {
                        if (depth == 0) start = i
                        depth++
                    }
                    '}' -> if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            found += text.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
            return found
        }

        private fun parseIntLike(elem: JsonElement?): Int? {
            val p = elem as? JsonPrimitive ?: return null
            return p.intOrNull
                ?: p.doubleOrNull?.takeIf { it.isFinite() }?.roundToInt()
                ?: p.contentOrNull?.trim()?.removePrefix("+")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.roundToInt()
        }

        private fun parseStringList(elem: JsonElement?): List<String> = when (elem) {
            is JsonArray -> elem
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .filter { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                .distinct()
            is JsonPrimitive -> elem.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                ?.let { listOf(it) }
                ?: emptyList()
            else -> emptyList()
        }

        private fun parseTrustUpdates(arr: JsonArray?): List<TrustDelta> =
            arr.orEmpty().mapNotNull { elem ->
                val o = elem as? JsonObject ?: return@mapNotNull null
                val player = o.str("player")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val delta = parseIntLike(o["delta"]) ?: return@mapNotNull null
                val reason = o.str("reason")?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                TrustDelta(player = player, delta = delta, reason = reason)
            }

        internal val DEFAULT_PROMPT = """
            You consolidate recent Minecraft session logs into a concise autobiographical diary entry for an autonomous companion bot.
            Respond with ONLY a single raw JSON object (no markdown fences, no commentary) matching:
            {
              "episode": "1-2 concise past-tense sentences summarizing what mattered most (or empty string if nothing notable)",
              "salience": 3,
              "tag": "adventure",
              "players": ["PlayerName"],
              "trustUpdates": [{"player": "PlayerName", "delta": 2, "reason": "short reason"}],
              "projectIdea": "optional concrete personal Minecraft project idea for later idle time, or null"
            }
            Rules:
            - salience is an integer from 1 (minor) to 5 (major milestone, death, or major relationship shift).
            - tag is one lowercase word: milestone, death, social, adventure, building, survival, or conflict.
            - trustUpdates deltas must be modest (-5 to +5); use [] if no player's trust meaningfully changed.
            - Do not repeat episodes already listed in RECENT DIARY.
        """.trimIndent()
    }
}
