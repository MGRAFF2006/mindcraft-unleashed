package org.mindcraftce.mindcraftUnleashed.core.agent

import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import java.util.Locale

data class EscalationRecommendation(
    val modelId: String,
    val reason: String,
    val scoreDelta: Int
)

class ModelRouter(
    private val selection: ModelSelectionConfig,
    private val fallbackConfig: LlmConfig,
    private val fallbackClient: LlmClient,
    private val create: (LlmConfig) -> LlmClient
) {
    private data class Endpoint(val id: String, val config: LlmConfig, val client: LlmClient, val choice: ModelChoiceConfig)
    private data class FailureRecord(
        val consecutiveFailures: Int,
        val lastFailedModelId: String?,
        val failedModelIds: Set<String>,
        val lastFailedAtMs: Long
    )

    private val endpoints: Map<String, Endpoint> = buildMap {
        if (!selection.enabled) return@buildMap
        for (choice in selection.models) {
            val id = choice.id.trim()
            if (!choice.enabled || id.isBlank() || id in this) continue
            put(id, Endpoint(id, choice.llm, create(choice.llm), choice))
        }
    }

    private val failures = LinkedHashMap<String, FailureRecord>()

    private fun active(): Boolean = selection.enabled && endpoints.isNotEmpty()

    private fun defaultId(): String? {
        if (!active()) return null
        val configured = selection.defaultTaskModel.trim()
        if (configured.isNotBlank() && configured in endpoints) return configured
        return endpoints.keys.firstOrNull()
    }

    fun normalize(requested: String?): Pair<String?, String?> {
        val requestedId = requested?.trim()?.takeIf { it.isNotBlank() }
        if (!selection.enabled) {
            val warning = requestedId?.let {
                "model selection is disabled; using the configured Task model instead of '$it'."
            }
            return null to warning
        }
        if (endpoints.isEmpty()) {
            val warning = requestedId?.let {
                "model selection has no enabled models; using the configured Task model instead of '$it'."
            }
            return null to warning
        }
        if (requestedId != null && requestedId in endpoints) return requestedId to null
        val configured = selection.defaultTaskModel.trim()
        val fallback = configured.takeIf { it in endpoints } ?: endpoints.keys.first()
        if (requestedId != null) {
            val available = endpoints.keys.joinToString(", ")
            return fallback to "unknown task model '$requestedId'; using '$fallback'. Available models: $available."
        }

        val warning = if (configured.isNotBlank() && configured !in endpoints) {
            "default task model '$configured' is not enabled/configured; using '$fallback'."
        } else null
        return fallback to warning
    }

    fun recommendEscalation(
        currentModelId: String?,
        failureReason: String? = null,
        excludeModelIds: Set<String> = emptySet()
    ): EscalationRecommendation? {
        if (!active() || endpoints.size < 2) return null
        val currentId = currentModelId?.trim()?.takeIf { it in endpoints } ?: defaultId() ?: return null
        val current = endpoints[currentId] ?: return null
        val codingTrouble = isCodingOrModTrouble(failureReason)
        val hasCapabilityKeys = endpoints.values.any { ep -> ep.choice.scores.keys.any { !isCostOrSpeedKey(it) } }
        // cost and speed scores don't count as capability
        if (!hasCapabilityKeys) return null

        val currentScore = capabilityScore(current.choice.scores, codingTrouble)
        // never downgrade below a model that already failed
        val floorScore = excludeModelIds
            .mapNotNull { endpoints[it]?.let { ep -> capabilityScore(ep.choice.scores, codingTrouble) } }
            .fold(currentScore, ::maxOf)
        var best: Endpoint? = null
        var bestScore = floorScore
        for (candidate in endpoints.values) {
            if (candidate.id == currentId || candidate.id in excludeModelIds) continue
            val score = capabilityScore(candidate.choice.scores, codingTrouble)
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        val winner = best ?: return null
        val delta = bestScore - currentScore
        val context = if (codingTrouble) " for scripting/mod recovery" else ""
        val reason = "stronger capability (+$delta over '$currentId', ${winner.config.provider}/${winner.config.model})$context"
        return EscalationRecommendation(winner.id, reason, delta)
    }

    fun isStrongerThan(candidateId: String?, baselineId: String?, failureReason: String? = null): Boolean {
        if (!active()) return false
        val cId = candidateId?.trim()?.takeIf { it in endpoints } ?: defaultId() ?: return false
        val bId = baselineId?.trim()?.takeIf { it in endpoints } ?: defaultId() ?: return false
        if (cId == bId) return false
        val hasCapabilityKeys = endpoints.values.any { ep -> ep.choice.scores.keys.any { !isCostOrSpeedKey(it) } }
        if (!hasCapabilityKeys) return false
        val codingTrouble = isCodingOrModTrouble(failureReason)
        val cScore = capabilityScore(endpoints[cId]!!.choice.scores, codingTrouble)
        val bScore = capabilityScore(endpoints[bId]!!.choice.scores, codingTrouble)
        return cScore > bScore
    }

    @Synchronized
    fun recordOutcome(objective: String, modelId: String?, succeeded: Boolean) {
        val key = objectiveKey(objective)
        if (key.isEmpty()) return
        if (succeeded) {
            failures.remove(key)
            return
        }
        val now = System.currentTimeMillis()
        val prev = failures.remove(key)?.takeIf { now - it.lastFailedAtMs <= FAILURE_TTL_MS }
        val effectiveModel = modelId?.trim()?.takeIf { it.isNotEmpty() } ?: defaultId()
        val failedSet = buildSet {
            prev?.failedModelIds?.let(::addAll)
            effectiveModel?.let(::add)
        }
        failures[key] = FailureRecord(
            consecutiveFailures = (prev?.consecutiveFailures ?: 0) + 1,
            lastFailedModelId = effectiveModel,
            failedModelIds = failedSet,
            lastFailedAtMs = now
        )
        while (failures.size > MAX_TRACKED_OBJECTIVES) {
            val eldest = failures.entries.iterator().next().key
            failures.remove(eldest)
        }
    }

    private fun freshRecordLocked(objective: String): FailureRecord? {
        val key = objectiveKey(objective)
        val rec = failures[key] ?: return null
        if (System.currentTimeMillis() - rec.lastFailedAtMs > FAILURE_TTL_MS) {
            failures.remove(key)
            return null
        }
        return rec
    }

    @Synchronized
    fun consecutiveFailures(objective: String): Int =
        freshRecordLocked(objective)?.consecutiveFailures ?: 0

    @Synchronized
    fun lastFailedModelId(objective: String): String? =
        freshRecordLocked(objective)?.lastFailedModelId

    @Synchronized
    fun failedModelIds(objective: String): Set<String> =
        freshRecordLocked(objective)?.failedModelIds ?: emptySet()

    @Synchronized
    fun strongestFailedModelId(objective: String, failureReason: String? = null): String? {
        val failed = freshRecordLocked(objective)?.failedModelIds.orEmpty()
        if (failed.isEmpty()) return null
        val codingTrouble = isCodingOrModTrouble(failureReason)
        return failed.filter { it in endpoints }
            .maxByOrNull { capabilityScore(endpoints[it]!!.choice.scores, codingTrouble) }
            ?: freshRecordLocked(objective)?.lastFailedModelId
    }

    @Synchronized
    fun reset() {
        failures.clear()
    }

    private fun endpointFor(directive: TaskDirective?): Endpoint? {
        if (directive == null || !active()) return null
        val id = directive.modelId ?: defaultId()
        return id?.let { endpoints[it] }
    }

    fun configFor(directive: TaskDirective?): LlmConfig =
        endpointFor(directive)?.config ?: fallbackConfig

    fun clientFor(directive: TaskDirective?): LlmClient =
        endpointFor(directive)?.client ?: fallbackClient

    fun labelFor(directive: TaskDirective?): String {
        val endpoint = endpointFor(directive)
        val cfg = endpoint?.config ?: fallbackConfig
        return endpoint?.let { "${it.id} (${cfg.provider}/${cfg.model})" } ?: "${cfg.provider}/${cfg.model}"
    }

    fun availableIds(): List<String> = endpoints.keys.toList()

    companion object {
        private const val MAX_TRACKED_OBJECTIVES = 32
        private const val FAILURE_TTL_MS = 20 * 60_000L
        private val NON_ALNUM = Regex("[^a-z0-9]+")
        private val COST_SPEED_KEYS = listOf("cost", "price", "cheap", "speed", "fast", "latency")
        private val HIGH_WEIGHT_KEYS = listOf("intel", "reason", "knowledge", "smart")
        private val CODE_KEYS = listOf("code", "script")
        private val CODING_HINT_REGEX = Regex(
            """\b(script|scripting|code|coding|javascript|syntax|compile|typeerror|referenceerror|mod|modded|mods|pack|machine|network|skill)\b"""
        )

        private fun objectiveKey(objective: String): String =
            objective.lowercase(Locale.ROOT).replace(NON_ALNUM, " ").trim()

        internal fun isCostOrSpeedKey(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return COST_SPEED_KEYS.any { it in lower }
        }

        private fun isCodingOrModTrouble(reason: String?): Boolean {
            val lower = reason?.lowercase(Locale.ROOT) ?: return false
            return CODING_HINT_REGEX.containsMatchIn(lower)
        }

        internal fun capabilityScore(
            scores: Map<String, Int>,
            codingTrouble: Boolean
        ): Int {
            if (scores.isEmpty()) return 0
            var total = 0
            for ((key, value) in scores) {
                val lower = key.lowercase(Locale.ROOT)
                if (isCostOrSpeedKey(lower)) continue
                val weight = when {
                    HIGH_WEIGHT_KEYS.any { it in lower } -> 2
                    CODE_KEYS.any { it in lower } -> if (codingTrouble) 2 else 1
                    else -> 1
                }
                total += value * weight
            }
            return total
        }

        internal fun efficiencyScore(scores: Map<String, Int>): Int {
            if (scores.isEmpty()) return 0
            var total = 0
            for ((key, value) in scores) {
                if (isCostOrSpeedKey(key)) total += value * 2
            }
            return total
        }

        internal fun scoreKey(scores: Map<String, Int>, vararg substrings: String): Int {
            var total = 0
            for ((key, value) in scores) {
                val lower = key.lowercase(Locale.ROOT)
                if (substrings.any { it in lower }) total += value
            }
            return total
        }
    }
}

enum class ModelDemand {
    LIGHT,
    BALANCED,
    FULL,
    SOCIAL,
    CREATIVE,
    REFLECT
}

class RoleModelRouter(
    private val selection: ModelSelectionConfig,
    private val fallbackConfig: LlmConfig,
    private val fallbackClient: LlmClient,
    private val create: (LlmConfig) -> LlmClient
) {
    private data class Endpoint(
        val id: String,
        val config: LlmConfig,
        val client: LlmClient,
        val choice: ModelChoiceConfig
    )

    private val endpoints: Map<String, Endpoint> = buildMap {
        if (!selection.enabled) return@buildMap
        for (choice in selection.models) {
            val id = choice.id.trim()
            if (!choice.enabled || id.isBlank() || id in this) continue
            put(id, Endpoint(id, choice.llm, create(choice.llm), choice))
        }
    }

    fun active(): Boolean = selection.enabled && endpoints.isNotEmpty()

    fun hasMultiple(): Boolean = selection.enabled && endpoints.size >= 2

    fun availableIds(): List<String> = endpoints.keys.toList()

    private fun defaultId(pool: Collection<Endpoint>): String? {
        if (pool.isEmpty()) return null
        val configured = selection.defaultTaskModel.trim()
        if (configured.isNotBlank() && pool.any { it.id == configured }) return configured
        return pool.first().id
    }

    private fun selectEndpoint(
        demand: ModelDemand,
        requireVision: Boolean = false,
        excludeIds: Set<String> = emptySet()
    ): Endpoint? {
        if (!active()) return null
        var candidates = endpoints.values.filter { it.id !in excludeIds }
        if (candidates.isEmpty()) return null
        if (requireVision) {
            val visionCapable = candidates.filter { it.config.supportsVision }
            if (visionCapable.isNotEmpty()) candidates = visionCapable
        }
        if (candidates.size == 1) return candidates.first()

        val configuredDefault = selection.defaultTaskModel.trim().takeIf { id -> candidates.any { it.id == id } }
        return when (demand) {
            ModelDemand.LIGHT -> selectLight(candidates, configuredDefault)
            ModelDemand.BALANCED -> configuredDefault?.let { endpoints[it] } ?: selectBalanced(candidates)
            ModelDemand.FULL -> selectFull(candidates, configuredDefault)
            ModelDemand.SOCIAL -> selectSocial(candidates, configuredDefault)
            ModelDemand.CREATIVE -> configuredDefault?.let { endpoints[it] } ?: selectCreative(candidates)
            ModelDemand.REFLECT -> selectReflect(candidates, configuredDefault)
        }
    }

    private fun selectLight(candidates: List<Endpoint>, configuredDefault: String?): Endpoint {
        val hasEfficiency = candidates.any { ModelRouter.efficiencyScore(it.choice.scores) > 0 }
        val hasCapability = candidates.any { ModelRouter.capabilityScore(it.choice.scores, false) > 0 }
        if (!hasEfficiency && !hasCapability) {
            return configuredDefault?.let { endpoints[it] } ?: candidates.first()
        }
        return candidates.maxWith(
            compareBy<Endpoint> { ModelRouter.efficiencyScore(it.choice.scores) }
                // on tie pick the weaker model
                .thenByDescending { ModelRouter.capabilityScore(it.choice.scores, false) }
                .thenBy { if (it.id == configuredDefault) 1 else 0 }
        )
    }

    private fun selectBalanced(candidates: List<Endpoint>): Endpoint =
        candidates.maxWith(
            compareBy<Endpoint> {
                ModelRouter.efficiencyScore(it.choice.scores) + ModelRouter.capabilityScore(it.choice.scores, false)
            }.thenBy { ModelRouter.capabilityScore(it.choice.scores, false) }
        )

    private fun selectFull(candidates: List<Endpoint>, configuredDefault: String?): Endpoint {
        val hasCapability = candidates.any { ModelRouter.capabilityScore(it.choice.scores, false) > 0 }
        if (!hasCapability) {
            return configuredDefault?.let { endpoints[it] } ?: candidates.last()
        }
        return candidates.maxWith(
            compareBy<Endpoint> { ModelRouter.capabilityScore(it.choice.scores, false) }
                .thenBy { ModelRouter.scoreKey(it.choice.scores, "intel", "reason", "knowledge", "smart") }
                .thenBy { if (it.id == configuredDefault) 1 else 0 }
        )
    }

    private fun selectSocial(candidates: List<Endpoint>, configuredDefault: String?): Endpoint {
        val hasRelevant = candidates.any {
            ModelRouter.efficiencyScore(it.choice.scores) > 0 || ModelRouter.scoreKey(it.choice.scores, "creat") > 0
        }
        if (!hasRelevant) return selectLight(candidates, configuredDefault)
        return candidates.maxWith(
            compareBy<Endpoint> {
                ModelRouter.efficiencyScore(it.choice.scores) + ModelRouter.scoreKey(it.choice.scores, "creat") * 2
            }.thenBy { ModelRouter.scoreKey(it.choice.scores, "speed", "fast", "latency") }
                .thenBy { if (it.id == configuredDefault) 1 else 0 }
        )
    }

    private fun selectCreative(candidates: List<Endpoint>): Endpoint =
        candidates.maxWith(
            compareBy<Endpoint> {
                ModelRouter.scoreKey(it.choice.scores, "creat") * 3 + ModelRouter.efficiencyScore(it.choice.scores)
            }.thenBy { ModelRouter.capabilityScore(it.choice.scores, false) }
        )

    private fun selectReflect(candidates: List<Endpoint>, configuredDefault: String?): Endpoint {
        val hasCapability = candidates.any {
            ModelRouter.capabilityScore(it.choice.scores, false) > 0 || ModelRouter.scoreKey(it.choice.scores, "creat") > 0
        }
        if (!hasCapability) return selectFull(candidates, configuredDefault)
        return candidates.maxWith(
            compareBy<Endpoint> {
                ModelRouter.scoreKey(it.choice.scores, "intel", "reason", "knowledge", "smart") * 2 +
                    ModelRouter.scoreKey(it.choice.scores, "creat") * 2
            }.thenBy { ModelRouter.capabilityScore(it.choice.scores, false) }
                .thenBy { if (it.id == configuredDefault) 1 else 0 }
        )
    }

    fun idFor(demand: ModelDemand, requireVision: Boolean = false, excludeIds: Set<String> = emptySet()): String? =
        selectEndpoint(demand, requireVision, excludeIds)?.id

    fun configFor(demand: ModelDemand, requireVision: Boolean = false, excludeIds: Set<String> = emptySet()): LlmConfig =
        selectEndpoint(demand, requireVision, excludeIds)?.config ?: fallbackConfig

    fun clientFor(demand: ModelDemand, requireVision: Boolean = false, excludeIds: Set<String> = emptySet()): LlmClient =
        selectEndpoint(demand, requireVision, excludeIds)?.client ?: fallbackClient

    fun labelFor(demand: ModelDemand, requireVision: Boolean = false, excludeIds: Set<String> = emptySet()): String {
        val ep = selectEndpoint(demand, requireVision, excludeIds)
        val cfg = ep?.config ?: fallbackConfig
        return ep?.let { "${it.id} (${cfg.provider}/${cfg.model})" } ?: "${cfg.provider}/${cfg.model}"
    }
}
