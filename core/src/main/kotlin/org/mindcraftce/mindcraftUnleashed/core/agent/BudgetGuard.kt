package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.core.config.LlmBudget
import org.mindcraftce.mindcraftUnleashed.core.double
import org.mindcraftce.mindcraftUnleashed.core.llm.SpendMeter
import org.mindcraftce.mindcraftUnleashed.core.str
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// enforces llm.budget limits, warns once at 80% and pauses at the cap until reset or rollover
class BudgetGuard(
    private val limits: () -> LlmBudget?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val store: DayStore? = null,
    private val onChange: (Change) -> Unit = {}
) : SpendMeter {
    interface DayStore {
        fun load(): Day?
        fun save(day: Day)
    }

    data class Day(val date: String, val usd: Double)

    sealed interface Change {
        data class Warning(val limit: String, val used: Double, val max: Double) : Change
        data class Paused(val limit: String, val used: Double, val max: Double) : Change
        data object Resumed : Change
    }

    private var sessionUsd = 0.0
    private var day = store?.load() ?: Day(today(), 0.0)
    private val hourTokens = ArrayDeque<Pair<Long, Int>>()
    private var hourSum = 0L
    private val warned = mutableSetOf<String>()
    private var pausedBy: String? = null

    override val paused: Boolean @Synchronized get() = evaluate() != null

    // Planning shares the limits. Leave all notifications, including game chat,
    // for the next main evaluation, even if a plan crossed a threshold.
    internal val quietMeter: SpendMeter = object : SpendMeter {
        override val paused: Boolean get() = synchronized(this@BudgetGuard) { evaluate(quiet = true) != null }
        override fun record(costUsd: Double?, tokens: Int) = recordUsage(costUsd, tokens, quiet = true)
    }

    override fun record(costUsd: Double?, tokens: Int) = recordUsage(costUsd, tokens, quiet = false)

    @Synchronized
    private fun recordUsage(costUsd: Double?, tokens: Int, quiet: Boolean) {
        rollOver()
        if (costUsd != null && costUsd > 0) {
            sessionUsd += costUsd
            day = day.copy(usd = day.usd + costUsd)
            store?.save(day)
        }
        if (tokens > 0) {
            hourTokens.addLast(clock() to tokens)
            hourSum += tokens
        }
        if (!quiet) evaluate()
    }

    @Synchronized
    fun reset(window: String) {
        when (window) {
            "session" -> sessionUsd = 0.0
            "day" -> {
                day = Day(today(), 0.0)
                store?.save(day)
            }
            "hour" -> {
                hourTokens.clear()
                hourSum = 0
            }
            "all" -> {
                reset("session")
                reset("day")
                reset("hour")
            }
            else -> throw IllegalArgumentException("unknown budget window '$window' (session, day, hour or all)")
        }
        warned.clear()
        evaluate()
    }

    @Synchronized
    fun limitsChanged() {
        warned.clear()
        evaluate()
    }

    @Synchronized
    fun toJson(): JsonObject = buildJsonObject {
        val over = evaluate(quiet = true)
        val l = limits()
        put("paused", over != null)
        put("paused_by", over)
        putJsonObject("limits") {
            put("usdPerDay", l?.usdPerDay)
            put("usdPerSession", l?.usdPerSession)
            put("tokensPerHour", l?.tokensPerHour)
        }
        putJsonObject("used") {
            put("usdToday", day.usd)
            put("day", day.date)
            put("usdSession", sessionUsd)
            put("tokensLastHour", hourSum)
        }
    }

    private fun evaluate(quiet: Boolean = false): String? {
        rollOver()
        val usage = usage()
        val over = usage.firstOrNull { (_, used, max) -> used >= max }
        if (quiet) return over?.first
        for ((name, used, max) in usage) {
            if (used < WARN_AT * max) warned.remove(name)
            else if (used < max && warned.add(name)) onChange(Change.Warning(name, used, max))
        }
        val previous = pausedBy
        pausedBy = over?.first
        if (over != null && previous != over.first) {
            warned += over.first
            onChange(Change.Paused(over.first, over.second, over.third))
        } else if (over == null && previous != null) onChange(Change.Resumed)
        return pausedBy
    }

    private fun usage(): List<Triple<String, Double, Double>> {
        val l = limits() ?: return emptyList()
        return listOfNotNull(
            l.usdPerSession?.let { Triple("usdPerSession", sessionUsd, it) },
            l.usdPerDay?.let { Triple("usdPerDay", day.usd, it) },
            l.tokensPerHour?.let { Triple("tokensPerHour", hourSum.toDouble(), it.toDouble()) },
        )
    }

    private fun rollOver() {
        val today = today()
        if (day.date != today) day = Day(today, 0.0)
        val cutoff = clock() - HOUR_MS
        while (hourTokens.isNotEmpty() && hourTokens.first().first <= cutoff) hourSum -= hourTokens.removeFirst().second
    }

    private fun today(): String = LocalDate.ofInstant(Instant.ofEpochMilli(clock()), zone).toString()

    companion object {
        const val WARN_AT = 0.8
        private const val HOUR_MS = 3_600_000L
    }
}

class BudgetDayFile(private val file: Path) : BudgetGuard.DayStore {
    private val logger = LoggerFactory.getLogger("MindcraftBudget")

    override fun load(): BudgetGuard.Day? {
        if (!Files.exists(file)) return null
        return try {
            val json = LenientJson.parseToJsonElement(Files.readString(file)).jsonObject
            BudgetGuard.Day(json.str("date") ?: return null, json.double("usd") ?: 0.0)
        } catch (e: IOException) {
            logger.warn("Could not read the day's LLM spend from {}: {}", file, e.toString())
            null
        } catch (e: SerializationException) {
            logger.debug("Ignoring invalid LLM spend file {}: {}", file, e.message)
            null
        } catch (e: IllegalArgumentException) {
            logger.debug("Ignoring invalid LLM spend file {}: {}", file, e.message)
            null
        }
    }

    override fun save(day: BudgetGuard.Day) {
        try {
            file.parent?.let(Files::createDirectories)
            val payload = buildJsonObject {
                put("date", day.date)
                put("usd", day.usd)
            }
            Files.writeString(file, payload.toString())
        } catch (e: IOException) {
            logger.warn("Could not save the day's LLM spend to {}: {}", file, e.toString())
        }
    }
}
