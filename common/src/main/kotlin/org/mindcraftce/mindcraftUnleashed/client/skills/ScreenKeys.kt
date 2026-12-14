package org.mindcraftce.mindcraftUnleashed.client.skills

// key chords ("ctrl+t", "enter") to glfw codes and modifier bits
object ScreenKeys {
    const val MOD_SHIFT = 1
    const val MOD_CONTROL = 2
    const val MOD_ALT = 4

    fun parse(spec: String): Pair<Int, Int>? {
        val parts = spec.trim().lowercase().split('+').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        var mods = 0
        for (m in parts.dropLast(1)) mods = mods or (MODS[m] ?: return null)
        val key = parts.last().let { KEYS[it] ?: single(it) } ?: return null
        return key to mods
    }

    fun modifierKeys(mods: Int): List<Int> = listOfNotNull(
        LEFT_CONTROL.takeIf { mods and MOD_CONTROL != 0 },
        LEFT_SHIFT.takeIf { mods and MOD_SHIFT != 0 },
        LEFT_ALT.takeIf { mods and MOD_ALT != 0 },
    )

    private fun single(k: String): Int? = when {
        k.length == 1 && k[0] in 'a'..'z' -> 65 + (k[0] - 'a')
        k.length == 1 && k[0] in '0'..'9' -> 48 + (k[0] - '0')
        k.matches(Regex("f([1-9]|1[0-2])")) -> 289 + k.drop(1).toInt()
        else -> null
    }

    private const val LEFT_SHIFT = 340
    private const val LEFT_CONTROL = 341
    private const val LEFT_ALT = 342

    private val MODS = mapOf("ctrl" to MOD_CONTROL, "control" to MOD_CONTROL, "shift" to MOD_SHIFT, "alt" to MOD_ALT)

    private val KEYS = mapOf(
        "enter" to 257, "return" to 257, "tab" to 258, "backspace" to 259, "insert" to 260, "delete" to 261,
        "right" to 262, "left" to 263, "down" to 264, "up" to 265, "pageup" to 266, "pagedown" to 267,
        "home" to 268, "end" to 269, "space" to 32, "escape" to 256, "esc" to 256,
        "ctrl" to LEFT_CONTROL, "shift" to LEFT_SHIFT, "alt" to LEFT_ALT,
    )
}
