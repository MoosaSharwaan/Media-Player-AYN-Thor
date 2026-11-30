package com.msharwaan.exoplayer.diagnostics

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import android.view.KeyEvent
import com.msharwaan.exoplayer.input.PadAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The v0 measurements, as a hidden page inside the app (Select + Start opens it).
 *
 * Each line answers one of the plan's "questions only the real Thor can answer":
 * display modes, per-screen dimming, which codecs are hardware decoded, firmware build,
 * and which window receives which key.
 */
class DiagnosticsModel(private val context: Context) {

    data class DisplayInfo(
        val id: Int,
        val name: String,
        val flags: String,
        val state: String,
        val current: String,
        val modes: List<Mode>,
    )

    data class Mode(val id: Int, val label: String)

    data class Codec(val mime: String, val name: String, val hardware: Boolean)

    /** Buttons on the bottom screen, in D-pad order. */
    enum class Test(val label: String) {
        DIM_BOTTOM("Dim bottom window to 1%"),
        UNDIM_BOTTOM("Undo bottom dim"),
        NEXT_MODE("Top screen: next display mode"),
        RESET_MODE("Top screen: default mode"),
        CLEAR_LOG("Clear key log"),
        SHARE_CRASH("Share crash report"),
    }

    /** The last crash written down by [CrashLog]: what failed and where (D61). */
    val lastCrash: String? get() = CrashLog.last(context)

    private val _displays = MutableStateFlow(readDisplays())
    val displays: StateFlow<List<DisplayInfo>> = _displays.asStateFlow()

    val codecs: List<Codec> by lazy { readCodecs() }

    /** The audio formats the app's own FFmpeg plays when the Thor has no decoder for them (D28). */
    val ffmpegAudio: String by lazy {
        ffmpegFormats("audio/ac3" to "AC3", "audio/eac3" to "E-AC3", "audio/vnd.dts" to "DTS", "audio/true-hd" to "TrueHD", "audio/flac" to "FLAC", "audio/opus" to "Opus")
    }

    /** The video formats it plays: the old ones Android garbles or lacks, and 10-bit H.264 (D49). */
    val ffmpegVideo: String by lazy {
        ffmpegFormats(
            "video/mp4v-es" to "Xvid/DivX", "video/mp43" to "DivX 3", "video/mpeg2" to "MPEG-2", "video/mpeg" to "MPEG-1",
            "video/3gpp" to "H.263", "video/mjpeg" to "Motion JPEG", "video/avc" to "H.264 (10-bit)",
        )
    }

    private fun ffmpegFormats(vararg formats: Pair<String, String>): String = runCatching {
        if (!androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()) return@runCatching "not available"
        formats.filter { (mime, _) -> androidx.media3.decoder.ffmpeg.FfmpegLibrary.supportsFormat(mime) }
            .joinToString(", ") { it.second }.ifEmpty { "no formats" }
    }.getOrElse { "not available" }

    /** The app's version first, so a photo of this page says which build is installed. */
    val firmware: String = "Exo Player ${appVersion()} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.DISPLAY}"

