package org.mindcraftce.mindcraftUnleashed.core.tools

import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

fun JsonElement.toPrimitiveArg(): Any? = when (this) {
    is JsonPrimitive -> when {
        isString -> content
        content == "true" -> true
        content == "false" -> false
        content.contains('.') -> content.toDoubleOrNull() ?: content
        else -> content.toIntOrNull() ?: content.toLongOrNull() ?: content
    }
    is JsonNull -> null
    else -> toString()
}

fun parseToolArgs(arguments: String): Map<String, Any?> = try {
    LenientJson.parseToJsonElement(arguments).jsonObject.mapValues { it.value.toPrimitiveArg() }
} catch (_: Exception) {
    emptyMap()
}

// lenient, models send numbers and bools as strings sometimes
fun Map<String, Any?>.stringArg(key: String): String? = this[key] as? String

fun Map<String, Any?>.intArg(key: String): Int? = when (val v = this[key]) {
    is Number -> v.toInt()
    is String -> v.trim().let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }
    else -> null
}

fun Map<String, Any?>.doubleArg(key: String): Double? = when (val v = this[key]) {
    is Number -> v.toDouble()
    is String -> v.trim().toDoubleOrNull()
    else -> null
}

fun Map<String, Any?>.boolArg(key: String, default: Boolean = false): Boolean = when (val v = this[key]) {
    is Boolean -> v
    is String -> v.trim().lowercase().let { it == "true" || it == "1" }
    is Number -> v.toInt() != 0
    else -> default
}

fun Map<String, Any?>.listArg(key: String): List<String>? {
    val raw = when (val v = this[key]) {
        is String -> v
        is List<*> -> v.joinToString(",")
        else -> return null
    }
    return raw.trim().removePrefix("[").removeSuffix("]").split(",")
        .map { it.trim().trim('"', '\'', ' ') }
        .filter { it.isNotEmpty() }
        .distinct()
        .ifEmpty { null }
}

fun Map<String, Any?>.coordsArg(): Triple<Int, Int, Int>? {
    return Triple(intArg("x") ?: return null, intArg("y") ?: return null, intArg("z") ?: return null)
}
