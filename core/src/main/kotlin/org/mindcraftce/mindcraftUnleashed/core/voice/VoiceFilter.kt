package org.mindcraftce.mindcraftUnleashed.core.voice

object VoiceFilter {
    private val captions = listOf(
        Regex("""^[\[(*♪].*[\])*♪]$"""),
        Regex("""^(thanks|thank you) for watching\b.*"""),
        Regex("""^(please )?(like and )?subscribe\b.*"""),
        Regex("""^subtitles? (by|from)\b.*"""),
        Regex("""^(music|applause|laughter|silence|cough(ing)?|breathing|blank[_ ]audio|inaudible|no speech)$"""),
    )
    private val stutter = Regex("""(\p{L})\1{4,}""", RegexOption.IGNORE_CASE)

    private val invented = Regex(
        """next video|(thanks|thank you) (so much )?for watching|(like and )?subscribe|amara\.org|(subtitles|captions?|captioning|transcri(bed|ption)) (by|from)""" +
            """|see you (all )?(in the )?next (time|video|episode|one)|don'?t forget to (like|subscribe)|(hit|ring|click) the bell|my channel|this video""",
        RegexOption.IGNORE_CASE,
    )

    fun voicedMs(pcm: ShortArray, rms: Double): Long =
        Pcm.frames(pcm).count { Pcm.rms(it) >= rms } * Pcm.FRAME_MS

    fun junkReason(text: String): String? {
        val t = text.trim()
        val letters = t.count { it.isLetter() }
        val visible = t.count { !it.isWhitespace() }
        if (letters < 2) return "no words"
        if (letters.toDouble() / visible < 0.6) return "mostly symbols"
        val plain = t.lowercase().trim { !it.isLetterOrDigit() && it !in "[]()*♪" }
        if (captions.any { it.matches(plain) }) return "a caption, not speech"
        if (invented.containsMatchIn(t)) return "a phrase speech-to-text invents from noise"
        if (stutter.containsMatchIn(t)) return "stuttered letters"
        val words = t.lowercase().split(Regex("""[^\p{L}\p{N}']+""")).filter { it.isNotEmpty() }
        if (words.windowed(4).any { w -> w.all { it == w[0] } }) return "one word repeated"
        return null
    }
}
