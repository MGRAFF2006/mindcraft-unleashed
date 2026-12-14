package org.mindcraftce.mindcraftUnleashed.client.persistence

import kotlinx.serialization.builtins.ListSerializer
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.slf4j.LoggerFactory
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class SavedActionStore(
    private val fileProvider: () -> Path,
    private val registerTool: (SavedActionTool) -> Unit = ToolRegistry::register
) {
    constructor(agent: Agent) : this({ agent.dataDir.resolve("saved-actions.json") })

    private val logger = LoggerFactory.getLogger("MindcraftSavedActions")
    private val actions = LinkedHashMap<String, SavedActionData>()
    private val serializer = ListSerializer(SavedActionData.serializer())
    private val ioLock = Any()

    private val file: Path
        get() = fileProvider()

    @Synchronized fun has(name: String): Boolean = actions.containsKey(name)

    @Synchronized fun get(name: String): SavedActionData? = actions[name]

    @Synchronized fun list(): List<SavedActionData> = actions.values.toList()

    @Synchronized fun degraded(): List<SavedActionData> = actions.values.filter { it.isDegraded }

    @Synchronized fun loadAndRegister() {
        actions.clear()
        if (file.exists()) {
            try {
                FileJson.decodeFromString(serializer, file.readText()).forEach { actions[it.name] = it }
                logger.info("Loaded ${actions.size} saved action(s)")
            } catch (e: Exception) {
                logger.error("Failed to load saved actions", e)
            }
        }
        actions.values.forEach { registerTool(SavedActionTool(it)) }
    }

    fun save(data: SavedActionData) {
        val snapshot = synchronized(this) {
            actions[data.name] = data
            actions.values.toList()
        }
        registerTool(SavedActionTool(data))
        persistSnapshot(snapshot)
    }

    fun remove(name: String): Boolean {
        val snapshot = synchronized(this) {
            if (actions.remove(name) == null) return false
            actions.values.toList()
        }
        persistSnapshot(snapshot)
        return true
    }

    fun recordOutcome(
        name: String,
        succeeded: Boolean,
        error: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SavedActionData? {
        val pair = synchronized(this) {
            val current = actions[name] ?: return null
            val updated = applyOutcome(current, succeeded, error, nowMs)
            actions[name] = updated
            updated to actions.values.toList()
        }
        val (updated, snapshot) = pair
        registerTool(SavedActionTool(updated))
        persistSnapshot(snapshot)
        return updated
    }

    @Synchronized fun search(query: String, modFilter: String? = null): List<SavedActionData> {
        val wantedMod = normalizeMod(modFilter)
        val pool = if (wantedMod != null) {
            actions.values.filter { normalizeMod(it.mod) == wantedMod }
        } else {
            actions.values.toList()
        }
        val trimmedQuery = query.trim().lowercase(Locale.ROOT)
        val tokens = trimmedQuery.split(TOKEN_SPLIT).filter { it.isNotBlank() }.distinct()
        if (tokens.isEmpty()) {
            return pool.sortedWith(
                compareBy<SavedActionData> { it.isDegraded }
                    .thenByDescending { it.successCount }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
        }

        val scored = pool.mapNotNull { skill ->
            val score = scoreSkill(skill, trimmedQuery, tokens)
            if (score <= 0) null else skill to score
        }

        return scored.sortedWith(
            compareByDescending<Pair<SavedActionData, Int>> { it.second }
                .thenBy { it.first.isDegraded }
                .thenByDescending { it.first.successCount }
                .thenBy { it.first.name.lowercase(Locale.ROOT) }
        ).map { it.first }
    }

    private fun persistSnapshot(snapshot: List<SavedActionData>) {
        synchronized(ioLock) {
            try {
                val target = file
                target.parent?.createDirectories()
                val tmp = target.resolveSibling("${target.fileName}.tmp")
                tmp.writeText(FileJson.encodeToString(serializer, snapshot))
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (e: Exception) {
                logger.error("Failed to persist saved actions", e)
            }
        }
    }

    companion object {
        private val TOKEN_SPLIT = Regex("""[\s,]+""")

        internal fun applyOutcome(
            current: SavedActionData,
            succeeded: Boolean,
            error: String? = null,
            nowMs: Long = System.currentTimeMillis()
        ): SavedActionData = if (succeeded) {
            current.copy(
                successCount = current.successCount + 1,
                consecutiveFailures = 0,
                lastError = null,
                lastUsedAt = nowMs
            )
        } else {
            val cleanedErr = error?.replace('\n', ' ')?.trim()?.take(200)?.takeIf { it.isNotEmpty() }
            current.copy(
                failCount = current.failCount + 1,
                consecutiveFailures = current.consecutiveFailures + 1,
                lastError = cleanedErr ?: current.lastError,
                lastUsedAt = nowMs
            )
        }

        private fun normalizeMod(raw: String?): String? =
            raw?.trim()?.lowercase(Locale.ROOT)?.removeSuffix(ModPack.AUTO_SUFFIX)?.takeIf { it.isNotEmpty() }

        internal fun scoreSkill(skill: SavedActionData, queryLower: String, tokens: List<String>): Int {
            val nameLower = skill.name.lowercase(Locale.ROOT)
            val descLower = skill.description.lowercase(Locale.ROOT)
            val modLower = normalizeMod(skill.mod)
            val tagsLower = skill.tags.map { it.lowercase(Locale.ROOT) }
            val paramNames = skill.parameters.map { it.name.lowercase(Locale.ROOT) }
            val paramDescs = skill.parameters.map { it.description.lowercase(Locale.ROOT) }

            var score = 0
            val directName = nameLower == queryLower || tokens.any { it == nameLower }
            if (nameLower == queryLower) score += 100

            var matchedTokens = 0
            for (t in tokens) {
                var tokenScore = 0
                if (nameLower == t) tokenScore += 45
                else if (t in nameLower) tokenScore += 24
                if (tagsLower.any { it == t }) tokenScore += 28
                else if (tagsLower.any { t in it }) tokenScore += 15
                if (modLower != null && (modLower == t || t in modLower)) tokenScore += 18
                if (paramNames.any { it == t || t in it }) tokenScore += 12
                if (t in descLower) tokenScore += 8
                if (paramDescs.any { t in it }) tokenScore += 4
                if (tokenScore > 0) {
                    matchedTokens++
                    score += tokenScore
                }
            }
            if (matchedTokens == 0) return 0
            if (matchedTokens == tokens.size && tokens.size > 1) score += 20
            if (skill.isDegraded && !directName) {
                score = (score - 12).coerceAtLeast(1)
            }
            return score
        }
    }
}
