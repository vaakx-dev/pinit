package app.pinit.mobile.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import app.pinit.mobile.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val LOGS_DIR = "logs"
private const val LOG_FILE = "pinit.log"
private const val ROTATED_FILE = "pinit.log.1"
private const val MAX_LOG_BYTES = 2L * 1024L * 1024L

private val REDACT_PATTERNS = listOf(
    Regex("(github_pat_[A-Za-z0-9_]+|ghp_[A-Za-z0-9]+|gho_[A-Za-z0-9]+)"),
    Regex("(?i)(authorization\\s*[:=]\\s*(?:bearer|token)\\s+)[^\\s,;]+"),
    Regex("(?i)((?:token|secret|password|apikey|api_key)\\s*[:=]\\s*)[^\\s,;\"']+"),
    Regex("/data/(?:user/\\d+|data)/[^\\s/]+"),
    Regex("[A-Za-z]:\\\\Users\\\\[^\\\\\\s]+"),
    Regex("/home/[^/\\s]+"),
)

object AppLog {
    private val lock = Any()
    @Volatile
    private var logDir: File? = null

    fun init(context: Context) {
        logDir = File(context.applicationContext.filesDir, LOGS_DIR).apply { mkdirs() }
    }

    fun info(tag: String, message: String) {
        append("I", tag, message)
    }

    fun warn(tag: String, message: String) {
        append("W", tag, message)
    }

    fun error(tag: String, message: String, throwable: Throwable? = null) {
        val suffix = throwable?.let { "\n${it.stackTraceToString()}" }.orEmpty()
        append("E", tag, message + suffix)
    }

    fun redact(raw: String): String {
        var result = raw
        result = REDACT_PATTERNS[0].replace(result, "[redacted-token]")
        result = REDACT_PATTERNS[1].replace(result, "$1[redacted]")
        result = REDACT_PATTERNS[2].replace(result, "$1[redacted]")
        result = REDACT_PATTERNS[3].replace(result, "<app-data>")
        result = REDACT_PATTERNS[4].replace(result, "<user-dir>")
        result = REDACT_PATTERNS[5].replace(result, "<home>")
        return result
    }

    fun readTail(maxChars: Int = 24_000): String = synchronized(lock) {
        val dir = logDir ?: return ""
        val current = File(dir, LOG_FILE)
        val previous = File(dir, ROTATED_FILE)
        val combined = buildString {
            if (previous.exists()) append(previous.readText())
            if (current.exists()) append(current.readText())
        }
        val trimmed = if (combined.length > maxChars) combined.takeLast(maxChars) else combined
        redact(trimmed)
    }

    fun buildDiagnosticsSummary(context: Context, extraLines: List<String> = emptyList()): String {
        val metrics = context.resources.displayMetrics
        val header = buildString {
            appendLine("Pinit Diagnostics")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.UPDATE_CHANNEL})")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Screen: ${metrics.widthPixels}x${metrics.heightPixels} (${metrics.densityDpi} dpi)")
            extraLines.forEach { appendLine(it) }
            appendLine()
            appendLine("Recent logs:")
        }
        val tail = readTail(16_000).ifBlank { "(no log entries yet)" }
        return redact(header + tail)
    }

    fun logDirectory(): File? = logDir

    private fun append(level: String, tag: String, message: String) {
        val dir = logDir ?: return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "$timestamp $level/$tag: ${redact(message)}\n"
        synchronized(lock) {
            runCatching {
                dir.mkdirs()
                val current = File(dir, LOG_FILE)
                if (current.exists() && current.length() + line.length > MAX_LOG_BYTES) {
                    val rotated = File(dir, ROTATED_FILE)
                    if (rotated.exists()) rotated.delete()
                    current.renameTo(rotated)
                }
                current.appendText(line)
            }
        }
    }
}

fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean = false,
) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    manager.setPrimaryClip(clip)
}
