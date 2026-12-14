package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = ProactivenessSerializer::class)
enum class Proactiveness(
    val wire: String,
    val baseIdleMs: Long,
    val maxIdleMs: Long,
    val emptyServerMinIdleMs: Long,
    val guidance: String
) {
    PASSIVE(
        wire = "passive",
        baseIdleMs = Long.MAX_VALUE,
        maxIdleMs = Long.MAX_VALUE,
        emptyServerMinIdleMs = Long.MAX_VALUE,
        guidance = "Reactive only: execute explicit player instructions and urgent survival reflexes; do not start unprompted prep, base building, or self-goals."
    ),
    BALANCED(
        wire = "balanced",
        baseIdleMs = 90_000L,
        maxIdleMs = 15 * 60_000L,
        emptyServerMinIdleMs = 30 * 60_000L,
        guidance = "Thoughtful survival sense: prep clear prerequisites before long tasks (food, tools, return waypoint), bank loot when bags get crowded at home, and take light idle initiative when helpful."
    ),
    PROACTIVE(
        wire = "proactive",
        baseIdleMs = 45_000L,
        maxIdleMs = 10 * 60_000L,
        emptyServerMinIdleMs = 15 * 60_000L,
        guidance = "Forward-looking player: anticipate upcoming needs (food, fuel, torches, spare gear, return routes), establish/maintain a home base and chests when chill, and handle sensible upkeep when idle."
    ),
    AUTONOMOUS(
        wire = "autonomous",
        baseIdleMs = 25_000L,
        maxIdleMs = 5 * 60_000L,
        emptyServerMinIdleMs = 10 * 60_000L,
        guidance = "Self-directed survivalist: proactively drive progression, establish/upgrade or relocate bases, organize storage, prepare expeditions, and pursue useful projects without waiting to be told (while still obeying player orders immediately)."
    );

    val allowsIdleInitiative: Boolean get() = this != PASSIVE

    val anticipatesUpkeep: Boolean get() = this == PROACTIVE || this == AUTONOMOUS

    companion object {
        fun parse(value: String?): Proactiveness? {
            val trimmed = value?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) || it.wire.equals(trimmed, ignoreCase = true)
            }
        }
    }
}

object ProactivenessSerializer : KSerializer<Proactiveness> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Proactiveness", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Proactiveness) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): Proactiveness {
        val raw = decoder.decodeString()
        return Proactiveness.parse(raw)
            ?: throw SerializationException("Unknown proactiveness '$raw' (expected passive, balanced, proactive, or autonomous)")
    }
}