    /**
     * How the app last ended, newest first, from Android's own record (kept across updates): a
     * crash on the Thor can be read here and reported without a computer.
     */
    val lastExits: List<String> by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@lazy emptyList()
        runCatching {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            val time = java.text.SimpleDateFormat("MMM d HH:mm", java.util.Locale.ENGLISH)
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5).map { e ->
                val reason = when (e.reason) {
                    android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW MEMORY"
                    android.app.ApplicationExitInfo.REASON_ANR -> "NOT RESPONDING"
                    android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNAL ${e.status}"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "TOO MUCH CPU"
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by you"
                    android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "force stopped"
                    android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "exited"
                    else -> "reason ${e.reason}"
                }
                val memory = e.pss.takeIf { it > 0 }?.let { " · ${it / 1024} MB" }.orEmpty()
                "${time.format(java.util.Date(e.timestamp))}  $reason$memory  ${e.description.orEmpty().take(160)}"
            }
        }.getOrDefault(emptyList())
    }

    private fun appVersion(): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"

    private val _keyLog = MutableStateFlow<List<String>>(emptyList())
    val keyLog: StateFlow<List<String>> = _keyLog.asStateFlow()

    private val _focus = MutableStateFlow(0)
    val focus: StateFlow<Int> = _focus.asStateFlow()

    /** Brightness requested for the bottom window: -1 means "system default". */
    private val _bottomBrightness = MutableStateFlow(-1f)
    val bottomBrightness: StateFlow<Float> = _bottomBrightness.asStateFlow()

    /** Display mode requested for the top window: 0 means "let the system choose". */
    private val _topModeId = MutableStateFlow(0)
    val topModeId: StateFlow<Int> = _topModeId.asStateFlow()

    fun refreshDisplays() { _displays.value = readDisplays() }

    fun logKey(event: KeyEvent, window: String) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return
        val line = "${KeyEvent.keyCodeToString(event.keyCode)} → $window (device: ${event.device?.name ?: "?"})"
        _keyLog.value = (listOf(line) + _keyLog.value).take(8)
    }

    fun onAction(action: PadAction): Boolean {
        val tests = Test.entries
        when (action) {
            PadAction.UP -> _focus.value = (_focus.value - 1).coerceAtLeast(0)
            PadAction.DOWN -> _focus.value = (_focus.value + 1).coerceAtMost(tests.size - 1)
            PadAction.A -> run(tests[_focus.value])
            else -> return false
        }
        return true
    }

    fun run(test: Test) {
        when (test) {
            Test.DIM_BOTTOM -> _bottomBrightness.value = 0.01f
            Test.UNDIM_BOTTOM -> _bottomBrightness.value = -1f
            Test.NEXT_MODE -> {
                val modes = _displays.value.firstOrNull { it.id == Display.DEFAULT_DISPLAY }?.modes.orEmpty()
                if (modes.isNotEmpty()) {
                    val index = modes.indexOfFirst { it.id == _topModeId.value }
                    _topModeId.value = modes[(index + 1) % modes.size].id
                }
            }
            Test.RESET_MODE -> _topModeId.value = 0
            Test.CLEAR_LOG -> _keyLog.value = emptyList()
            // Only when you press it: Android's share sheet, to send the report wherever you choose.
            Test.SHARE_CRASH -> CrashLog.last(context)?.let { report ->
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "Exo Player crash report")
                    .putExtra(android.content.Intent.EXTRA_TEXT, report)
                runCatching {
                    context.startActivity(android.content.Intent.createChooser(send, "Share crash report").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    private fun readDisplays(): List<DisplayInfo> {
        val dm = context.getSystemService(DisplayManager::class.java)
        return dm.displays.map { d ->
            val flags = buildList {
                if (d.flags and Display.FLAG_PRESENTATION != 0) add("presentation")
                if (d.flags and Display.FLAG_PRIVATE != 0) add("private")
                if (d.flags and Display.FLAG_SECURE != 0) add("secure")
            }.joinToString(", ").ifEmpty { "none" }
            val mode = d.mode
            DisplayInfo(
                id = d.displayId,
                name = d.name ?: "?",
                flags = flags,
                state = when (d.state) {
                    Display.STATE_ON -> "on"
                    Display.STATE_OFF -> "off"
                    Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> "doze"
                    else -> "state ${d.state}"
                },
                current = "${mode.physicalWidth}×${mode.physicalHeight} @ ${"%.2f".format(mode.refreshRate)} Hz",
                modes = d.supportedModes.map {
                    Mode(it.modeId, "#${it.modeId} ${it.physicalWidth}×${it.physicalHeight} @ ${"%.2f".format(it.refreshRate)} Hz")
                },
            )
        }
    }

    private fun readCodecs(): List<Codec> {
        val wanted = listOf(
            "video/avc", "video/hevc", "video/x-vnd.on2.vp9", "video/av01",
            "audio/ac3", "audio/eac3", "audio/vnd.dts", "audio/true-hd",
        )
        val all = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }
        return wanted.map { mime ->
            val match = all.filter { info -> info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
            val best = match.firstOrNull { it.isHardwareAccelerated } ?: match.firstOrNull()
            Codec(mime, best?.name ?: "none", best?.isHardwareAccelerated == true)
        }
    }
}
