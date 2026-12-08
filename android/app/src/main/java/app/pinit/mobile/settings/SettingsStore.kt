package app.pinit.mobile.settings

import android.content.Context
import app.pinit.mobile.BuildConfig
import org.json.JSONArray

private const val PREFS_NAME = "pinit_settings"
private const val KEY_SERVER_URL = "server_url"
private const val KEY_SECONDARY_SERVER_URL = "secondary_server_url"
private const val KEY_LIBRARY_ETAG = "library_etag"
private const val KEY_SYNC_ETAG = "sync_etag"
private const val KEY_LAST_SYNCED_AT = "last_synced_at"
private const val KEY_DATA_SAVER = "data_saver"
private const val KEY_SHOW_TITLES = "show_titles"
private const val KEY_RECENT_SEARCHES = "recent_searches"
private const val KEY_UPDATE_CHANNEL = "update_channel"
private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
private const val KEY_USE_REMOTE_SERVER = "use_remote_server"
private const val KEY_GITHUB_TOKEN = "github_token"
private const val KEY_SHAKE_TO_REPORT = "shake_to_report"
private const val MAX_RECENT_SEARCHES = 10

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_SERVER_URL, normalizeServerUrl(value)).apply()
        }

    var secondaryServerUrl: String
        get() = prefs.getString(KEY_SECONDARY_SERVER_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_SECONDARY_SERVER_URL, normalizeServerUrl(value)).apply()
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

    var updateChannel: String
        get() = normalizeChannel(prefs.getString(KEY_UPDATE_CHANNEL, BuildConfig.UPDATE_CHANNEL) ?: BuildConfig.UPDATE_CHANNEL)
        set(value) {
            prefs.edit().putString(KEY_UPDATE_CHANNEL, normalizeChannel(value)).apply()
        }

    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()
        }

    var useRemoteServer: Boolean
        get() = prefs.getBoolean(KEY_USE_REMOTE_SERVER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_USE_REMOTE_SERVER, value).apply()
        }

    var githubToken: String
        get() = prefs.getString(KEY_GITHUB_TOKEN, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_GITHUB_TOKEN, value.trim()).apply()
        }

    var shakeToReport: Boolean
        get() = prefs.getBoolean(KEY_SHAKE_TO_REPORT, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHAKE_TO_REPORT, value).apply()
        }

    fun applyImportedPreferences(imported: ImportedPreferences) {
        val editor = prefs.edit()
        imported.dataSaver?.let { editor.putBoolean(KEY_DATA_SAVER, it) }
        imported.showTitles?.let { editor.putBoolean(KEY_SHOW_TITLES, it) }
        imported.updateChannel?.let { editor.putString(KEY_UPDATE_CHANNEL, normalizeChannel(it)) }
        imported.autoCheckUpdates?.let { editor.putBoolean(KEY_AUTO_CHECK_UPDATES, it) }
        imported.shakeToReport?.let { editor.putBoolean(KEY_SHAKE_TO_REPORT, it) }
        editor.apply()
    }

    fun resetToDefaults() {
        prefs.edit()
            .putBoolean(KEY_DATA_SAVER, true)
            .putBoolean(KEY_SHOW_TITLES, true)
            .putString(KEY_UPDATE_CHANNEL, normalizeChannel(BuildConfig.UPDATE_CHANNEL))
            .putBoolean(KEY_AUTO_CHECK_UPDATES, true)
            .putBoolean(KEY_SHAKE_TO_REPORT, true)
            .putBoolean(KEY_USE_REMOTE_SERVER, false)
            .remove(KEY_RECENT_SEARCHES)
            .apply()
    }

    val recentSearches: List<String>
        get() = readRecentSearches()

    fun addRecentSearch(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        val updated = buildList(MAX_RECENT_SEARCHES) {
            add(clean)
            for (existing in readRecentSearches()) {
                if (size >= MAX_RECENT_SEARCHES) break
                if (!existing.equals(clean, ignoreCase = true)) add(existing)
            }
        }
        writeRecentSearches(updated)
    }

    fun removeRecentSearch(query: String) {
        val clean = query.trim()
        val updated = readRecentSearches().filterNot { it.equals(clean, ignoreCase = true) }
        writeRecentSearches(updated)
    }

    fun clearRecentSearches() {
        prefs.edit().remove(KEY_RECENT_SEARCHES).apply()
    }

    fun clearSyncState() {
        prefs.edit()
            .remove(KEY_LIBRARY_ETAG)
            .remove(KEY_SYNC_ETAG)
            .remove(KEY_LAST_SYNCED_AT)
            .apply()
    }

    private fun readRecentSearches(): List<String> {
        val raw = prefs.getString(KEY_RECENT_SEARCHES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val item = array.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun normalizeChannel(raw: String): String =
        if (raw.equals("nightly", ignoreCase = true)) "nightly" else "stable"

    private fun writeRecentSearches(queries: List<String>) {
        val array = JSONArray()
        for (query in queries) array.put(query)
        prefs.edit().putString(KEY_RECENT_SEARCHES, array.toString()).apply()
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
