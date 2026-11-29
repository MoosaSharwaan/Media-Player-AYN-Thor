package com.msharwaan.exoplayer.speech

import android.content.Context
import android.net.Uri
import com.msharwaan.exoplayer.data.AppDatabase
import com.msharwaan.exoplayer.data.SubtitleFile
import com.msharwaan.exoplayer.library.SubtitleSaving
import com.msharwaan.exoplayer.online.BackgroundWork
import com.msharwaan.exoplayer.online.Online
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Make English subtitles (D58): only when you press it, for one video at a time. Downloads the
 * listening model the first time (the only time it goes online), then reads the video's sound,
 * finds the speech and has Whisper write it in English, translating as it listens when the
 * speech is in another language. The result is saved next to the video as "Name.en-audio.srt"
 * and shows in the Subtitles list as "EN · From audio".
 */
class SubtitleMaker(
    private val context: Context,
    private val db: AppDatabase,
    private val work: BackgroundWork,
    private val online: Online,
    private val models: SpeechModels = SpeechModels(File(context.filesDir, "speech")),
    private val engine: Engine = Engine.Native,
) {
    /** What runs the listening; the PC tests put a stand-in here. */
    fun interface Engine {
        fun listen(fd: Int, trackLanguages: String?, spokenLanguage: String?, model: String, vad: String, translate: Boolean, listener: SpeechNative.Listener): Int

        object Native : Engine {
            override fun listen(fd: Int, trackLanguages: String?, spokenLanguage: String?, model: String, vad: String, translate: Boolean, listener: SpeechNative.Listener) =
                SpeechNative.listen(fd, trackLanguages, spokenLanguage, model, vad, translate, THREADS, listener)
        }
    }

    /** The video being worked on and how far it is ("Listening… 42 %"); null when idle. */
    data class Status(val fileId: Long, val text: String)

    private val _status = MutableStateFlow<Status?>(null)
    val status: StateFlow<Status?> = _status.asStateFlow()

    private val _made = MutableSharedFlow<SubtitleFile>(extraBufferCapacity = 2, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Each finished subtitle, so the player can switch to it if its video is open. */
    val made: SharedFlow<SubtitleFile> = _made.asSharedFlow()

    private val cancelled = AtomicBoolean(false)

    /** Which video is being worked on, kept on disk: still there at the next start means the app died mid-run. */
    private val marker = context.getSharedPreferences("speech", Context.MODE_PRIVATE)

    /**
     * Once, at start: if the app ended while making subtitles, why (from Android's record of how
     * the app last ended), so it can be said and reported. Null when the last run finished.
     */
    fun lastRunDied(): String? {
        val fileId = marker.getLong(KEY_RUNNING, 0L)
        if (fileId == 0L) return null
        marker.edit().remove(KEY_RUNNING).apply()
        val why = if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) null else runCatching {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()?.let { e ->
                listOfNotNull(reasonName(e.reason), e.description?.take(120)).joinToString(": ")
            }
        }.getOrNull()
        return "Making English subtitles stopped when the app closed unexpectedly" + (why?.let { " ($it)" } ?: "") +
            ". Nothing was saved; the video is fine. Press it again to retry."
    }

    private fun reasonName(reason: Int): String = when (reason) {
        android.app.ApplicationExitInfo.REASON_CRASH -> "crash"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "out of memory"
        android.app.ApplicationExitInfo.REASON_ANR -> "not responding"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "stopped by Android"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much battery or CPU"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "closed"
        else -> "reason $reason"
    }

    /**
     * Starts on [fileId], whose sound is in [audioLanguage] ("ja") when the file says. Returns a
     * notice when it can't start, null when it has.
     */
    fun start(fileId: Long, audioLanguage: String?): String? {
        if (_status.value != null) return null
        if (engine === Engine.Native && !SpeechNative.available) return "Making subtitles isn't available on this device."
        if (work.busy) return "Fetch info is running. Make subtitles once it's done."
        if (!models.ready() && !online.isConnected()) {
            return "The first time, making subtitles downloads its listening model (${models.missingBytes() / 1_000_000} MB). Connect to the internet and press it again."
        }
        cancelled.set(false)
        val language = audioLanguage?.takeIf { it.isNotBlank() && it != "und" }?.lowercase()
        _status.value = Status(fileId, "Starting…")
        val started = work.start("Making English subtitles…", title = "English subtitles", maxRunMs = MAX_RUN_MS) { progress ->
            fun say(text: String) { _status.value = Status(fileId, text); progress(text) }
            marker.edit().putLong(KEY_RUNNING, fileId).commit()
            try {
                make(fileId, language, ::say)
            } catch (e: Exception) {
                "Making subtitles didn't work for this video."
            } finally {
                marker.edit().remove(KEY_RUNNING).commit()
                _status.value = null
            }
        }
        if (!started) { _status.value = null; return "Something else is running. Try again when it's done." }
        return null
    }

    /** Stops after the line it's on; nothing is saved. */
    fun stop() = cancelled.set(true)

    private suspend fun make(fileId: Long, language: String?, say: (String) -> Unit): String {
        if (!models.ready()) {
            say("Downloading the listening model (once)… 0 %")
            try {
                var last = -1
                models.download(online.http, { p -> if (p != last) { last = p; say("Downloading the listening model (once)… $p %") } }, cancelled::get)
            } catch (e: IOException) {
                return if (cancelled.get()) STOPPED else "The listening model didn't download. Check the connection and press Make English subtitles again."
            }
        }
        val dao = db.library()
        val f = dao.file(fileId) ?: return "That video is gone."
        val lines = mutableListOf<Line>()
        var heard: String? = null
        var lastText = ""
        // Runs on the native thread: nothing here may throw back into it.
        val listener = object : SpeechNative.Listener {
            override fun onProgress(stage: Int, percent: Int) {
                val text = if (stage == SpeechNative.STAGE_AUDIO) "Reading the sound… $percent %" else "Listening… $percent %"
                if (text != lastText) { lastText = text; runCatching { say(text) } }
            }
            override fun onSegment(startMs: Long, endMs: Long, text: String) { lines += Line(startMs, endMs, text) }
            override fun onLanguage(code: String) { heard = code }
            override fun isCancelled(): Boolean = cancelled.get()
        }
        val result = try {
            context.contentResolver.openFileDescriptor(Uri.parse(f.uri), "r")?.use { pfd ->
                engine.listen(
                    pfd.fd, trackLanguagesOf(language), language?.takeIf { it.length == 2 }, models.whisper.path, models.vad.path,
                    translate = language != "en", listener = listener,
                )
            } ?: return "The video couldn't be opened."
        } catch (e: Exception) {
            return "The video couldn't be opened."
        }
        when (result) {
            SpeechNative.OK -> Unit
            SpeechNative.CANCELLED -> return STOPPED
            SpeechNative.NO_AUDIO -> return "There's no sound in this video that can be read."
            SpeechNative.NO_MODEL -> { models.forget(); return "The listening model wouldn't load; it downloads again next time." }
            else -> return "Making subtitles didn't work for this video."
        }
        val clean = MadeSubtitles.clean(lines)
        if (clean.isEmpty()) return "No speech was found to write down."
        val bytes = MadeSubtitles.toSrt(clean).toByteArray()
        val name = f.fileName.substringBeforeLast('.') + ".$SUFFIX.srt"
        val saved = SubtitleSaving.nextToVideo(context, f, name, bytes)
        val uri = saved ?: SubtitleSaving.inApp(context, f, "$SUFFIX.srt", bytes)
        val row = SubtitleFile(mediaFileId = f.id, uri = uri.toString(), fileName = name, language = "en", source = SOURCE)
        val id = dao.insertSubtitles(listOf(row)).firstOrNull() ?: 0L
        _made.tryEmit(row.copy(id = id))
        val from = heard?.takeIf { it != "en" }?.let { " from " + Locale(it).getDisplayLanguage(Locale.ENGLISH) }.orEmpty()
        return "English subtitles made$from: ${clean.size} lines, in the Subtitles list as EN · From audio."
    }

    companion object {
        /** "Name.en-audio.srt", told apart from subtitles made by people. */
        const val SUFFIX = "en-audio"
        const val SOURCE = "made"
        /** The Thor's four fast cores; the rest keep the app and Android smooth. */
        const val THREADS = 4
        /** A long film on the Thor: well under this. The wake lock never outlives it. */
        const val MAX_RUN_MS = 3 * 60 * 60 * 1000L
        private const val STOPPED = "Stopped making subtitles. Nothing was saved."
        private const val KEY_RUNNING = "running"

        /** "ja" → "ja,jpn": the tags an audio track's language can be written with. */
        fun trackLanguagesOf(language: String?): String? {
            if (language.isNullOrBlank()) return null
            val three = runCatching { Locale(language).isO3Language }.getOrNull().orEmpty()
            return listOf(language, three).filter { it.isNotEmpty() }.distinct().joinToString(",")
        }
    }
}
