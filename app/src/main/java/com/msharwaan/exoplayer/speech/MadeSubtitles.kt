package com.msharwaan.exoplayer.speech

/** One line Whisper wrote, in milliseconds from the start of the video. */
data class Line(val startMs: Long, val endMs: Long, val text: String)

/**
 * Turns what Whisper heard into subtitles you can read (D58): drops what it invents over music
 * and quiet, joins repeats, splits long sentences, and keeps every line on screen long enough to
 * read without running into the next.
 */
object MadeSubtitles {
    /** Whisper learned from online videos; over music or silence it sometimes "hears" their sign-offs. */
    private val invented = listOf(
        Regex("""\bsubscribe\b""", RegexOption.IGNORE_CASE),
        Regex("""thanks? (you )?(so much )?for watching""", RegexOption.IGNORE_CASE),
        Regex("""\b(description|comment)s? (box |section )?below\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(like|share) (and|&) (subscribe|share|comment)""", RegexOption.IGNORE_CASE),
        Regex("""\b(subtitles?|captions?|translation|translated|transcribed) (by|made by|provided by)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmy channel\b""", RegexOption.IGNORE_CASE),
        Regex("""(www\.|https?://|\.com\b|amara\.org)""", RegexOption.IGNORE_CASE),
        Regex("""ご視聴ありがとうございました|チャンネル登録|字幕"""),
    )

    /** Longer than this, a line is split in two. */
    private const val MAX_CHARS = 84
    private const val MIN_SHOW_MS = 1_000L
    private const val GAP_MS = 80L

    fun clean(raw: List<Line>): List<Line> {
        val kept = mutableListOf<Line>()
        for (line in raw.sortedBy { it.startMs }) {
            val text = unrepeat(line.text.replace(Regex("""\s+"""), " ").trim().removePrefix("- ").trim())
            if (text.count { it.isLetterOrDigit() } < 2) continue
            if (invented.any { it.containsMatchIn(text) }) continue
            val last = kept.lastOrNull()
            // The same words again straight after: one line, held longer.
            if (last != null && last.text.equals(text, ignoreCase = true) && line.startMs - last.endMs < 1_500) {
                kept[kept.size - 1] = last.copy(endMs = maxOf(last.endMs, line.endMs))
                continue
            }
            kept += line.copy(text = text)
        }
        val split = kept.flatMap(::split)
        return split.mapIndexed { i, line ->
            val next = split.getOrNull(i + 1)
            val readable = maxOf(MIN_SHOW_MS, line.text.length * 60L)
            var end = maxOf(line.endMs, line.startMs + MIN_SHOW_MS)
            // Not on screen long after the words: at most twice what it takes to read, 8 s or so.
            end = minOf(end, line.startMs + maxOf(readable * 2, 8_000L))
            if (next != null) end = minOf(end, next.startMs - GAP_MS)
            line.copy(endMs = maxOf(end, line.startMs + 300))
        }
    }

    /** "Yes. Yes. Yes. Yes. Yes." → "Yes.": Whisper sometimes loops on one phrase. */
    private fun unrepeat(text: String): String {
        val parts = text.split(Regex("""(?<=[.!?。！？])\s*""")).filter { it.isNotBlank() }
        if (parts.size < 3) return text
        val out = mutableListOf<String>()
        for (p in parts) if (out.size < 2 || !(out[out.size - 1].equals(p, true) && out[out.size - 2].equals(p, true))) out += p
        return out.joinToString(" ")
    }

    /** Long lines in two, at a sentence end or else a comma near the middle; time shared by length. */
    private fun split(line: Line): List<Line> {
        val text = line.text
        if (text.length <= MAX_CHARS) return listOf(line)
        val middle = text.length / 2
        val cut = (sequenceOf(". ", "! ", "? ", "。", "! ").flatMap { mark -> Regex(Regex.escape(mark)).findAll(text).map { it.range.last + 1 } } +
            Regex(", |、|; ").findAll(text).map { it.range.last + 1 })
            .filter { it in text.length / 4..text.length * 3 / 4 }
            .minByOrNull { kotlin.math.abs(it - middle) }
            ?: text.lastIndexOf(' ', middle).takeIf { it > 0 }
            ?: return listOf(line)
        val first = text.substring(0, cut).trim()
        val second = text.substring(cut).trim()
        if (first.isEmpty() || second.isEmpty()) return listOf(line)
        val at = line.startMs + (line.endMs - line.startMs) * first.length / (first.length + second.length)
        return split(Line(line.startMs, at, first)) + split(Line(at, line.endMs, second))
    }

    fun toSrt(lines: List<Line>): String = buildString {
        lines.forEachIndexed { i, l ->
            append(i + 1).append('\n').append(stamp(l.startMs)).append(" --> ").append(stamp(l.endMs)).append('\n')
            append(l.text).append("\n\n")
        }
    }

    private fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1_000 % 60, ms % 1_000)
}
