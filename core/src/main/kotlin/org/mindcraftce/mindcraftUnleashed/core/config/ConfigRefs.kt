package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.readText

// resolves env: and file: refs in config and restores them on save so secrets don't hit disk
class ConfigRefs(val entries: Map<String, Ref> = emptyMap()) {

    data class Ref(val path: List<String>, val raw: String, val value: JsonElement?, val missing: String? = null)

    class Resolved(val tree: JsonElement, val refs: ConfigRefs)

    class RefError(message: String) : IllegalArgumentException(message)

    private val reported = ConcurrentHashMap.newKeySet<String>()

    fun isEmpty() = entries.isEmpty()

    fun raw(path: String): String? = entries[path]?.raw?.takeUnless { it.startsWith("\\") }

    val warnings: List<String>
        get() = entries.mapNotNull { (path, ref) ->
            ref.missing?.let { "$path: $it " + (ref.value?.let { v -> "(using the default: $v)" } ?: "(entry left out)") }
        }

    fun pinnedTo(encoded: JsonElement) = ConfigRefs(entries.mapValues { (_, ref) -> ref.copy(value = encoded.at(ref.path)) })

    fun restore(tree: JsonObject, onReplaced: (path: String, raw: String) -> Unit = { _, _ -> }): JsonObject {
        var out: JsonElement = tree
        for ((path, ref) in entries) {
            val current = out.at(ref.path)
            if (current == ref.value) out = out.replaceAt(ref.path, JsonPrimitive(ref.raw))
            else if (current != null && reported.add(path)) onReplaced(path, ref.raw)
        }
        return out as JsonObject
    }

    companion object {
        val NONE = ConfigRefs()

        private const val NAME = "[A-Za-z_][A-Za-z0-9_]*"
        private val WHOLE = Regex("^env:($NAME)(?::-(.*))?$", RegexOption.DOT_MATCHES_ALL)
        private val INTERPOLATED = Regex("\\$\\{env:($NAME)(?::-([^}]*))?}")
        private val SECRET_KEYS = setOf("apiKey", "authKey", "acpEnv")

        fun isSecret(path: String) = path.split('.', '[').any { it in SECRET_KEYS }

            fun sourceOf(raw: String): String = WHOLE.matchEntire(raw)?.let { "env:" + it.groupValues[1] }
            ?: raw.takeIf { it.startsWith("file:") }
            ?: INTERPOLATED.findAll(raw).joinToString(" + ") { "env:" + it.groupValues[1] }.ifEmpty { "***" }

        val readFileOrNull: (String) -> String? = { runCatching { Path.of(it).readText() }.getOrNull() }

        fun isReference(s: String): Boolean =
            WHOLE.matches(s) || (s.startsWith("file:") && s.length > 5) || INTERPOLATED.containsMatchIn(s) ||
                (s.startsWith("\\") && isReference(s.substring(1)))

        fun resolve(
            tree: JsonElement,
            descriptor: SerialDescriptor,
            env: (String) -> String? = System::getenv,
            readFile: (String) -> String? = readFileOrNull
        ): Resolved {
            val refs = LinkedHashMap<String, Ref>()
            val out = Resolver(env, readFile, refs).walk(tree, descriptor, emptyList()) ?: tree
            return Resolved(out, ConfigRefs(refs))
        }

        fun <T> decode(
            serializer: KSerializer<T>,
            text: String,
            env: (String) -> String? = System::getenv,
            readFile: (String) -> String? = readFileOrNull
        ): Pair<T, ConfigRefs> {
            val resolved = resolve(FileJson.parseToJsonElement(text), serializer.descriptor, env, readFile)
            if (resolved.refs.isEmpty()) return FileJson.decodeFromString(serializer, text) to NONE
            val value = FileJson.decodeFromJsonElement(serializer, resolved.tree)
            return value to resolved.refs.pinnedTo(FileJson.encodeToJsonElement(serializer, value))
        }

        fun <T> encode(serializer: KSerializer<T>, value: T, refs: ConfigRefs, onReplaced: (String, String) -> Unit = { _, _ -> }): String {
            if (refs.isEmpty()) return FileJson.encodeToString(serializer, value)
            val tree = FileJson.encodeToJsonElement(serializer, value) as JsonObject
            return FileJson.encodeToString(JsonElement.serializer(), refs.restore(tree, onReplaced))
        }

        fun render(path: List<String>): String = buildString {
            for (seg in path) if (seg.toIntOrNull() != null && isNotEmpty()) append('[').append(seg).append(']') else {
                if (isNotEmpty()) append('.')
                append(seg)
            }
        }
    }

