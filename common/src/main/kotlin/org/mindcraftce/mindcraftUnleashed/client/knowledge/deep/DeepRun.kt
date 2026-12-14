package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import kotlinx.serialization.Serializable
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Library
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson

const val DEEP = "deep"

fun deepSubject(mod: String, version: String) = "deep research of $mod $version"

@Serializable
data class DeepState(
    val mod: String = "",
    val version: String = "",
    val phase: String = NONE,
    val requestedAt: Long = 0,
    val startedAt: Long = 0,
    val finishedAt: Long = 0,
    val rounds: Int = 0,
    val spentUsd: Double = 0.0,
    val budgetUsd: Double = 0.0,
    val current: String? = null,
    val stop: Boolean = false,
    val log: List<DeepStep> = emptyList(),
    val reason: String? = null,
) {
    val active: Boolean get() = phase == QUEUED || phase == WORKING

    companion object {
        const val NONE = "none"
        const val QUEUED = "queued"
        const val WORKING = "working"
        const val DONE = "done"
        const val BUDGET = "budget"
        const val STOPPED = "stopped"
        const val FAILED = "failed"
        const val MAX_LOG = 200
    }
}

@Serializable
data class DeepStep(val time: Long, val text: String)

@Serializable
data class DeepRequest(val mod: String, val at: Long = 0, val stop: Boolean = false)

@Serializable
data class DeepRequests(val requests: List<DeepRequest> = emptyList())

object DeepRun {
    private fun store(mod: String, version: String) =
        LockedJson("deep/${Library.safe(mod)}/${Library.safe(version)}/state.json", DeepState.serializer()) { DeepState(mod, version) }

    private val requests = LockedJson("deep-requests.json", DeepRequests.serializer()) { DeepRequests() }

    fun read(mod: String, version: String): DeepState = store(mod, version).read()

    fun modify(mod: String, version: String, change: (DeepState) -> DeepState): DeepState =
        store(mod, version).modify { s -> change(s.copy(mod = mod, version = version)).let { it to it } }

    fun log(mod: String, version: String, text: String, now: Long = System.currentTimeMillis()) {
        modify(mod, version) { it.copy(log = (it.log + DeepStep(now, text.take(400))).takeLast(DeepState.MAX_LOG)) }
    }

    fun pickUp(versionOf: (String) -> String?, budgetUsd: Double, now: Long = System.currentTimeMillis()): List<String> {
        val queued = mutableListOf<String>()
        requests.modify { r ->
            val left = r.requests.filter { req ->
                val version = versionOf(req.mod) ?: return@filter true
                modify(req.mod, version) { s ->
                    when {
                        req.stop -> if (s.active) s.copy(stop = true) else s
                        s.active -> s
                        else -> DeepState(req.mod, version, DeepState.QUEUED, requestedAt = req.at.takeIf { it > 0 } ?: now, budgetUsd = budgetUsd)
                            .also { queued += req.mod }
                    }
                }
                false
            }
            r.copy(requests = left) to Unit
        }
        return queued
    }

    data class Group(val label: String, val entries: List<CoverageEntry>)

    // smallest pending system first, then ungrouped entries by kind, capped at max
    fun nextGroup(list: CoverageList, max: Int = 25): Group? {
        val pending = list.entries.filter { it.state == CoverageEntry.PENDING }
        if (pending.isEmpty()) return null
        val systems = list.entries.filter { it.kind == "system" }
        val size = systems.associate { s -> s.id.removePrefix("system:") to list.entries.count { s.id.removePrefix("system:") in it.systems } }
        for (s in systems.sortedWith(compareBy({ size[it.id.removePrefix("system:")] ?: 0 }, { it.id }))) {
            val cls = s.id.removePrefix("system:")
            val members = pending.filter { it.systems.firstOrNull() == cls }
            val self = pending.filter { it.id == s.id }
            if (members.isEmpty() && self.isEmpty()) continue
            return Group("system ${cls.substringAfterLast('.')} ($cls)", (self + members).take(max))
        }
        for (kind in CoverageList.KINDS.drop(1)) {
            val loose = pending.filter { it.kind == kind && it.systems.isEmpty() }
            if (loose.isNotEmpty()) return Group(if (kind == "cross") "working with other mods" else "${kind}s of no system", loose.take(max))
        }
        // members whose system is done but are still pending
        return Group("the rest", pending.take(max))
    }
}
