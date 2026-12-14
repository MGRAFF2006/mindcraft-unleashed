package org.mindcraftce.mindcraftUnleashed.client.knowledge

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln

@Serializable
data class GapEvidence(val time: Long, val bot: String, val text: String)

@Serializable
data class Gap(
    val id: String,
    val mod: String,
    val kind: String,
    val subject: String,
    val status: String = OPEN,
    val count: Int = 0,
    val firstSeen: Long = 0,
    val lastSeen: Long = 0,
    val blocked: List<Long> = emptyList(),
    val bots: List<String> = emptyList(),
    val evidence: List<GapEvidence> = emptyList(),
    val notes: List<String> = emptyList(),
    val fixedIn: Int? = null,
    val fixedAt: Long? = null,
    val spentUsd: Double = 0.0,
    val spentMs: Long = 0,
    val claimedBy: String? = null,
    val claimedAt: Long? = null,
) {
    companion object {
        const val OPEN = "open"
        const val WORKING = "working"
        const val PARKED = "parked"
        const val FIXED = "fixed"
        const val WONTFIX = "wontfix"
        const val MAX_BLOCKED = 50
        const val MAX_EVIDENCE = 5
    }
}

object Gaps {
    private val store = LockedJson("gaps.json", ListSerializer(Gap.serializer())) { emptyList() }
    private const val WEEK_MS = 7L * 24 * 3600 * 1000

    fun idFor(mod: String, kind: String, subject: String): String =
        MessageDigest.getInstance("SHA-256").digest("$mod|$kind|${subject.lowercase()}".toByteArray())
            .take(5).joinToString("") { "%02x".format(Locale.ROOT, it) }

    fun all(): List<Gap> = store.read()

    fun get(id: String): Gap? = store.read().firstOrNull { it.id == id }

    fun lastModified(): Long = store.lastModified()

    fun record(mod: String, kind: String, subject: String, bot: String, evidence: String, now: Long = System.currentTimeMillis()): Gap =
        store.modify { gaps ->
            val id = idFor(mod, kind, subject)
            val old = gaps.firstOrNull { it.id == id }
            val ev = GapEvidence(now, bot, evidence.take(600))
            val g = if (old == null) Gap(id, mod, kind, subject.take(200), count = 1, firstSeen = now, lastSeen = now, bots = listOf(bot), evidence = listOf(ev))
            else old.copy(
                count = old.count + 1, lastSeen = now,
                bots = (old.bots + bot).distinct(),
                evidence = (old.evidence + ev).takeLast(Gap.MAX_EVIDENCE),
                status = if (old.status == Gap.FIXED) Gap.OPEN else old.status,
                notes = if (old.status == Gap.FIXED) old.notes + "seen again after the fix in v${old.fixedIn}" else old.notes,
            )
            (gaps.filter { it.id != id } + g) to g
        }

    fun blocked(ids: Collection<String>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        store.modify { gaps -> gaps.map { if (it.id in ids) it.copy(blocked = (it.blocked + now).takeLast(Gap.MAX_BLOCKED)) else it } to Unit }
    }

    fun update(id: String, change: (Gap) -> Gap): Gap? = store.modify { gaps ->
        var out: Gap? = null
        gaps.map { if (it.id == id) change(it).also { n -> out = n } else it } to out
    }

    fun ranked(now: Long = System.currentTimeMillis(), statuses: Set<String> = setOf(Gap.OPEN)): List<Gap> =
        store.read().filter { it.status in statuses }.sortedByDescending { score(it, now) }

    fun score(g: Gap, now: Long): Double {
        val blockedThisWeek = g.blocked.count { now - it < WEEK_MS }
        val ageDays = (now - g.lastSeen).coerceAtLeast(0) / 86_400_000.0
        return blockedThisWeek * 10.0 + ln(1.0 + g.count) - ageDays * 0.1
    }
}