    private class Resolver(
        val env: (String) -> String?,
        val readFile: (String) -> String?,
        val refs: MutableMap<String, Ref>
    ) {
        fun walk(node: JsonElement, desc: SerialDescriptor, path: List<String>): JsonElement? = when {
            node is JsonPrimitive && node.isString && isReference(node.content) -> leaf(node.content, desc, path)
            node is JsonObject && desc.kind == StructureKind.CLASS -> JsonObject(buildMap {
                for ((key, child) in node) {
                    val i = desc.getElementIndex(key)
                    if (i < 0) put(key, child) else walk(child, desc.getElementDescriptor(i), path + key)?.let { put(key, it) }
                }
            })
            node is JsonObject && desc.kind == StructureKind.MAP -> JsonObject(buildMap {
                for ((key, child) in node) walk(child, desc.getElementDescriptor(1), path + key)?.let { put(key, it) }
            })
            node is JsonArray && desc.kind == StructureKind.LIST -> JsonArray(node.mapIndexed { i, child ->
                walk(child, desc.getElementDescriptor(0), path + i.toString())
                    ?: throw RefError("${render(path + i.toString())}: a list item's reference has no default; add one with :-")
            })
            else -> node
        }

        private fun leaf(raw: String, desc: SerialDescriptor, path: List<String>): JsonElement? {
            val where = render(path)
            if (raw.startsWith("\\")) {
                val literal = JsonPrimitive(raw.substring(1))
                refs[where] = Ref(path, raw, literal)
                return literal
            }
            val text: String = WHOLE.matchEntire(raw)?.let { m ->
                lookup(m.groupValues[1], m.groups[2]?.value)
                    ?: return missing(where, path, raw, "environment variable ${m.groupValues[1]} is not set")
            } ?: if (raw.startsWith("file:")) {
                val file = raw.substring(5)
                readFile(file)?.trim() ?: return missing(where, path, raw, "file $file is not readable")
            } else {
                if (desc.kind != PrimitiveKind.STRING) {
                    throw RefError("$where: \${env:...} interpolation only works in text fields; use \"env:NAME\" as the whole value")
                }
                var unset: String? = null
                val out = INTERPOLATED.replace(raw) { m ->
                    lookup(m.groupValues[1], m.groups[2]?.value) ?: "".also { unset = unset ?: m.groupValues[1] }
                }
                unset?.let { return missing(where, path, raw, "environment variable $it is not set") }
                out
            }
            val typed = typed(text, desc, where, raw)
            refs[where] = Ref(path, raw, typed)
            return typed
        }

        private fun lookup(name: String, default: String?): String? {
            val value = env(name)
            return if (default != null && value.isNullOrEmpty()) default else value
        }

        private fun missing(where: String, path: List<String>, raw: String, why: String): JsonElement? {
            refs[where] = Ref(path, raw, null, why)
            return null
        }

        private fun typed(text: String, desc: SerialDescriptor, where: String, raw: String): JsonPrimitive {
            fun bad(expected: String): Nothing = throw RefError("$where: $raw does not resolve to $expected")
            return when (desc.kind) {
                PrimitiveKind.STRING, PrimitiveKind.CHAR -> JsonPrimitive(text)
                PrimitiveKind.BOOLEAN -> JsonPrimitive(text.trim().lowercase().toBooleanStrictOrNull() ?: bad("true or false"))
                PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT -> JsonPrimitive(text.trim().toIntOrNull() ?: bad("an integer"))
                PrimitiveKind.LONG -> JsonPrimitive(text.trim().toLongOrNull() ?: bad("an integer"))
                PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE ->
                    JsonPrimitive(text.trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: bad("a number"))
                SerialKind.ENUM -> JsonPrimitive(text.takeIf { it in desc.elementNames } ?: bad("one of ${desc.elementNames.joinToString()}"))
                else -> throw RefError("$where: references work on single values, not on a whole object or list")
            }
        }
    }
}

private fun JsonElement.at(path: List<String>): JsonElement? = path.fold<String, JsonElement?>(this) { node, seg ->
    when (node) {
        is JsonObject -> node[seg]
        is JsonArray -> seg.toIntOrNull()?.let { node.getOrNull(it) }
        else -> null
    }
}

private fun JsonElement.replaceAt(path: List<String>, value: JsonElement): JsonElement {
    if (path.isEmpty()) return value
    val head = path.first()
    return when (this) {
        is JsonObject -> {
            val child = this[head]
            if (child == null && path.size > 1) this
            else JsonObject(LinkedHashMap(this).apply { put(head, child?.replaceAt(path.drop(1), value) ?: value) })
        }
        is JsonArray -> {
            val i = head.toIntOrNull()?.takeIf { it in indices } ?: return this
            JsonArray(toMutableList().apply { set(i, this[i].replaceAt(path.drop(1), value)) })
        }
        else -> this
    }
}
