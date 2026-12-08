package app.pinit.mobile.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import app.pinit.mobile.BuildConfig
import app.pinit.mobile.net.PinitClient
import org.json.JSONObject
import java.io.File

private const val UPDATES_DIR = "updates"
private const val APK_FILENAME = "pinit-android.apk"
private const val APK_MIME = "application/vnd.android.package-archive"

data class ReleaseInfo(
    val version: String,
    val versionCode: Int,
    val commit: String,
    val publishedAt: String,
    val notes: String,
    val hasApk: Boolean,
    val apkSize: Long,
)

data class UpdateStatus(
    val channel: String,
    val latest: ReleaseInfo?,
    val androidUpdateAvailable: Boolean,
    val checkedAt: Long,
    val error: String?,
)

fun parseUpdateStatus(json: String): UpdateStatus {
    val obj = JSONObject(json)
    val latestObj = obj.optJSONObject("latest")
    val latest = latestObj?.let {
        ReleaseInfo(
            version = it.optString("version", ""),
            versionCode = it.optInt("versionCode", 0),
            commit = it.optString("commit", ""),
            publishedAt = it.optString("publishedAt", ""),
            notes = it.optString("notes", "").trim(),
            hasApk = it.optBoolean("hasApk", false),
            apkSize = it.optLong("apkSize", 0L),
        )
    }
    val error = if (obj.isNull("error")) null else obj.optString("error", "").ifBlank { null }
    return UpdateStatus(
        channel = obj.optString("channel", "stable"),
        latest = latest,
        androidUpdateAvailable = obj.optBoolean("androidUpdateAvailable", false),
        checkedAt = obj.optLong("checkedAt", 0L),
        error = error,
    )
}

class AppUpdater(
    private val context: Context,
    private val client: PinitClient,
) {
    private val updatesDir = File(context.cacheDir, UPDATES_DIR)

    suspend fun check(channel: String, force: Boolean = false): Result<UpdateStatus> =
        client.checkUpdate(
            channel = channel,
            currentVersion = BuildConfig.VERSION_NAME,
            currentVersionCode = BuildConfig.VERSION_CODE,
            force = force,
        )

    suspend fun download(
        channel: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> {
        cleanOldApks()
        val destFile = File(updatesDir, APK_FILENAME)
        return client.downloadApk(channel, destFile, onProgress)
    }

    fun canInstallPackages(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun launchInstaller(apkFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun cleanOldApks() {
        updatesDir.mkdirs()
        updatesDir.listFiles()?.forEach { it.delete() }
    }
}
