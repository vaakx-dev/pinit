package app.pinit.mobile.util

import android.content.Context
import app.pinit.mobile.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val CRASH_FILE = "last_crash.txt"

object CrashGuard {
    @Volatile
    private var installed = false
    @Volatile
    private var crashFile: File? = null

    fun install(context: Context) {
        AppLog.init(context)
        val dir = AppLog.logDirectory() ?: File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
        crashFile = File(dir, CRASH_FILE)
        if (installed) return
        installed = true

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            writeCrashSummary(thread, throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun peekPendingCrash(): String? {
        val file = crashFile ?: return null
        if (!file.exists()) return null
        return runCatching { file.readText().trim().ifBlank { null } }.getOrNull()
    }

    fun clearPendingCrash() {
        runCatching { crashFile?.delete() }
    }

    private fun writeCrashSummary(thread: Thread, throwable: Throwable) {
        val file = crashFile ?: return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val summary = buildString {
            appendLine("Time: $timestamp")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Thread: ${thread.name}")
            appendLine("Error: ${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}")
            appendLine()
            append(throwable.stackTraceToString().take(4000))
        }
        val redacted = AppLog.redact(summary)
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(redacted)
        }
        AppLog.error("CrashGuard", "Uncaught exception on ${thread.name}", throwable)
    }
}
