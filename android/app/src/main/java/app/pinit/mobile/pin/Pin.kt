package app.pinit.mobile.pin

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

private val PINIMG_SIZE_SEGMENT = Regex("/(originals|1200x|736x|564x|474x|236x)/")

data class Pin(
    val id: String,
    val title: String,
    val image: String,
    val smallImage: String,
    val largeImage: String,
    val originalImage: String,
    val width: Int,
    val height: Int,
    val link: String?,
    val color: String,
    val folderIds: List<String> = emptyList(),
    val savedAt: Long = 0L,
) {
    fun aspectRatio(): Float {
        if (width <= 0 || height <= 0) return 0.78f
        return (width.toFloat() / height.toFloat()).coerceIn(0.45f, 1.85f)
    }

    fun placeholderColor(): Int = runCatching {
        Color.parseColor(color)
    }.getOrDefault(0xFF1F1F1F.toInt())

    fun thumbUrl(baseUrl: String, targetWidth: Int, compact: Boolean = true): String {
        val raw = if (compact) {
            smallImage.ifBlank { image.ifBlank { largeImage.ifBlank { originalImage } } }
        } else {
            largeImage.ifBlank { image.ifBlank { originalImage.ifBlank { smallImage } } }
        }
        val resolved = resolveUrl(baseUrl, raw)
        if (resolved.contains("/uploads/")) {
            val width = if (compact) targetWidth.coerceIn(160, 480) else (targetWidth * 2).coerceIn(480, 1200)
            val sep = if (resolved.contains("?")) "&" else "?"
            return "$resolved${sep}w=$width"
        }
        if (resolved.contains("pinimg.com/")) {
            val bucket = if (compact) "/236x/" else "/474x/"
            return PINIMG_SIZE_SEGMENT.replace(resolved, bucket)
        }
        return resolved
    }

    fun fullUrl(baseUrl: String): String {
        val raw = originalImage.ifBlank { largeImage.ifBlank { image.ifBlank { smallImage } } }
        return resolveUrl(baseUrl, raw)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("image", image)
        put("smallImage", smallImage)
        put("largeImage", largeImage)
        put("originalImage", originalImage)
        put("width", width)
        put("height", height)
        if (link != null) put("link", link) else put("link", JSONObject.NULL)
        put("color", color)
    }
}

data class Folder(
    val id: String,
    val name: String,
    val parentId: String?,
)

data class Board(
    val id: String,
    val name: String,
)

data class Library(
    val folders: List<Folder>,
    val boards: List<Board>,
    val pins: Map<String, Pin>,
    val folderPins: Map<String, List<String>>,
    val boardPins: Map<String, List<String>>,
) {
    fun pinsForFilter(filter: LibraryFilter): List<Pin> = when (filter) {
        LibraryFilter.All -> pins.values.sortedByDescending { it.savedAt }
        is LibraryFilter.ByFolder -> (folderPins[filter.folderId] ?: emptyList()).mapNotNull { pins[it] }
        is LibraryFilter.ByBoard -> (boardPins[filter.boardId] ?: emptyList()).mapNotNull { pins[it] }
    }

    companion object {
        val EMPTY = Library(emptyList(), emptyList(), emptyMap(), emptyMap(), emptyMap())
    }
}

sealed interface LibraryFilter {
    data object All : LibraryFilter
    data class ByFolder(val folderId: String, val name: String) : LibraryFilter
    data class ByBoard(val boardId: String, val name: String) : LibraryFilter
}

data class Page(
    val pins: List<Pin>,
    val bookmark: String?,
)

data class SyncStatus(
    val running: Boolean,
    val syncedAt: Long?,
    val error: String?,
)

data class ImportResult(
    val kind: String,
    val imported: Int,
    val folderName: String?,
)

