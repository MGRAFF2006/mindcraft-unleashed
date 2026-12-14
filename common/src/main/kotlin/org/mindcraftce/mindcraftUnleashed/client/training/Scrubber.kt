package org.mindcraftce.mindcraftUnleashed.client.training

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class Scrubber(
    secrets: Collection<String>,
    homeDirs: Collection<String> = emptyList(),
    serverHosts: Collection<String> = emptyList(),
    private val names: NameMap? = null,
) {
    // ignore tiny values like "1" or "true", too many false positives
    private val secrets = secrets.map(String::trim).filter { it.length >= 6 }.distinct().sortedByDescending { it.length }
    private val homes = homeDirs.map { it.trimEnd('/', '\\') }.filter { it.length > 1 }.distinct().sortedByDescending { it.length }
    private val hosts = serverHosts.map(String::trim).filter { it.isNotEmpty() }.distinct()

    fun text(s: String): String {
        var out = s
        for (secret in secrets) out = out.replace(secret, SECRET)
        for (pattern in KEY_PATTERNS) out = pattern.replace(out, SECRET)
        for (home in homes) out = out.replace(home, "~")
        for (host in hosts) out = Regex("(?<![A-Za-z0-9.-])${Regex.escape(host)}(?![A-Za-z0-9-])", RegexOption.IGNORE_CASE).replace(out, "[server]")
        out = EMAIL.replace(out, "[email]")
        out = IPV4.replace(out, "[ip]")
        out = PHONE.replace(out, "[phone]")
        return names?.apply(out) ?: out
    }

    fun json(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.mapValues { json(it.value) })
        is JsonArray -> JsonArray(e.map(::json))
        is JsonPrimitive -> if (e.isString) JsonPrimitive(text(e.content)) else e
    }

    companion object {
        const val SECRET = "[secret]"

        private val KEY_PATTERNS = listOf(
            Regex("""sk-(?:ant-|proj-|or-)?[A-Za-z0-9_\-]{16,}"""),
            Regex("""AIza[0-9A-Za-z_\-]{30,}"""),
            Regex("""gh[pousr]_[A-Za-z0-9]{20,}"""),
            Regex("""github_pat_[A-Za-z0-9_]{20,}"""),
            Regex("""hf_[A-Za-z0-9]{20,}"""),
            Regex("""xox[abpr]-[A-Za-z0-9\-]{10,}"""),
            Regex("""(?i)(?<=bearer )[A-Za-z0-9._\-]{16,}"""),
        )
        private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
        private val IPV4 = Regex("""(?<![\d.])(?:25[0-5]|2[0-4]\d|1?\d?\d)(?:\.(?:25[0-5]|2[0-4]\d|1?\d?\d)){3}(?![\d.])""")
        // requires a leading + so coords, counts and block ids don't match as phone numbers
        private val PHONE = Regex("""\+\d[\d \-]{8,14}\d""")
    }
}
