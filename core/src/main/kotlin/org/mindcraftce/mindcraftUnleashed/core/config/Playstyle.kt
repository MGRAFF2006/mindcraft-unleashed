package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = PlaystyleSerializer::class)
enum class Playstyle(val wire: String, val label: String, val guidance: String) {
    CHILL(
        wire = "chill",
        label = "chill (settled)",
        guidance = "Play like a settled survival player: maintain a home base with a respawn bed, crafting/smelting stations, and chests; bank excess loot/valuables; keep an intentional adventure kit; plan return routes before wandering far and pack up multi-trip loads when moving base."
    ),
    EXPEDITION(
        wire = "expedition",
        label = "expedition (away from base)",
        guidance = "You have a home base and are out on a mission: travel with a prepared kit and free bag space, remember your return route/portals, avoid building a redundant permanent base or carelessly overwriting your home respawn bed, and head home to bank loot when bags fill or the mission wraps."
    ),
    AGGRESSIVE(
        wire = "aggressive",
        label = "aggressive (nomadic/rush)",
        guidance = "Play fast and nomadic: push straight toward the objective, live lean out of inventory, skip building permanent bases or organizing chests, drop non-essential clutter if bags fill, and stay mobile rather than nesting."
    );

    companion object {
        fun parse(value: String?): Playstyle? {
            val trimmed = value?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) || it.wire.equals(trimmed, ignoreCase = true)
            }
        }
    }
}

@Serializable(with = PlaystylePreferenceSerializer::class)
enum class PlaystylePreference(val wire: String) {
    AUTO("auto"),
    CHILL("chill"),
    EXPEDITION("expedition"),
    AGGRESSIVE("aggressive");

    fun fixedPosture(): Playstyle? = when (this) {
        AUTO -> null
        CHILL -> Playstyle.CHILL
        EXPEDITION -> Playstyle.EXPEDITION
        AGGRESSIVE -> Playstyle.AGGRESSIVE
    }

    companion object {
        fun parse(value: String?): PlaystylePreference? {
            val trimmed = value?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) || it.wire.equals(trimmed, ignoreCase = true)
            }
        }
    }
}

@Serializable
data class PlaystyleSnapshot(
    val posture: Playstyle = Playstyle.CHILL,
    val source: String = "default",
    val reason: String = "",
    val updatedAtMs: Long = 0L
)

class PlaystyleState(initial: Playstyle = Playstyle.CHILL) {
    private var snapshot = PlaystyleSnapshot(posture = initial)

    @Synchronized
    fun current(preference: PlaystylePreference = PlaystylePreference.AUTO): Playstyle =
        preference.fixedPosture() ?: snapshot.posture

    @Synchronized
    fun snapshot(preference: PlaystylePreference = PlaystylePreference.AUTO): PlaystyleSnapshot {
        val fixed = preference.fixedPosture()
        return if (fixed != null) {
            PlaystyleSnapshot(fixed, source = "config", reason = "pinned by config", updatedAtMs = snapshot.updatedAtMs)
        } else {
            snapshot
        }
    }

    @Synchronized
    fun set(posture: Playstyle, source: String, reason: String = "", nowMs: Long = System.currentTimeMillis()): PlaystyleSnapshot {
        val cleanSource = source.trim().ifEmpty { "brain" }
        val cleanReason = reason.replace(Regex("\\s+"), " ").trim().take(180)
        snapshot = PlaystyleSnapshot(posture, cleanSource, cleanReason, nowMs)
        return snapshot
    }

    @Synchronized
    fun applyInferred(
        text: String,
        preference: PlaystylePreference,
        hasHome: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): PlaystyleSnapshot? {
        if (preference != PlaystylePreference.AUTO) return null
        val inferred = PlaystyleInference.infer(text, hasHome, snapshot.posture) ?: return null
        if (inferred.posture == snapshot.posture && snapshot.source == "brain") return null
        snapshot = inferred.copy(updatedAtMs = nowMs)
        return snapshot
    }

    @Synchronized
    fun restore(saved: PlaystyleSnapshot) {
        snapshot = saved
    }

