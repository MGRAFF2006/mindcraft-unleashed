package org.mindcraftce.packagecli

object VersionRanges {
    fun compare(a: String, b: String): Int {
        val (an, ap) = split(a)
        val (bn, bp) = split(b)
        for (i in 0 until maxOf(an.size, bn.size)) {
            val c = an.getOrElse(i) { 0L }.compareTo(bn.getOrElse(i) { 0L })
            if (c != 0) return c
        }
        return when {
            ap == null && bp == null -> 0
            ap == null -> 1
            bp == null -> -1
            else -> ap.compareTo(bp)
        }
    }

    private fun split(v: String): Pair<List<Long>, String?> {
        val core = v.trim().substringBefore('+')
        val dash = core.indexOf('-')
        val release = if (dash >= 0) core.substring(0, dash) else core
        val nums = release.split('.').map { part -> part.takeWhile { it.isDigit() }.toLongOrNull() ?: 0L }
        return nums to (if (dash >= 0) core.substring(dash + 1) else null)
    }

    // bare versions, "*" and blanks match anything (maven soft requirement)
    fun mavenAccepts(range: String, version: String): Boolean {
        val r = range.trim()
        if (r.isEmpty() || r == "*" || (!r.startsWith("[") && !r.startsWith("("))) return true
        val parts = Regex("""[\[(][^\])]*[\])]""").findAll(r).map { it.value }.toList()
        return parts.any { p ->
            val lowInc = p.startsWith("[")
            val highInc = p.endsWith("]")
            val inner = p.substring(1, p.length - 1)
            if (',' !in inner) return@any compare(version, inner.trim()) == 0
            val low = inner.substringBefore(',').trim()
            val high = inner.substringAfter(',').trim()
            (low.isEmpty() || compare(version, low).let { if (lowInc) it >= 0 else it > 0 }) &&
                (high.isEmpty() || compare(version, high).let { if (highInc) it <= 0 else it < 0 })
        }
    }

    // fabric predicates: OR over entries, AND over space-separated terms
    fun fabricAccepts(anyOf: List<String>, version: String): Boolean = anyOf.isEmpty() || anyOf.any { pred ->
        pred.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { term(it, version) }
    }

    private fun term(t: String, v: String): Boolean {
        if (t == "*") return true
        val op = listOf(">=", "<=", ">", "<", "=", "~", "^").firstOrNull { t.startsWith(it) }
        val target = t.removePrefix(op ?: "")
        if (op == null && (target.endsWith(".x") || target.endsWith(".X") || target.endsWith(".*"))) {
            val prefix = target.dropLast(2)
            return compare(v, prefix) >= 0 && compare(v, bump(prefix, prefix.count { it == '.' })) < 0
        }
        return when (op) {
            ">=" -> compare(v, target) >= 0
            "<=" -> compare(v, target) <= 0
            ">" -> compare(v, target) > 0
            "<" -> compare(v, target) < 0
            "~" -> compare(v, target) >= 0 && compare(v, bump(target, minOf(1, target.count { it == '.' }))) < 0
            "^" -> compare(v, target) >= 0 && compare(v, bump(target, 0)) < 0
            else -> compare(v, target) == 0
        }
    }

    // bumps the segment at index with "-" suffix as exclusive upper bound (26.3 at 1 -> 26.4-)
    private fun bump(v: String, index: Int): String {
        val nums = v.substringBefore('-').substringBefore('+').split('.').map { it.toLongOrNull() ?: 0L }.toMutableList()
        while (nums.size <= index) nums += 0L
        return nums.take(index).joinToString(".") { it.toString() }.let { if (it.isEmpty()) "" else "$it." } + (nums[index] + 1) + "-"
    }
}
