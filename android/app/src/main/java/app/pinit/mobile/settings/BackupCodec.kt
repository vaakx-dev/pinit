package app.pinit.mobile.settings

import app.pinit.mobile.pin.Folder
import app.pinit.mobile.pin.Library
import app.pinit.mobile.pin.Pin
import org.json.JSONArray
import org.json.JSONObject

private const val BACKUP_APP = "pinit"
private const val BACKUP_FORMAT_VERSION = 1

data class ImportedBackup(
    val settings: ImportedPreferences,
    val folders: List<Folder>,
    val pins: List<Pin>,
)

data class ImportedPreferences(
    val dataSaver: Boolean?,
    val showTitles: Boolean?,
    val updateChannel: String?,
    val autoCheckUpdates: Boolean?,
    val shakeToReport: Boolean?,
)

object BackupCodec {
    fun encode(settings: SettingsStore, library: Library): String {
        val root = JSONObject()
        root.put("app", BACKUP_APP)
        root.put("format", BACKUP_FORMAT_VERSION)
        root.put("exportedAt", System.currentTimeMillis())

        val prefs = JSONObject().apply {
            put("dataSaver", settings.dataSaver)
            put("showTitles", settings.showTitles)
            put("updateChannel", settings.updateChannel)
            put("autoCheckUpdates", settings.autoCheckUpdates)
            put("shakeToReport", settings.shakeToReport)
        }
        root.put("preferences", prefs)

        val foldersArray = JSONArray()
        library.folders.forEach { folder ->
            foldersArray.put(
                JSONObject().apply {
                    put("id", folder.id)
                    put("name", folder.name)
                    if (folder.parentId != null) put("parentId", folder.parentId)
                },
            )
        }
        root.put("folders", foldersArray)

        val pinsArray = JSONArray()
        library.pins.values.forEach { pin ->
            pinsArray.put(
                JSONObject().apply {
                    put("id", pin.id)
                    put("title", pin.title)
                    put("image", pin.image)
                    put("smallImage", pin.smallImage)
                    put("largeImage", pin.largeImage)
                    put("originalImage", pin.originalImage)
                    put("width", pin.width)
                    put("height", pin.height)
                    if (pin.link != null) put("link", pin.link)
                    put("color", pin.color)
                    put("savedAt", pin.savedAt)
                    put("folderIds", JSONArray(pin.folderIds))
                },
            )
        }
        root.put("pins", pinsArray)
        return root.toString(2)
    }

    fun decode(rawText: String): Result<ImportedBackup> = runCatching {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        require(cleaned.isNotEmpty()) { "Backup file is empty." }

        val root = JSONObject(cleaned)
        val appId = root.optString("app", "")
        require(appId == BACKUP_APP) { "This file is not a Pinit backup." }

        val format = root.optInt("format", -1)
        if (format > BACKUP_FORMAT_VERSION) {
            throw IllegalArgumentException(
                "This backup was created by a newer version of Pinit. Update Pinit before importing it.",
            )
        }
        if (format < 1) {
            throw IllegalArgumentException("Unrecognized backup format.")
        }

        val prefsObj = root.optJSONObject("preferences")
        val prefs = ImportedPreferences(
            dataSaver = prefsObj?.takeIf { it.has("dataSaver") }?.optBoolean("dataSaver"),
            showTitles = prefsObj?.takeIf { it.has("showTitles") }?.optBoolean("showTitles"),
            updateChannel = prefsObj?.takeIf { it.has("updateChannel") }?.optString("updateChannel"),
            autoCheckUpdates = prefsObj?.takeIf { it.has("autoCheckUpdates") }?.optBoolean("autoCheckUpdates"),
            shakeToReport = prefsObj?.takeIf { it.has("shakeToReport") }?.optBoolean("shakeToReport"),
        )

        val folders = parseFolders(root.optJSONArray("folders"))
        val pins = parsePins(root.optJSONArray("pins"))
        ImportedBackup(settings = prefs, folders = folders, pins = pins)
    }

    private fun parseFolders(arr: JSONArray?): List<Folder> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (index in 0 until arr.length()) {
                val obj = arr.optJSONObject(index) ?: continue
                val id = obj.optString("id", "").trim()
                val name = obj.optString("name", "").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                val parentId = if (obj.isNull("parentId")) null else obj.optString("parentId", "").ifBlank { null }
                add(Folder(id = id, name = name, parentId = parentId))
            }
        }
    }

    private fun parsePins(arr: JSONArray?): List<Pin> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (index in 0 until arr.length()) {
                val obj = arr.optJSONObject(index) ?: continue
                val id = obj.optString("id", "").trim()
                val image = obj.optString("image", "").trim()
                if (id.isEmpty() || image.isEmpty()) continue
                val folderIds = buildList {
                    val fArr = obj.optJSONArray("folderIds")
                    if (fArr != null) {
                        for (j in 0 until fArr.length()) {
                            val fid = fArr.optString(j, "").trim()
                            if (fid.isNotEmpty()) add(fid)
                        }
                    }
                }
                add(
                    Pin(
                        id = id,
                        title = obj.optString("title", ""),
                        image = image,
                        smallImage = obj.optString("smallImage", image).ifBlank { image },
                        largeImage = obj.optString("largeImage", image).ifBlank { image },
                        originalImage = obj.optString("originalImage", image).ifBlank { image },
                        width = obj.optInt("width", 474).coerceAtLeast(1),
                        height = obj.optInt("height", 474).coerceAtLeast(1),
                        link = if (obj.isNull("link")) null else obj.optString("link", "").ifBlank { null },
                        color = obj.optString("color", "#20232D").ifBlank { "#20232D" },
                        folderIds = folderIds,
                        savedAt = obj.optLong("savedAt", 0L),
                    ),
                )
            }
        }
    }
}
