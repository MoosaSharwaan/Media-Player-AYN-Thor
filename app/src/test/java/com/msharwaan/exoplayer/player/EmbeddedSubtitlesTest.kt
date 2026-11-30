package com.msharwaan.exoplayer.player

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.msharwaan.exoplayer.data.AppDatabase
import com.msharwaan.exoplayer.data.MediaFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * Subtitles inside the video file reach the top screen. The files in resources/media are
 * 5-second clips with "Hello from the file" from 0.2 s to 4.5 s; image-pgs.mkv has a white
 * box instead (made by media/src/make_pgs.py).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EmbeddedSubtitlesTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private class Played(val label: String, val lines: List<String>, val images: List<ImageCue>, val signs: List<SignCue> = emptyList())

    /** Plays [name] through the app's player to its end and records what the top screen was given. */
    private fun play(name: String): Played {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val path = File(javaClass.classLoader!!.getResource("media/$name")!!.toURI())
        val id = runBlocking {
            db.library().insertFile(MediaFile(0, "file://${path.absolutePath}", "", name, path.length(), 1, "MOVIE", "m:t:", "T", null, null, null, false))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val model = PlayerModel(context, scope, db, PlaybackHolder(context), scope, {}, {})
        val lines = mutableListOf<String>()
        val images = mutableListOf<ImageCue>()
        val signs = mutableListOf<SignCue>()
        model.open(id)
        // To the end of the clip, however busy the machine running the tests is (at most 20 s).
        for (i in 0 until 200) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
            model.subtitle.value?.let { if (lines.lastOrNull() != it) lines += it }
            images += model.subtitleImages.value.filter { it !in images }
            signs += model.subtitleSigns.value.filter { it !in signs }
            if (model.player.playbackState == androidx.media3.common.Player.STATE_ENDED) break
        }
        val label = model.ui.value.subtitleLabel
        model.player.release()
        return Played(label, lines, images, signs)
    }

    @Test
    fun srtInsideMkv() {
        val played = play("text-srt.mkv")
        assertEquals("EN · SRT", played.label)
        assertEquals(listOf("Hello from the file"), played.lines)
    }

    @Test
    fun assInsideMkv() {
        val played = play("text-ass.mkv")
        assertEquals("EN · ASS", played.label)
        assertEquals(listOf("Hello from the file"), played.lines)
    }

    /**
     * Anime-style ASS: a drawing (shape numbers), a sign at \pos(320,90) of 640 × 360 laid twice
     * for outline and fill, and the dialogue. Only the dialogue is in the bottom line, the sign
     * once at its spot, and no numbers anywhere.
     */
    @Test
    fun assDrawingsAndSigns() {
        val played = play("text-ass-signs.mkv")
        assertEquals(listOf("Hello from the file"), played.lines)
        val sign = played.signs.single()
        assertEquals("Head Spa", sign.text)
        assertEquals(0.5f, sign.x, 0.01f)
        assertEquals(0.25f, sign.y, 0.01f)
        assertEquals(0.5f, sign.anchorX, 0.01f)
    }

    @Test
    fun drawingsAreNotText() {
        assertTrue(TextCues.isDrawing("m 830 203 l 848 177 l 954 166 l 1008 182 l 1011 190"))
        assertTrue(TextCues.isDrawing("m 0 0 b 10 -5 20 5.5 30 0 l 30 30"))
        assertEquals(false, TextCues.isDrawing("Head Spa"))
        assertEquals(false, TextCues.isDrawing("m 5 minutes left"))
    }

    /** Opens [name] and waits until its tracks are known. */
    private fun opened(name: String): Pair<PlayerModel, Long> {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val path = File(javaClass.classLoader!!.getResource("media/$name")!!.toURI())
        val id = runBlocking {
            db.library().insertFile(MediaFile(0, "file://${path.absolutePath}", "", name, path.length(), 1, "MOVIE", "m:t:", "T", null, null, null, false))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val model = PlayerModel(context, scope, db, PlaybackHolder(context), scope, {}, {})
        model.open(id)
        for (i in 0 until 100) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
            if (!model.player.currentTracks.isEmpty) break
        }
        return model to id
    }

    /** Make English subtitles (D58): offered in Start's menu only when there are none in English. */
    @Test
    fun makeEnglishSubtitlesRow() {
        val (withEnglish, _) = opened("text-srt.mkv")
        assertEquals(null, withEnglish.ui.value.makeSubtitles)
        withEnglish.player.release()

        val (model, id) = opened("audio-tracks.mkv")
        assertEquals("Make from audio", model.ui.value.makeSubtitles)
        var asked: Pair<Long, String?>? = null
        model.onMakeSubtitles = { f, language -> asked = f to language }
        model.onAction(com.msharwaan.exoplayer.input.PadAction.START)
        repeat(20) { model.onAction(com.msharwaan.exoplayer.input.PadAction.DOWN) }
        assertEquals("the last row", PlaybackSettings.Row.entries.size, model.ui.value.panelRow)
        model.onAction(com.msharwaan.exoplayer.input.PadAction.A)
        assertEquals(id, asked?.first)
        // While they're made, the row shows how far it's got, and A stops.
        var stopped = false
        model.onStopMakingSubtitles = { stopped = true }
        model.showMakerStatus(id, "Listening… 42 %")
        assertEquals("Listening… 42 %", model.ui.value.makeSubtitles)
        model.onAction(com.msharwaan.exoplayer.input.PadAction.A)
        assertTrue(stopped)
        // Made: they're added and picked, and the row goes.
        model.showMakerStatus(null, null)
        model.addSubtitle(com.msharwaan.exoplayer.data.SubtitleFile(1, id, "file:///none.srt", "T.en-audio.srt", "en", "made"))
        assertEquals("EN · From audio", model.ui.value.subtitleLabel)
        assertEquals(null, model.ui.value.makeSubtitles)
        assertEquals(PlaybackSettings.Row.entries.size - 1, model.ui.value.panelRow)
        model.player.release()
    }

    /** A video whose subtitles were made from its sound (D58) opens and shows them. */
    @Test
    fun aVideoWithMadeSubtitlesOpens() {
        val lines = (0 until 400).map { i -> com.msharwaan.exoplayer.speech.Line(i * 3_000L, i * 3_000L + 2_500, "Line $i, with a comma — and ♪ music, \"quotes\" & 😊.") }
        val srt = File(context.cacheDir, "T.en-audio.srt").apply { writeText(com.msharwaan.exoplayer.speech.MadeSubtitles.toSrt(com.msharwaan.exoplayer.speech.MadeSubtitles.clean(lines))) }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val path = File(javaClass.classLoader!!.getResource("media/audio-tracks.mkv")!!.toURI())
        val id = runBlocking {
            db.library().insertFile(MediaFile(0, "file://${path.absolutePath}", "", "T.mkv", path.length(), 1, "MOVIE", "m:t:", "T", null, null, null, false))
        }
        runBlocking {
            db.library().insertSubtitles(
                listOf(
                    com.msharwaan.exoplayer.data.SubtitleFile(mediaFileId = id, uri = "file://${srt.absolutePath}", fileName = "T.en-audio.srt", language = "en", source = "made"),
                    // The same file found by the next scan.
                    com.msharwaan.exoplayer.data.SubtitleFile(mediaFileId = id, uri = "file://${srt.absolutePath}", fileName = "T.en-audio.srt", language = "en-audio"),
                ),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val model = PlayerModel(context, scope, db, PlaybackHolder(context), scope, {}, {})
        model.open(id)
        var shown: String? = null
        for (i in 0 until 60) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
            if (shown == null) shown = model.subtitle.value
        }
        assertEquals("EN · From audio", model.ui.value.subtitleLabel)
        assertTrue(shown, shown?.startsWith("Line ") == true)
        model.player.release()
    }

    @Test
    fun movTextInsideMp4() {
        val played = play("text-movtext.mp4")
        assertEquals("EN · Text", played.label)
        assertEquals(listOf("Hello from the file"), played.lines)
    }

    @Test
    fun pgsPictureInsideMkv() {
        val played = play("image-pgs.mkv")
        assertEquals("EN · PGS", played.label)
        assertEquals(1, played.images.size)
        // A 200 × 40 box at (60, 120) on a 320 × 180 frame.
        val cue = played.images.single()
        assertEquals(200, cue.bitmap.width)
        assertEquals(60f / 320, cue.left, 0.01f)
        assertEquals(120f / 180, cue.top, 0.01f)
        assertEquals(200f / 320, cue.width, 0.01f)
        assertEquals(40f / 180, cue.height!!, 0.01f)
        assertTrue(played.lines.isEmpty())
    }
}
