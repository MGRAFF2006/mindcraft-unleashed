package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import java.time.LocalDate

@Serializable
data class DaySpend(val day: String = "", val usd: Double = 0.0, val ms: Long = 0, val units: Int = 0)

object PackDevBudget {
    private val store = LockedJson("packdev-budget.json", DaySpend.serializer()) { DaySpend() }

    private fun todayKey() = LocalDate.now().toString()

    fun today(now: String = todayKey()): DaySpend = store.read().takeIf { it.day == now } ?: DaySpend(now)

    fun remaining(dailyUsd: Double): Double = (dailyUsd - today().usd).coerceAtLeast(0.0)

    fun add(usd: Double, ms: Long) {
        val day = todayKey()
        store.modify { d ->
            val current = if (d.day == day) d else DaySpend(day)
            current.copy(usd = current.usd + usd, ms = current.ms + ms, units = current.units + 1) to Unit
        }
    }
}
