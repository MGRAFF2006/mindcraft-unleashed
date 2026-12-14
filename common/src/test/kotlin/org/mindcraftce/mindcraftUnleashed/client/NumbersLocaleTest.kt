package org.mindcraftce.mindcraftUnleashed.client

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.persistence.UsageFormat
import org.mindcraftce.mindcraftUnleashed.core.roundTo
import java.io.File
import java.util.Locale

class NumbersLocaleTest {
    private val locales = listOf("tr-TR", "de-DE", "fr-FR", "ar-SA", "hi-IN-u-nu-deva").map(Locale::forLanguageTag)

    private fun underEachLocale(block: () -> Unit) {
        val saved = Locale.getDefault()
        try {
            for (l in locales) {
                Locale.setDefault(l)
                block()
            }
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun fixedAndRoundToUseDotAcrossLocales() = underEachLocale {
        assertEquals("27.1", 27.06.fixed(1))
        assertEquals("0.50", 0.5.fixed(2))
        assertEquals("1234567", 1234567.4.fixed(0))
        assertEquals(27.1, 27.06.roundTo(1))
        assertEquals("""{"distance":27.1}""", buildJsonObject { put("distance", 27.06.roundTo(1)) }.toString())
        assertEquals("\$0.000120", UsageFormat.cost(0.00012))
    }

    @Test
    fun plainFormatDependsOnDefaultLocale() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("de-DE"))
            assertEquals("27,1", "%.1f".format(27.06))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun noLocaleSensitiveFormattingInSources() {
        val roots = listOf(File("src/main/kotlin"), File("../core/src/main/kotlin"))
        assertTrue(roots.all(File::isDirectory), "run from the common project dir")
        val formatCall = Regex("""String\.format\("|"[^"]*%[-,+ 0-9.]*[dfeg][^"]*"\.format\((?!Locale)""")
        val caseCall = Regex("""\.to(Lower|Upper)Case\(\)""")
        val hits = roots.asSequence()
            .flatMap { it.walkTopDown() }
            .filter { it.extension == "kt" }
            .flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    if (formatCall.containsMatchIn(line) || caseCall.containsMatchIn(line)) {
                        "${f.name}:${i + 1}: ${line.trim()}"
                    } else {
                        null
                    }
                }
            }
            .toList()
        assertTrue(hits.isEmpty(), "use Locale.ROOT / fixed():\n" + hits.joinToString("\n"))
    }
}
