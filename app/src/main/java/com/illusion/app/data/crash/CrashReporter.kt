package com.illusion.app.data.crash

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.net.toUri
import com.illusion.app.BuildConfig
import java.io.File

/**
 * Local-only crash capture: writes the stack trace of any uncaught exception to a file in the
 * app's private storage, then hands off to the previous default handler (system crash dialog,
 * process death - unchanged). Nothing is ever sent anywhere automatically - this app is
 * offline-first by design (see CLAUDE.md), and a Crashlytics-style always-on remote reporter
 * would silently break that on every launch. [pendingReport] lets the UI notice a crash file
 * exists next launch and offer the user a one-tap share (email/Telegram/whatever they pick) -
 * their explicit action each time, not an automatic upload.
 */
object CrashReporter {
    private const val DIR_NAME = "crash_logs"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrashLog(appContext, throwable) }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrashLog(context: Context, throwable: Throwable) {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val header = buildString {
            appendLine("Illusion ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine()
        }
        // Captured right here, at the moment of the crash - by the time the user taps "Отправить"
        // next launch, whatever led up to it (an SMB error, a bad state transition) has long
        // scrolled out of the log buffer. Appended to the same file, not a separate capture step
        // later, so there's no window where the log could've already rotated it away.
        val log = buildString {
            appendLine()
            appendLine("--- Последние строки лога ---")
            append(recentLogcat())
        }
        File(dir, "crash_${System.currentTimeMillis()}.txt").writeText(header + throwable.stackTraceToString() + log)
    }

    /**
     * The app's own recent logcat output - no READ_LOGS permission needed, since Android restricts
     * an unprivileged app's `logcat` to only the lines its own process emitted (per-UID log
     * isolation, in effect since Android 4.1). `-d` dumps and exits instead of streaming, `-t`
     * caps it at the source so this never has to read/discard an unbounded stream.
     */
    private fun recentLogcat(maxLines: Int = 400): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-t", maxLines.toString(), "-v", "threadtime").start()
        process.inputStream.bufferedReader().readText().also { process.waitFor() }
    }.getOrElse { "(не удалось прочитать лог: ${it.message})" }

    /** The most recent unreported crash, if any - null once [clearAll] has been called. */
    fun pendingReport(context: Context): File? =
        File(context.filesDir, DIR_NAME).listFiles()?.maxByOrNull { it.lastModified() }

    /**
     * Clears every crash log, not just the one currently shown. A run that crashed repeatedly
     * (e.g. on every launch, before a fix landed) leaves several files behind - deleting only the
     * displayed one meant [pendingReport] immediately surfaced the next-oldest leftover, so the
     * dialog kept reappearing once per file instead of once per actual crash the user acted on.
     */
    fun clearAll(context: Context) {
        File(context.filesDir, DIR_NAME).listFiles()?.forEach { it.delete() }
    }

    /** A plain-text share sheet (email, Telegram, notes, ...) prefilled with the crash log - no FileProvider/manifest wiring needed for text this small. */
    fun shareIntent(file: File): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Illusion — отчёт о сбое")
            putExtra(Intent.EXTRA_TEXT, file.readText())
        }

    /** Opens a prefilled GitHub issue instead of an undirected Android share sheet. */
    fun feedbackIntent(kind: String): Intent {
        val header = "Illusion ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n\n"
        val title = if (kind == "bug") "Ошибка: " else "Предложение: "
        val uri = "https://github.com/maxim41291/illusion/issues/new".toUri().buildUpon()
            .appendQueryParameter("title", title)
            .appendQueryParameter("body", header)
            .apply { if (kind == "bug") appendQueryParameter("labels", "bug") }
            .build()
        return Intent(Intent.ACTION_VIEW, uri)
    }
}
