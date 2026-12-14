package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.core.agent.EndedDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ModelRouter
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective

internal object TaskEscalation {
    private const val BLOCKED_HINT_TTL_MS = 5 * 60_000L

    fun similarObjectives(a: String, b: String): Boolean {
        fun tokens(s: String) = s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }.toSet()
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return a.equals(b, ignoreCase = true)
        return ta.intersect(tb).size.toDouble() / maxOf(ta.size, tb.size) >= 0.7
    }

    fun escalationHintFor(
        current: TaskDirective?,
        lastEnded: EndedDirective?,
        repeatedToolWarning: Boolean,
        lastBlockedReason: String?,
        router: ModelRouter,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        val blockedLast = current == null &&
            lastEnded?.outcome == "blocked" &&
            (nowMs - lastEnded.endedAt) <= BLOCKED_HINT_TTL_MS
        val activeModelUpgraded = current != null &&
            router.isStrongerThan(current.modelId, router.lastFailedModelId(current.objective), lastBlockedReason)
        val activeStruggling = current != null && (
            repeatedToolWarning ||
                (router.consecutiveFailures(current.objective) >= 2 && !activeModelUpgraded)
            )
        if (!blockedLast && !activeStruggling) return null
        val objective = current?.objective ?: lastEnded?.directive?.objective.orEmpty()
        val modelInUse = current?.modelId ?: lastEnded?.directive?.modelId
        val failedSet = router.failedModelIds(objective)
        val rec = router.recommendEscalation(modelInUse, lastBlockedReason, excludeModelIds = failedSet) ?: return null
        return "Model escalation hint: consider directTask(..., model=\"${rec.modelId}\") (${rec.reason})."
    }

    fun resolveAutoEscalation(
        autoEscalate: Boolean,
        directive: TaskDirective,
        previous: TaskDirective?,
        previousOutcome: String?,
        lastBlockedReason: String?,
        router: ModelRouter
    ): Pair<TaskDirective, String?> {
        if (!autoEscalate || directive.modelId != null) return directive to null
        val directFailures = router.consecutiveFailures(directive.objective)
        val similarFailed = previous != null &&
            similarObjectives(previous.objective, directive.objective) &&
            (previousOutcome == "blocked" || router.consecutiveFailures(previous.objective) > 0)
        if (directFailures <= 0 && !similarFailed) return directive to null
        val failedSet = buildSet {
            addAll(router.failedModelIds(directive.objective))
            if (similarFailed) {
                addAll(router.failedModelIds(previous.objective))
                previous.modelId?.let(::add)
            }
        }
        val strongestFailed = router.strongestFailedModelId(directive.objective, lastBlockedReason)
            ?: previous?.let { router.strongestFailedModelId(it.objective, lastBlockedReason) ?: it.modelId }
        val rec = router.recommendEscalation(strongestFailed, lastBlockedReason, excludeModelIds = failedSet)
        if (rec != null) {
            val note = "auto-escalated Task model to '${rec.modelId}' after recent failure (${rec.reason})."
            return directive.copy(modelId = rec.modelId) to note
        }
        return if (strongestFailed != null) directive.copy(modelId = strongestFailed) to null else directive to null
    }
}
