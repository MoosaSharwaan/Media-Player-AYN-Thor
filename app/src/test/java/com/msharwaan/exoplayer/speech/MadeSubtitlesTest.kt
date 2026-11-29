package com.msharwaan.exoplayer.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Whisper heard, made readable (D58). Lines like these came from the PC test run. */
class MadeSubtitlesTest {

    @Test
    fun inventedSignOffsAndBlipsGo() {
        val out = MadeSubtitles.clean(
            listOf(
                Line(0, 780, " ん"),
                Line(0, 900, " Please subscribe to my channel!"),
                Line(1_000, 2_000, " You can find more details in the description box below."),
                Line(19_900, 24_000, " Japan has about 7,000 islands."),
                Line(30_000, 31_000, " Thank you for watching!"),
                Line(40_000, 41_000, " ..."),
            ),
        )
        assertEquals(listOf("Japan has about 7,000 islands."), out.map { it.text })
    }

    @Test
    fun repeatsAreOneLine() {
        val out = MadeSubtitles.clean(
            listOf(
                Line(0, 1_000, "Wait!"),
                Line(1_200, 2_000, "Wait!"),
                Line(5_000, 7_000, "No. No. No. No. No. Stop."),
            ),
        )
        assertEquals(listOf("Wait!", "No. No. Stop."), out.map { it.text })
        assertEquals(2_000L, out[0].endMs)
    }

    @Test
    fun longLinesSplitAtASentenceWithTheirTimeShared() {
        val first = "The race was scheduled to be held on Saturday, as everyone had expected."
        val second = "But it was cancelled because of the emergency ruling by the court."
        val out = MadeSubtitles.clean(listOf(Line(10_000, 20_000, "$first $second")))
        assertEquals(listOf(first, second), out.map { it.text })
        assertEquals(10_000L, out[0].startMs)
        assertTrue("the first half gets about half the time", out[1].startMs in 14_500L..15_800L)
        assertTrue(out[0].endMs < out[1].startMs)
        assertEquals(20_000L, out[1].endMs)
    }

    @Test
    fun timingStaysReadableAndNeverOverlaps() {
        val out = MadeSubtitles.clean(
            listOf(
                Line(1_000, 1_100, "Hi."),
                Line(1_500, 30_000, "Okay."),
                Line(31_000, 32_000, "Let's go."),
            ),
        )
        assertTrue("on screen long enough to read", out[0].endMs >= 1_300)
        assertTrue("never under the next line", out[0].endMs < out[1].startMs)
        assertTrue("a short line doesn't stay up for 28 s", out[1].endMs <= 1_500 + 8_000)
    }

    @Test
    fun srt() {
        val srt = MadeSubtitles.toSrt(listOf(Line(19_900, 28_710, "Hello."), Line(3_723_004, 3_725_000, "Bye.")))
        assertEquals("1\n00:00:19,900 --> 00:00:28,710\nHello.\n\n2\n01:02:03,004 --> 01:02:05,000\nBye.\n\n", srt)
    }

    @Test
    fun trackLanguages() {
        assertEquals("ja,jpn", SubtitleMaker.trackLanguagesOf("ja"))
        assertEquals("jpn", SubtitleMaker.trackLanguagesOf("jpn"))
        assertEquals(null, SubtitleMaker.trackLanguagesOf(null))
    }
}