    @Synchronized
    fun reset(defaultPosture: Playstyle = Playstyle.CHILL) {
        snapshot = PlaystyleSnapshot(posture = defaultPosture)
    }
}

object PlaystyleInference {
    private val AGGRESSIVE_PATTERNS = listOf(
        Regex("\\bspeed\\s*run\\b"),
        Regex("\\bbeat\\s+(?:the\\s+)?(?:game|minecraft|ender\\s+dragon|dragon)\\b"),
        Regex("\\bkill\\s+(?:the\\s+)?(?:ender\\s+dragon|dragon|wither|warden|elder\\s+guardian)\\b"),
        Regex("\\b(?:rush|blitz|no\\s+base|nomad(?:ic)?|dont\\s+build\\s+a?\\s*base|don't\\s+build\\s+a?\\s*base|skip\\s+base|play\\s+aggressive(?:ly)?)\\b"),
        Regex("\\b(?:pvp|manhunt|speedrun)\\b")
    )

    private val CHILL_PATTERNS = listOf(
        Regex("\\b(?:build|make|upgrade|expand|decorate|move|relocate)\\s+(?:a\\s+|our\\s+|my\\s+|the\\s+)?(?:base|house|home|cabin|cottage|camp|storage\\s+room|farm|village)\\b"),
        Regex("\\b(?:settle\\s+down|call\\s+home|organize\\s+(?:chests?|storage)|stash|unpack|chill|cozy|relaxed|homestead|long[-\\s]?term\\s+survival)\\b"),
        Regex("\\b(?:move|relocate)\\s+(?:all\\s+)?(?:my|our|your)?\\s*(?:stuff|items|chests|base|home)\\b")
    )

    private val EXPEDITION_PATTERNS = listOf(
        Regex("\\b(?:go\\s+to\\s+the\\s+nether|nether\\s+(?:trip|run|fortress)|bastion|stronghold|end\\s+city|ancient\\s+city|ocean\\s+monument|woodland\\s+mansion|trial\\s+chamber)\\b"),
        Regex("\\b(?:mining\\s+trip|cave\\s+run|go\\s+exploring|explore\\s+(?:far|north|south|east|west)|expedition|raid\\s+a?\\s*(?:fortress|bastion|outpost|monument))\\b"),
        Regex("\\b(?:come\\s+back\\s+home|bring\\s+(?:it|them|loot)\\s+back\\s+home|head\\s+out\\s+for)\\b")
    )

    fun infer(text: String, hasHome: Boolean, current: Playstyle): PlaystyleSnapshot? {
        val lower = text.lowercase().trim()
        if (lower.isEmpty()) return null
        if (AGGRESSIVE_PATTERNS.any { it.containsMatchIn(lower) }) {
            return PlaystyleSnapshot(Playstyle.AGGRESSIVE, source = "inferred", reason = "fast/combat-focused objective")
        }
        if (CHILL_PATTERNS.any { it.containsMatchIn(lower) }) {
            return PlaystyleSnapshot(Playstyle.CHILL, source = "inferred", reason = "base/storage/settled objective")
        }
        if (EXPEDITION_PATTERNS.any { it.containsMatchIn(lower) }) {
            val posture = if (hasHome || current != Playstyle.AGGRESSIVE) Playstyle.EXPEDITION else Playstyle.AGGRESSIVE
            return PlaystyleSnapshot(posture, source = "inferred", reason = "away-from-base expedition objective")
        }
        return null
    }
}

object PlaystyleSerializer : KSerializer<Playstyle> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Playstyle", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Playstyle) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): Playstyle {
        val raw = decoder.decodeString()
        return Playstyle.parse(raw)
            ?: throw SerializationException("Unknown playstyle '$raw' (expected chill, expedition, or aggressive)")
    }
}

object PlaystylePreferenceSerializer : KSerializer<PlaystylePreference> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("PlaystylePreference", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: PlaystylePreference) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): PlaystylePreference {
        val raw = decoder.decodeString()
        return PlaystylePreference.parse(raw)
            ?: throw SerializationException("Unknown playstylePreference '$raw' (expected auto, chill, expedition, or aggressive)")
    }
}
