package com.msharwaan.exoplayer.diagnostics

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last crash, written down as it happens (D61): Android only records that the app crashed,
 * not where. Kept in the app's own files, shown in Diagnostics, and shared from there when you
 * choose to; never sent anywhere by itself (D32).
 */
object CrashLog {
    private const val NAME = "last-crash.txt"
    private const val SEEN = "last-crash.seen"

    /** Catches every uncaught error first, writes it down, then lets Android end the app as usual. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    internal fun write(context: Context, thread: Thread, error: Throwable) {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        val text = buildString {
            append("Exo Player ").append(version).append(" · ").append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE).append('\n')
            append(SimpleDateFormat("MMM d HH:mm:ss", Locale.ENGLISH).format(Date())).append(" · thread ").append(thread.name).append('\n')
            append(trace.take(12_000))
        }
        File(context.filesDir, NAME).writeText(text)
        File(context.filesDir, SEEN).delete()
    }

    /** The last crash's report, or null when none was written. */
    fun last(context: Context): String? = File(context.filesDir, NAME).takeIf { it.exists() }?.readText()

    /** True once per crash: the first start after it, so it can be mentioned. */
    fun unseen(context: Context): Boolean {
        if (!File(context.filesDir, NAME).exists()) return false
        val seen = File(context.filesDir, SEEN)
        if (seen.exists()) return false
        seen.writeText("1")
        return true
    }
}
