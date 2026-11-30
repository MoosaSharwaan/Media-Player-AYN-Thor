package com.msharwaan.exoplayer

import com.msharwaan.exoplayer.player.PreviewPrefs
import com.msharwaan.exoplayer.player.Preview
import android.app.Application
import com.msharwaan.exoplayer.diagnostics.CrashLog
import com.msharwaan.exoplayer.data.AppDatabase
import com.msharwaan.exoplayer.library.LibraryPrefs
import com.msharwaan.exoplayer.library.LibraryScanner
import com.msharwaan.exoplayer.player.PlaybackHolder
import com.msharwaan.exoplayer.online.BackgroundWork
import com.msharwaan.exoplayer.speech.SubtitleMaker
import com.msharwaan.exoplayer.online.Online
import com.msharwaan.exoplayer.settings.DisplayPrefs
import com.msharwaan.exoplayer.settings.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** The application. Holds nothing that runs in the background (decision D32). */
class ExoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Where a crash happened, written down for Diagnostics (D61).
        CrashLog.install(this)
    }

    val db: AppDatabase by lazy { AppDatabase.create(this) }
    val prefs: LibraryPrefs by lazy { LibraryPrefs(this) }
    val scanner: LibraryScanner by lazy { LibraryScanner(this, db) }
    val playback: PlaybackHolder by lazy { PlaybackHolder(this) }
    /** For writes that must finish even while a screen or the app closes (the last saved position). */
    val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** API keys and the OpenSubtitles login, entered in Settings. */
    val secrets: Secrets by lazy { Secrets(this) }
    /** Refresh rate per screen, chosen in Settings. */
    val displayPrefs: DisplayPrefs by lazy { DisplayPrefs(this) }
    val previewPrefs: PreviewPrefs by lazy { PreviewPrefs(this) }
    /** Moments of the focused movie or episode behind its details (D51). */
    val preview: Preview by lazy { Preview(this, db, previewPrefs) }
    /** Fetch info, Fix match and Find subtitles: only when you press them (D32). */
    val online: Online by lazy { Online(this, db, secrets) }
    /** Fetch info, kept going when you leave the app (D48). */
    val work: BackgroundWork by lazy { BackgroundWork(this) }
    /** Make English subtitles from the sound, kept going when you leave the app (D58). */
    val maker: SubtitleMaker by lazy { SubtitleMaker(this, db, work, online) }
}
