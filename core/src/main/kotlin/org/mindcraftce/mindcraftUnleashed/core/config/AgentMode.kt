package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = AgentModeSerializer::class)
enum class AgentMode(val wire: String) {
    HELPER("helper"),
    RP("rp");

    companion object {
        fun parse(value: String?): AgentMode? {
            val trimmed = value?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            return entries.firstOrNull {
                it.name.equals(trimmed, ignoreCase = true) || it.wire.equals(trimmed, ignoreCase = true)
            }
        }
    }
}

object AgentModeSerializer : KSerializer<AgentMode> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("AgentMode", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: AgentMode) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): AgentMode {
        val raw = decoder.decodeString()
        return AgentMode.parse(raw)
            ?: throw SerializationException("Unknown agentMode '$raw' (expected helper or rp)")
    }
}
