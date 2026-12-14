package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import kotlin.io.path.readText

// finds bot layer scripts referencing classes or members changed since an older mod version
object UpdateCheck {
    private val MEMBER = Regex("""(?<!store)\.(?:call|get)\(\s*["']([A-Za-z_$][\w$]*)["']""")
    private val CONSTRUCT = Regex("""construct\(\s*["']([\w.$]+)["']""")

    fun affected(mod: String, oldVersion: String): String {
        val index = ModCode.index(mod) ?: return ""
        val old = ModCode.storedSignatures(mod, oldVersion) ?: return ""
        val diff = ModCode.diff(old, index.signatures())
        val changedNames = diff.changed.values
            .flatMap { (removed, _) -> removed.map { it.substringBefore('(').substringBefore(':') } }
            .toSet()
        val goneClasses = diff.removedClasses.toSet()
        val files = PackLayers.contentFiles(PackLayers.live(mod))
            .filterKeys { it.endsWith(".js") }
            .mapNotNull { (rel, f) ->
                val code = runCatching { f.readText() }.getOrDefault("")
                val members = MEMBER.findAll(code).map { it.groupValues[1] }.filter { it in changedNames }.toSet()
                val classes = CONSTRUCT.findAll(code).map { it.groupValues[1] }.filter { it in goneClasses }.toSet()
                if (members.isEmpty() && classes.isEmpty()) {
                    null
                } else {
                    val details = members.map { "member $it (changed or removed)" } + classes.map { "class $it (removed)" }
                    "$rel uses ${details.joinToString()}"
                }
            }
            .joinToString("\n")
        val header = "${diff.changed.size} class(es) changed, ${diff.removedClasses.size} removed since $oldVersion."
        return if (files.isEmpty()) "$header No bot-layer file uses them." else "$header\n$files"
    }
}
