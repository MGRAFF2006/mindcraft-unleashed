package org.mindcraftce.mindcraftUnleashed.client.knowledge

object MemberCheck {
    data class Verdict(val allowed: Boolean, val reason: String? = null)

    const val DEPTH = 3

    private val FORBIDDEN_OWNERS = listOf(
        "java.io.File", "java.io.RandomAccessFile", "java.nio.file.", "java.nio.channels.", "java.net.", "javax.net.",
        "java.lang.ProcessBuilder", "java.lang.Process", "java.lang.reflect.", "java.lang.invoke.MethodHandles",
        "java.lang.ClassLoader", "java.lang.Runtime", "sun.misc.Unsafe", "jdk.internal.", "java.util.zip.Zip", "java.util.jar.",
    )
    private val FORBIDDEN_MEMBERS = setOf(
        "java.lang.Class.forName", "java.lang.Class.getDeclaredMethod", "java.lang.Class.getDeclaredField", "java.lang.Class.getMethod",
        "java.lang.Class.newInstance", "java.lang.System.exit", "java.lang.System.load", "java.lang.System.loadLibrary",
        "java.lang.System.setProperty", "java.lang.Thread.<init>",
    )
    // don't follow jdk and mc internals, too many false positives and the graph explodes
    private val NOT_FOLLOWED = listOf("java.", "javax.", "jdk.", "sun.", "kotlin.", "kotlinx.", "net.minecraft.", "com.mojang.")

    private fun forbidden(ref: MemberRef): Boolean =
        FORBIDDEN_OWNERS.any { ref.owner.startsWith(it) } || "${ref.owner}.${ref.name}" in FORBIDDEN_MEMBERS

    // rules are pkg.Class#member or pkg.Class#*, deny beats allow which beats the heuristic
    fun check(owner: String, name: String, desc: String?, lookup: (String) -> ClassInfo?, allow: List<String> = emptyList(), deny: List<String> = emptyList()): Verdict {
        if (matches(deny, owner, name)) return Verdict(false, "$owner.$name is on this pack's deny list")
        if (matches(allow, owner, name)) return Verdict(true)
        data class Step(val ref: MemberRef, val path: List<String>)
        val start = methodsOf(owner, name, desc, lookup).map { (cls, m) -> Step(MemberRef(cls, m.name, m.desc), listOf("$cls.${m.name}")) }
        if (start.isEmpty()) return Verdict(true)
        val seen = HashSet<MemberRef>()
        var frontier = start
        for (level in 0..DEPTH) {
            val next = mutableListOf<Step>()
            for (step in frontier) {
                if (!seen.add(step.ref)) continue
                for ((cls, m) in methodsOf(step.ref.owner, step.ref.name, step.ref.desc, lookup)) {
                    for (call in m.calls) {
                        if (forbidden(call)) return Verdict(false, (step.path + "${call.owner}.${call.name}").joinToString(" -> "))
                        if (level < DEPTH && NOT_FOLLOWED.none { call.owner.startsWith(it) })
                            next += Step(call, step.path + "${call.owner}.${call.name}")
                    }
                }
            }
            frontier = next
        }
        return Verdict(true)
    }

    private fun methodsOf(owner: String, name: String, desc: String?, lookup: (String) -> ClassInfo?): List<Pair<String, MethodInfo>> {
        var cls: String? = owner
        var hops = 0
        while (cls != null && hops++ < 16) {
            val info = lookup(cls) ?: return emptyList()
            val found = info.methods.filter { it.name == name && (desc == null || it.desc == desc) }
            if (found.isNotEmpty()) return found.map { info.name to it }
            cls = info.superName
        }
        return emptyList()
    }

    private fun matches(rules: List<String>, owner: String, name: String) = rules.any { r ->
        val cls = r.substringBefore('#')
        val member = r.substringAfter('#', "*")
        cls == owner && (member == "*" || member == name)
    }
}
