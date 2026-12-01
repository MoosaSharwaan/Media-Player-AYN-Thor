package com.msharwaan.exoplayer

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every Regex in the app's code, checked against what Android's pattern engine (ICU) accepts.
 * Tests on a PC run Java's engine, which lets a bare "}" or "{" through; on the Thor that is a
 * syntax error, and an .srt made the app crash on it (D62). Braces must count ({2}, {1,3}) or be
 * escaped.
 */
class RegexAndroidTest {

    private val literal = Regex("Regex\\(\"\"\"(.*?)\"\"\"")

    /** The first brace ICU would reject, or null. */
    private fun badBrace(pattern: String): Int? {
        var i = 0
        var inClass = false
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' -> { i += 2; continue }
                inClass -> if (c == ']') inClass = false
                c == '[' -> { inClass = true; if (pattern.getOrNull(i + 1) == '^') i++; if (pattern.getOrNull(i + 1) == ']') i++ }
                c == '{' -> {
                    val end = pattern.indexOf('}', i)
                    val body = if (end > i) pattern.substring(i + 1, end) else ""
                    if (!Regex("\\d+(,\\d*)?").matches(body)) return i
                    i = end
                }
                c == '}' -> return i
            }
            i++
        }
        return null
    }

    @Test
    fun everyPatternIsValidOnAndroid() {
        val bad = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            literal.findAll(file.readText()).mapNotNull { m ->
                badBrace(m.groupValues[1])?.let { "${file.name}: ${m.groupValues[1]} (at $it)" }
            }
        }.toList()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun theCheckCatchesTheThorCrash() {
        assertTrue(badBrace("""<[^>]+>|\{\\[^}]*}""") != null)
        assertTrue(badBrace("""<[^>]+>|\{\\[^\}]*\}""") == null)
        assertTrue(badBrace("""(\d{1,2}):(\d{2})""") == null)
    }
}