fun resolveUrl(baseUrl: String, path: String): String {
    if (
        path.startsWith("http://") ||
        path.startsWith("https://") ||
        path.startsWith("file://") ||
        path.startsWith("content://")
    ) {
        return path
    }
    val cleanBase = baseUrl.trimEnd('/')
    val cleanPath = if (path.startsWith("/")) path else "/$path"
    return "$cleanBase$cleanPath"
}

fun parsePin(obj: JSONObject): Pin {
    val folderIds = buildList {
        val arr = obj.optJSONArray("folderIds")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "")
                if (id.isNotEmpty()) add(id)
            }
        }
    }
    return Pin(
        id = obj.optString("id", ""),
        title = obj.optString("title", ""),
        image = obj.optString("image", ""),
        smallImage = obj.optString("smallImage", ""),
        largeImage = obj.optString("largeImage", ""),
        originalImage = obj.optString("originalImage", ""),
        width = obj.optInt("width", 1).coerceAtLeast(1),
        height = obj.optInt("height", 1).coerceAtLeast(1),
        link = if (obj.isNull("link")) null else obj.optString("link", "").ifBlank { null },
        color = obj.optString("color", "#20232D").ifBlank { "#20232D" },
        folderIds = folderIds,
        savedAt = obj.optLong("savedAt", 0L),
    )
}

fun parsePage(json: String): Page {
    val obj = JSONObject(json)
    val arr = obj.optJSONArray("pins") ?: JSONArray()
    val pins = buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            add(parsePin(item))
        }
    }
    val bookmark = if (obj.isNull("bookmark")) null else obj.optString("bookmark", "").ifBlank { null }
    return Page(pins, bookmark)
}

fun parseLibrary(json: String): Library {
    val obj = JSONObject(json)
    val folders = parseFolders(obj.optJSONArray("folders"))
    val boards = parseBoards(obj.optJSONArray("boards"))
    val pins = parsePinMap(obj.optJSONObject("pins"))
    val folderPins = parseIdLists(obj.optJSONObject("folderPins"))
    val boardPins = parseIdLists(obj.optJSONObject("boardPins"))
    return Library(folders, boards, pins, folderPins, boardPins)
}

fun parseSyncStatus(json: String): SyncStatus {
    val obj = JSONObject(json)
    val syncedAt = if (obj.isNull("syncedAt")) null else obj.optLong("syncedAt", 0L)
    val error = if (obj.isNull("error")) null else obj.optString("error", "").ifBlank { null }
    return SyncStatus(
        running = obj.optBoolean("running", false),
        syncedAt = syncedAt,
        error = error,
    )
}

fun parseImportResult(json: String): ImportResult {
    val obj = JSONObject(json)
    val folderName = if (obj.isNull("folderName")) null else obj.optString("folderName", "").ifBlank { null }
    return ImportResult(
        kind = obj.optString("kind", "pin"),
        imported = obj.optInt("imported", 0),
        folderName = folderName,
    )
}

private fun parseFolders(arr: JSONArray?): List<Folder> {
    if (arr == null) return emptyList()
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val parentId = if (item.isNull("parentId")) null else item.optString("parentId", "").ifBlank { null }
            add(Folder(item.optString("id", ""), item.optString("name", ""), parentId))
        }
    }
}

private fun parseBoards(arr: JSONArray?): List<Board> {
    if (arr == null) return emptyList()
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            add(Board(item.optString("id", ""), item.optString("name", "")))
        }
    }
}

private fun parsePinMap(obj: JSONObject?): Map<String, Pin> {
    if (obj == null) return emptyMap()
    val result = LinkedHashMap<String, Pin>(obj.length())
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val item = obj.optJSONObject(key) ?: continue
        result[key] = parsePin(item)
    }
    return result
}

private fun parseIdLists(obj: JSONObject?): Map<String, List<String>> {
    if (obj == null) return emptyMap()
    val result = LinkedHashMap<String, List<String>>(obj.length())
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val arr = obj.optJSONArray(key) ?: continue
        val ids = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "")
                if (id.isNotEmpty()) add(id)
            }
        }
        result[key] = ids
    }
    return result
}
