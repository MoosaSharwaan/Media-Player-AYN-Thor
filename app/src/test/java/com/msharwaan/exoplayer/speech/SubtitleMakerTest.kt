package com.msharwaan.exoplayer.speech

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.msharwaan.exoplayer.data.AppDatabase
import com.msharwaan.exoplayer.data.MediaFile
import com.msharwaan.exoplayer.data.SubtitleFile
import com.msharwaan.exoplayer.online.BackgroundWork
import com.msharwaan.exoplayer.online.Online
import com.msharwaan.exoplayer.settings.ReversingCrypto
import com.msharwaan.exoplayer.settings.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/**
 * Make English subtitles (D58) from the button to the saved file, with a stand-in for the native
 * listener (the real one ran on the same code on a PC: see PLAN D58).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtitleMakerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val work = BackgroundWork(context)
    private val online = Online(context, db, Secrets(context, ReversingCrypto()))

    /** Models already downloaded: files of the right size (their insides are the engine's business). */
    private fun readyModels(): SpeechModels {
        val dir = File(context.filesDir, "speech-test").apply { mkdirs() }
        SpeechModels.ALL.forEach { m -> RandomAccessFile(File(dir, m.name), "rw").use { it.setLength(m.size) } }
        return SpeechModels(dir).also { assertTrue(it.ready()) }
    }

    private fun video(): MediaFile {
        val file = File(context.cacheDir, "Frieren - 01.mkv").apply { writeBytes(ByteArray(1024)) }
        val id = runBlocking { db.library().insertFile(MediaFile(0, "file://${file.absolutePath}", "", file.name, file.length(), 1, "EPISODE", "s:frieren", "Frieren", 1, 1, null, true)) }
        return runBlocking { db.library().file(id)!! }
    }

    private class Asked(var tracks: String? = null, var spoken: String? = null, var translate: Boolean? = null)

    private fun waitFor(maker: SubtitleMaker) {
        for (i in 0 until 200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (maker.status.value == null && !work.busy) return
            Thread.sleep(25)
        }
        error("still running")
    }

    @Test
    fun makesSavesAndListsThem() {
        val asked = Asked()
        val engine = SubtitleMaker.Engine { _, tracks, spoken, _, _, translate, l ->
            asked.tracks = tracks; asked.spoken = spoken; asked.translate = translate
            l.onProgress(SpeechNative.STAGE_AUDIO, 100)
            l.onSegment(0, 900, " Please subscribe to my channel!")
            l.onSegment(19_900, 24_000, " Where are you going, Himmel?")
            l.onProgress(SpeechNative.STAGE_LISTEN, 50)
            l.onSegment(25_000, 27_000, " To see the meteor shower.")
            l.onLanguage("ja")
            SpeechNative.OK
        }
        val maker = SubtitleMaker(context, db, work, online, readyModels(), engine)
        val made = mutableListOf<SubtitleFile>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val collector = scope.launch { maker.made.collect { made += it } }
        val f = video()
        val finished = mutableListOf<String>()
        val endCollector = scope.launch { work.finished.collect { finished += it } }

        assertNull("started", maker.start(f.id, "ja"))
        assertNotNull(maker.status.value)
        waitFor(maker)

        assertEquals("ja,jpn", asked.tracks)
        assertEquals("ja", asked.spoken)
        assertEquals(true, asked.translate)
        val sub = runBlocking { db.library().subtitlesOf(f.id) }.single()
        assertEquals("en", sub.language)
        assertEquals(SubtitleMaker.SOURCE, sub.source)
        assertEquals("Frieren - 01.en-audio.srt", sub.fileName)
        val text = context.contentResolver.openInputStream(android.net.Uri.parse(sub.uri))!!.use { String(it.readBytes()) }
        assertTrue(text.contains("00:00:19,900 --> 00:00:24,000\nWhere are you going, Himmel?"))
        assertTrue("the invented line is gone", !text.contains("subscribe"))
        assertEquals(sub.uri, made.single().uri)
        assertEquals("English subtitles made from Japanese: 2 lines, in the Subtitles list as EN · From audio.", finished.single())
        collector.cancel(); endCollector.cancel()
    }

    @Test
    fun englishSpeechIsWrittenAsSaid() {
        var translate: Boolean? = null
        val maker = SubtitleMaker(context, db, work, online, readyModels()) { _, _, _, _, _, t, l -> translate = t; l.onSegment(0, 2_000, "Hello there."); SpeechNative.OK }
        maker.start(video().id, "en")
        waitFor(maker)
        assertEquals(false, translate)
    }

    @Test
    fun stoppingSavesNothing() {
        lateinit var maker: SubtitleMaker
        maker = SubtitleMaker(context, db, work, online, readyModels()) { _, _, _, _, _, _, l ->
            l.onSegment(0, 2_000, "Hello.")
            maker.stop()
            if (l.isCancelled()) SpeechNative.CANCELLED else SpeechNative.OK
        }
        val f = video()
        maker.start(f.id, null)
        waitFor(maker)
        assertTrue(runBlocking { db.library().subtitlesOf(f.id) }.isEmpty())
    }

    @Test
    fun withoutTheModelAndOfflineItSaysWhy() {
        val maker = SubtitleMaker(context, db, work, online, SpeechModels(File(context.filesDir, "none"))) { _, _, _, _, _, _, _ -> SpeechNative.OK }
        val notice = maker.start(video().id, "ja")
        // Robolectric has no network: the first run needs one, to download the model.
        assertTrue(notice!!, notice.contains("(190 MB)"))
        assertNull(maker.status.value)
    }
}
