package com.msharwaan.exoplayer.speech

/**
 * The native part of subtitles from audio (D58): reads a video's sound with FFmpeg, finds the
 * speech with a voice detector, and has Whisper write it down. Nothing here runs unless [listen] is
 * called, which happens only after a button press.
 */
object SpeechNative {
    const val OK = 0
    const val CANCELLED = 1
    const val NO_AUDIO = 2
    const val NO_MODEL = 3
    const val FAILED = 4

    const val STAGE_AUDIO = 0
    const val STAGE_LISTEN = 1

    /** Called from the native thread that [listen] runs on. */
    interface Listener {
        fun onProgress(stage: Int, percent: Int)
        fun onSegment(startMs: Long, endMs: Long, text: String)
        fun onLanguage(code: String)
        fun isCancelled(): Boolean
    }

    private val loaded: Boolean by lazy { runCatching { System.loadLibrary("speechJNI") }.isSuccess }

    /** False where the library can't load (a PC running the tests). */
    val available: Boolean get() = loaded

    /**
     * Blocks until done. [fd] is an open file, read from its start. [trackLanguages] ("ja,jpn")
     * picks the audio track; [spokenLanguage] ("ja") is what's said, or null to let Whisper tell.
     * [translate] writes English, whatever is spoken. Returns [OK] or one of the other results.
     */
    fun listen(
        fd: Int, trackLanguages: String?, spokenLanguage: String?, model: String, vad: String,
        translate: Boolean, threads: Int, listener: Listener,
    ): Int = if (!loaded) FAILED else nativeRun(fd, trackLanguages, spokenLanguage, model, vad, translate, threads, listener)

    @JvmStatic
    @JvmName("run")
    private external fun nativeRun(
        fd: Int, trackLanguages: String?, spokenLanguage: String?, model: String, vad: String,
        translate: Boolean, threads: Int, listener: Listener,
    ): Int
}
