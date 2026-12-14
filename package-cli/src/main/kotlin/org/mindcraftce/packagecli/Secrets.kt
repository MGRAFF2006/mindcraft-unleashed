package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object Secrets {
    private val SECRET_NAME = Regex("(?i)(key|token|secret|passw|credential|auth)")
    private val SCRUB = listOf(
        Regex("(?i)(--accessToken|(?:access|refresh)_?token\\s*[=:])\\s*\\S+") to "$1 ***",
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{8,}") to "$1***",
        Regex("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]*") to "***",
        Regex("\\bsk-[A-Za-z0-9_-]{16,}") to "sk-***",
        Regex("\\bandy_(?:bot_)?[A-Za-z0-9_-]{12,}") to "andy_***",
    )

    fun isSecretName(name: String) = SECRET_NAME.containsMatchIn(name)

    fun envView(env: Map<String, String>): JsonArray = buildJsonArray {
        env.forEach { (k, v) ->
            add(buildJsonObject {
                put("name", k)
                val secret = isSecretName(k)
                put("secret", secret)
                put("set", v.isNotEmpty())
                put("value", if (secret) null else v)
            })
        }
    }

    fun maskConfig(config: JsonElement): JsonElement = when (config) {
        is JsonObject -> JsonObject(config.mapValues { (k, v) ->
            if (isSecretName(k) && v is JsonPrimitive && v.isString && v.content.isNotEmpty() && !EnvRefs.isReference(v.content)) JsonPrimitive("***")
            else maskConfig(v)
        })
        is JsonArray -> JsonArray(config.map(::maskConfig))
        else -> config
    }

    fun scrub(line: String): String = SCRUB.fold(line) { s, (re, with) -> re.replace(s, with) }
}
