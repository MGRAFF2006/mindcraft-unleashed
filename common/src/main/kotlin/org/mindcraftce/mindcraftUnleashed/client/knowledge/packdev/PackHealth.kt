package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Gaps
import org.mindcraftce.mindcraftUnleashed.client.knowledge.Inbox
import org.mindcraftce.mindcraftUnleashed.client.knowledge.LockedJson
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes

@Serializable
data class FileHealth(
    val calls: Int = 0,
    val errors: Int = 0,
    val recent: List<Boolean> = emptyList(),
    val lastErrors: List<String> = emptyList(),
)

// per-file script error rates, rolls back bot layer files when they regress
object PackHealth {
    const val WINDOW = 10
    const val MIN_ERRORS = 3
    private val store = LockedJson("health.json", MapSerializer(String.serializer(), FileHealth.serializer())) { emptyMap() }

    data class Rollback(val mod: String, val file: String, val version: Int)

    fun hash(bytes: ByteArray?): String {
        if (bytes == null) return "none"
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .take(6)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private fun key(mod: String, file: String, hash: String) = "$mod/$file@$hash"

    fun get(mod: String, file: String, hash: String): FileHealth? = store.read()[key(mod, file, hash)]

    fun record(mod: String, file: String, error: String?, bot: String): Rollback? {
        val live = PackLayers.live(mod).resolve(file)
        if (!live.isRegularFile()) return null
        val hash = hash(live.readBytes())
        val now = store.modify { all ->
            val k = key(mod, file, hash)
            val h = all[k] ?: FileHealth()
            val next = h.copy(
                calls = h.calls + 1,
                errors = h.errors + if (error != null) 1 else 0,
                recent = (h.recent + (error != null)).takeLast(WINDOW),
                lastErrors = if (error != null) (h.lastErrors + error.take(300)).takeLast(MIN_ERRORS) else h.lastErrors,
            )
            (all + (k to next)) to next
        }
        val previous = PackLayers.previousContent(mod, file)?.let { get(mod, file, hash(it)) }
        if (error == null || !shouldRollBack(now, previous)) return null
        val reason = "health: ${now.recent.count { it }} of the last ${now.recent.size} calls failed in the script (${now.lastErrors.lastOrNull().orEmpty().take(120)})"
        val version = PackLayers.rollbackFile(mod, file, reason) ?: return null
        val gap = Gaps.record(mod, "regression", "file $file", bot, now.lastErrors.joinToString("\n"))
        Inbox.post("rollback", mod, "$file@$hash", "Rolled back $mod's $file (v$version)", reason, gap = gap.id, version = version, data = mapOf("file" to file))
        return Rollback(mod, file, version)
    }

    fun shouldRollBack(current: FileHealth, previous: FileHealth?): Boolean {
        val errors = current.recent.count { it }
        if (errors < MIN_ERRORS) return false
        val rate = errors.toDouble() / current.recent.size
        val before = previous?.recent?.takeIf { it.isNotEmpty() }?.let { r -> r.count { it }.toDouble() / r.size } ?: 0.0
        return rate > before
    }
}
