package app.pinit.mobile.settings

import android.content.Context

private const val PREFS_NAME = "pinit_settings"
private const val KEY_SERVER_URL = "server_url"
private const val KEY_LIBRARY_ETAG = "library_etag"
private const val KEY_SYNC_ETAG = "sync_etag"
private const val KEY_LAST_SYNCED_AT = "last_synced_at"
private const val KEY_DATA_SAVER = "data_saver"
private const val KEY_SHOW_TITLES = "show_titles"

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, normalizeServerUrl(value)).apply()
        }

    var libraryEtag: String?
        get() = prefs.getString(KEY_LIBRARY_ETAG, null)
        set(value) {
            prefs.edit().putString(KEY_LIBRARY_ETAG, value).apply()
        }

    var syncEtag: String?
        get() = prefs.getString(KEY_SYNC_ETAG, null)
        set(value) {
            prefs.edit().putString(KEY_SYNC_ETAG, value).apply()
        }

    var lastSyncedAt: Long
        get() = prefs.getLong(KEY_LAST_SYNCED_AT, -1L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_SYNCED_AT, value).apply()
        }

    var dataSaver: Boolean
        get() = prefs.getBoolean(KEY_DATA_SAVER, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DATA_SAVER, value).apply()
        }

    var showTitles: Boolean
        get() = prefs.getBoolean(KEY_SHOW_TITLES, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_TITLES, value).apply()
        }

    fun clearSyncState() {
        prefs.edit()
            .remove(KEY_LIBRARY_ETAG)
            .remove(KEY_SYNC_ETAG)
            .remove(KEY_LAST_SYNCED_AT)
            .apply()
    }
}

fun normalizeServerUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "http://$trimmed"
    }
}
