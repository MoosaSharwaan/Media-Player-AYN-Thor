package com.msharwaan.exoplayer.speech

import com.msharwaan.exoplayer.online.Http
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The two models subtitles from audio need (D58), downloaded the first time you press Make
 * English subtitles and never again: Whisper Small (MIT, ~190 MB) to listen, and Silero's voice
 * detector (MIT, under 1 MB) to find the speech. Each is checked against its known fingerprint.
 */
class SpeechModels(private val dir: File) {
    data class Model(val name: String, val url: String, val sha256: String, val size: Long)

    val whisper get() = File(dir, WHISPER.name)
    val vad get() = File(dir, VAD.name)

    fun ready(): Boolean = ALL.all { File(dir, it.name).length() == it.size }

    /** Bytes still to fetch: what the notice says before the first download. */
    fun missingBytes(): Long = ALL.filter { File(dir, it.name).length() != it.size }.sumOf { it.size }

    /** Downloads what's missing; [progress] gets 0–100 over both. */
    fun download(http: Http, progress: (Int) -> Unit, cancelled: () -> Boolean) {
        dir.mkdirs()
        val todo = ALL.filter { File(dir, it.name).length() != it.size }
        val total = todo.sumOf { it.size }.coerceAtLeast(1)
        var before = 0L
        for (m in todo) {
            val part = File(dir, m.name + ".part")
            http.download(m.url, part, { done, _ -> progress(((before + done) * 100 / total).toInt()) }, cancelled)
            if (part.length() != m.size || sha256(part) != m.sha256) {
                part.delete()
                throw IOException("${m.name} didn't download whole")
            }
            if (!part.renameTo(File(dir, m.name))) throw IOException("couldn't keep ${m.name}")
            before += m.size
        }
    }

    /** A model that won't load: fetched again next time. */
    fun forget() = ALL.forEach { File(dir, it.name).delete() }

    companion object {
        val WHISPER = Model(
            "ggml-small-q5_1.bin",
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
            "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb", 190_085_487,
        )
        val VAD = Model(
            "ggml-silero-v5.1.2.bin",
            "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v5.1.2.bin",
            "29940d98d42b91fbd05ce489f3ecf7c72f0a42f027e4875919a28fb4c04ea2cf", 885_098,
        )
        val ALL = listOf(VAD, WHISPER)

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
