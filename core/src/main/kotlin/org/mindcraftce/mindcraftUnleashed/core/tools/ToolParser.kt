package org.mindcraftce.mindcraftUnleashed.core.tools

data class ParsedToolCall(val name: String, val args: Map<String, Any?>)

object ToolParser {
    private val callStart = Regex("""!(\w+)\(""")
    // match keys before unquoting so quoted values with ':' aren't parsed as named args
    private val namedArgRegex = Regex("""^(\w+)\s*[=:]\s*(.*)$""", RegexOption.DOT_MATCHES_ALL)

    fun parse(text: String, resolve: (String) -> ToolSpec?): List<ParsedToolCall> {
        val calls = mutableListOf<ParsedToolCall>()
        var from = 0
        while (true) {
            val match = callStart.find(text, from) ?: break
            val argsStart = match.range.last + 1
            val close = closingParen(text, argsStart)
            from = close + 1
            val tool = resolve(match.groupValues[1]) ?: continue
            calls += ParsedToolCall(match.groupValues[1], bindArgs(tool, text.substring(argsStart, close).trim()))
        }
        return calls
    }

    // falls back to first ')' on unbalanced quotes (like an apostrophe)
    private fun closingParen(text: String, start: Int): Int {
        var quote: Char? = null
        var escaped = false
        var depth = 0
        for (i in start until text.length) {
            val c = text[i]
            when {
                quote != null -> {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\' && quote == '"') {
                        escaped = true
                    } else if (c == quote) {
                        quote = null
                    }
                }
                c == '"' || c == '\'' -> quote = c
                c == '(' || c == '{' || c == '[' -> depth++
                c == ')' -> if (depth == 0) return i else depth--
                c == '}' || c == ']' -> if (depth > 0) depth--
            }
        }
        return text.indexOf(')', start).takeIf { it >= 0 } ?: text.length
    }

    private fun bindArgs(tool: ToolSpec, argsStr: String): Map<String, Any?> {
        val paramNames = tool.parameters.map { it.name }.toSet()
        val named = HashMap<String, String>()
        val positional = mutableListOf<String>()
        for (raw in if (argsStr.isBlank()) emptyList() else splitTopLevel(argsStr)) {
            val m = namedArgRegex.find(raw)
            if (m != null && m.groupValues[1] in paramNames) named[m.groupValues[1]] = stripQuotes(m.groupValues[2].trim())
            else positional.add(stripQuotes(raw))
        }
        val args = mutableMapOf<String, Any?>()
        var pi = 0
        for (param in tool.parameters) {
            val raw = named[param.name] ?: positional.getOrNull(pi)?.also { pi++ } ?: continue
            args[param.name] = coerce(raw, param.type)
        }
        return args
    }

    private fun splitTopLevel(argsStr: String): List<String> {
        val args = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var depth = 0
        for (c in argsStr) {
            when {
                quote != null -> {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\' && quote == '"') {
                        escaped = true
                    } else if (c == quote) {
                        quote = null
                    }
                }
                c == '"' || c == '\'' -> quote = c
                c == '{' || c == '[' || c == '(' -> depth++
                c == '}' || c == ']' || c == ')' -> if (depth > 0) depth--
                depth == 0 && c == ',' -> {
                    args.add(current.toString().trim())
                    current.clear()
                    continue
                }
            }
            current.append(c)
        }
        current.toString().trim().takeIf { it.isNotEmpty() }?.let { args.add(it) }
        return args
    }

    private fun stripQuotes(s: String): String {
        if (s.length < 2 || s.first() != s.last()) return s
        val q = s.first()
        if (q != '"' && q != '\'') return s
        val inner = s.substring(1, s.length - 1)
        if (q != '"' || '\\' !in inner) return inner
        return buildString(inner.length) {
            var i = 0
            while (i < inner.length) {
                val c = inner[i]
                if (c == '\\' && i + 1 < inner.length && (inner[i + 1] == '"' || inner[i + 1] == '\\')) {
                    append(inner[i + 1])
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
    }

    private fun coerce(value: String, type: String): Any? = when (type) {
        "integer" -> value.toIntOrNull() ?: value
        "number" -> value.toDoubleOrNull() ?: value
        "boolean" -> value.toBooleanStrictOrNull() ?: value
        else -> value
    }
}
