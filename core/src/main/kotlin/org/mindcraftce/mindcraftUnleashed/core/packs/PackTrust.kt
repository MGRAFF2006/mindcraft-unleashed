package org.mindcraftce.mindcraftUnleashed.core.packs

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class PackManifest(
    val javaAccess: List<String> = emptyList(),
    val defaultTools: Boolean = false,
    val voice: List<String> = emptyList(),
    val capabilities: List<String> = emptyList()
) {
    companion object {
        const val FILE = "pack.json"

        fun read(dir: Path): Result<PackManifest> {
            val f = dir.resolve(FILE)
            if (!f.exists()) return Result.success(PackManifest())
            return runCatching { LenientJson.decodeFromString(serializer(), f.readText()) }
        }
    }
}

@Serializable
data class PackApproval(
    val sha256: String,
    val javaAccess: List<String>,
    val voice: List<String> = emptyList(),
    val allow: List<String> = emptyList(),
    val deny: List<String> = emptyList(),
)

object PackTrust {
    const val FILE = "pack-trust.json"

    private val CORE = listOf(
        "java.", "javax.", "jdk.", "sun.", "com.sun.", "kotlin.", "kotlinx.", "org.graalvm.", "com.oracle.",
        "net.minecraft.", "com.mojang.", "net.neoforged.", "net.fabricmc.", "cpw.", "org.mindcraftce.",
        "baritone.", "org.lwjgl.", "io.netty.", "org.slf4j.", "org.apache.", "com.google.", "it.unimi.",
    )
    private val PREFIX = Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*\\.")

    fun invalidReason(prefix: String): String? = when {
        !prefix.matches(PREFIX) -> "'$prefix' is not a package prefix ending in '.' (like \"com.example.mod.\")"
        CORE.any { prefix.startsWith(it) || it.startsWith(prefix) } -> "'$prefix' would reach the game, the JVM or this mod"
        else -> null
    }

    fun hash(manifest: Path?, scripts: List<Path>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (f in (listOfNotNull(manifest?.takeIf { it.exists() }) + scripts).sortedBy { it.name }) {
            md.update(f.name.toByteArray())
            md.update(0)
            md.update(f.readBytes())
            md.update(0)
        }
        return md.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    data class Decision(val granted: List<String>, val note: String?)

    fun decide(requested: List<String>, approval: PackApproval?, hash: String): Decision {
        if (requested.isEmpty()) return Decision(emptyList(), null)
        val invalid = requested.mapNotNull { invalidReason(it) }
        val valid = requested.filter { invalidReason(it) == null }
        return when {
            approval == null -> Decision(emptyList(), "javaAccess ${valid} requested, not approved (approve it in the dashboard or $FILE)")
            approval.sha256 != hash -> Decision(emptyList(), "javaAccess not granted: the pack changed since it was approved (approve it again)")
            else -> {
                val granted = valid.filter { it in approval.javaAccess }
                val missing = valid - granted.toSet()
                Decision(granted, listOfNotNull(
                    "javaAccess granted: $granted".takeIf { granted.isNotEmpty() },
                    "not approved: $missing".takeIf { missing.isNotEmpty() },
                    invalid.joinToString("; ").takeIf { it.isNotEmpty() },
                ).joinToString("; "))
            }
        }.let { d -> if (invalid.isNotEmpty() && approval == null) d.copy(note = d.note + "; " + invalid.joinToString("; ")) else d }
    }

    // bot layers aren't pinned to a hash
    fun decideByPrefix(requested: List<String>, approval: PackApproval?): Decision {
        if (requested.isEmpty()) return Decision(emptyList(), null)
        val valid = requested.filter { invalidReason(it) == null }
        val invalid = requested.mapNotNull { invalidReason(it) }
        val granted = valid.filter { approval != null && it in approval.javaAccess }
        val missing = valid - granted.toSet()
        return Decision(granted, listOfNotNull(
            "javaAccess granted: $granted".takeIf { granted.isNotEmpty() },
            "javaAccess $missing requested, waiting for approval".takeIf { missing.isNotEmpty() },
            invalid.joinToString("; ").takeIf { it.isNotEmpty() },
        ).joinToString("; ").ifEmpty { null })
    }

    fun decideVoiceByPrefix(requested: List<String>, approval: PackApproval?): Decision {
        val valid = requested.filter { it in VOICE_GRANTS }.distinct()
        if (valid.isEmpty()) return Decision(emptyList(), null)
        val granted = valid.filter { approval != null && it in approval.voice }
        return Decision(granted, (valid - granted.toSet()).takeIf { it.isNotEmpty() }?.let { "voice $it requested, waiting for approval" })
    }

    // prefixes present in own jars/dirs and absent from all others
    fun ownPrefixes(wanted: List<String>, own: List<Path>, others: List<Path>): List<String> = wanted.distinct().filter { prefix ->
        if (invalidReason(prefix) != null) return@filter false
        val dir = prefix.trimEnd('.').replace('.', '/')
        fun has(root: Path) = runCatching { Files.isDirectory(root.resolve(dir)) }.getOrDefault(false)
        own.any { root ->
            has(root) && runCatching { Files.walk(root.resolve(dir)).use { s -> s.anyMatch { it.toString().endsWith(".class") } } }.getOrDefault(false)
        } && others.none(::has)
    }

    val VOICE_GRANTS = setOf("listen", "speak")

    fun decideVoice(requested: List<String>, approval: PackApproval?, hash: String): Decision {
        val valid = requested.filter { it in VOICE_GRANTS }.distinct()
        if (valid.isEmpty()) return Decision(emptyList(), null)
        return when {
            approval == null -> Decision(emptyList(), "voice $valid requested, not approved (approve it in the dashboard or $FILE)")
            approval.sha256 != hash -> Decision(emptyList(), "voice not granted: the pack changed since it was approved (approve it again)")
            else -> valid.filter { it in approval.voice }.let { Decision(it, "voice granted: $it".takeIf { _ -> it.isNotEmpty() }) }
        }
    }

    private val serializer = MapSerializer(String.serializer(), PackApproval.serializer())

    fun read(dataDir: Path): Map<String, PackApproval> {
        val f = dataDir.resolve(FILE)
        if (!f.exists()) return emptyMap()
        return runCatching { LenientJson.decodeFromString(serializer, f.readText()) }.getOrDefault(emptyMap())
    }

    fun write(dataDir: Path, approvals: Map<String, PackApproval>) {
        dataDir.createDirectories()
        dataDir.resolve(FILE).writeText(FileJson.encodeToString(serializer, approvals))
    }
}
