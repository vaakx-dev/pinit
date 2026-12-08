package app.pinit.mobile.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import app.pinit.mobile.pin.Folder
import app.pinit.mobile.pin.Library
import app.pinit.mobile.pin.Pin
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val DB_NAME = "pinit_local_library.db"
private const val DB_VERSION = 1
private const val DEFAULT_PIN_COLOR = "#20232D"

private const val PIN_COLUMNS = """
    id, title, image, small_image, large_image, original_image,
    width, height, source_url, color, created_at
"""

class LocalLibraryStore(
    context: Context,
    private val mediaStore: LocalMediaStore = LocalMediaStore(context),
) {
    private val dbHelper = LibraryDbHelper(context.applicationContext)
    private val lock = Any()
    private val revisionCounter = AtomicLong(0L)

    fun revision(): Long = revisionCounter.get()

    fun getLibrary(): Library = synchronized(lock) {
        val db = dbHelper.readableDatabase
        val folders = readAllFolders(db)
        val membership = readAllMemberships(db)
        val pins = readAllPins(db, membership.pinToFolders)
        Library(
            folders = folders,
            boards = emptyList(),
            pins = pins,
            folderPins = membership.folderToPins,
            boardPins = emptyMap(),
        )
    }

    fun createFolder(name: String, parentId: String? = null): Folder = synchronized(lock) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Folder name cannot be blank" }
        val cleanParent = parentId?.trim()?.ifBlank { null }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("id", id)
            put("name", cleanName)
            put("parent_id", cleanParent)
            put("created_at", now)
        }
        dbHelper.writableDatabase.insertOrThrow("folders", null, values)
        bumpRevision()
        Folder(id = id, name = cleanName, parentId = cleanParent)
    }

    fun renameFolder(folderId: String, name: String) {
        synchronized(lock) {
            val cleanName = name.trim()
            require(cleanName.isNotEmpty()) { "Folder name cannot be blank" }
            val values = ContentValues().apply { put("name", cleanName) }
            val updated = dbHelper.writableDatabase.update(
                "folders",
                values,
                "id = ?",
                arrayOf(folderId),
            )
            if (updated > 0) bumpRevision()
        }
    }

    fun deleteFolder(folderId: String) {
        synchronized(lock) {
            val db = dbHelper.writableDatabase
            val deleted = inTransaction(db) {
                val parentId = queryFolderParent(db, folderId)
                val reparentValues = ContentValues().apply { put("parent_id", parentId) }
                db.update("folders", reparentValues, "parent_id = ?", arrayOf(folderId))
                db.delete("pin_folders", "folder_id = ?", arrayOf(folderId))
                db.delete("folders", "id = ?", arrayOf(folderId))
            }
            if (deleted > 0) bumpRevision()
        }
    }

    fun savePin(pin: Pin, folderId: String): Pin = synchronized(lock) {
        val saved = upsertPinAndAssignFolder(pin, folderId)
        bumpRevision()
        saved
    }

    fun addPinToFolder(pin: Pin, folderId: String) {
        synchronized(lock) {
            upsertPinAndAssignFolder(pin, folderId)
            bumpRevision()
        }
    }

    fun removePinFromFolder(pinId: String, folderId: String) {
        synchronized(lock) {
            val deleted = dbHelper.writableDatabase.delete(
                "pin_folders",
                "pin_id = ? AND folder_id = ?",
                arrayOf(pinId, folderId),
            )
            if (deleted > 0) bumpRevision()
        }
    }

    fun movePin(pinId: String, fromFolderId: String?, toFolderId: String) {
        synchronized(lock) {
            val db = dbHelper.writableDatabase
            inTransaction(db) {
                if (!fromFolderId.isNullOrBlank() && fromFolderId != toFolderId) {
                    db.delete(
                        "pin_folders",
                        "pin_id = ? AND folder_id = ?",
                        arrayOf(pinId, fromFolderId),
                    )
                }
                insertMembership(db, pinId, toFolderId, System.currentTimeMillis())
            }
            bumpRevision()
        }
    }

    fun deletePin(pinId: String) {
        val localUris = synchronized(lock) {
            val db = dbHelper.writableDatabase
            val outcome = inTransaction(db) {
                val uris = queryLocalUris(db, pinId)
                db.delete("pin_folders", "pin_id = ?", arrayOf(pinId))
                val removed = db.delete("pins", "id = ?", arrayOf(pinId))
                DeletePinOutcome(removed > 0, uris)
            }
            if (outcome.removed) bumpRevision()
            outcome.localUris
        }
        for (uri in localUris) {
            mediaStore.deleteImage(uri)
        }
    }

    fun searchPins(query: String): List<Pin> = synchronized(lock) {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return@synchronized emptyList()
        val pattern = "%${escapeLike(needle)}%"
        val db = dbHelper.readableDatabase
        val sql = """
            SELECT DISTINCT p.id, p.title, p.image, p.small_image, p.large_image,
                p.original_image, p.width, p.height, p.source_url, p.color, p.created_at
            FROM pins p
            LEFT JOIN pin_folders pf ON pf.pin_id = p.id
            LEFT JOIN folders f ON f.id = pf.folder_id
            WHERE LOWER(COALESCE(p.title, '')) LIKE ? ESCAPE '\'
               OR LOWER(COALESCE(p.description, '')) LIKE ? ESCAPE '\'
               OR LOWER(COALESCE(p.domain, '')) LIKE ? ESCAPE '\'
               OR LOWER(COALESCE(f.name, '')) LIKE ? ESCAPE '\'
            ORDER BY p.created_at DESC
        """.trimIndent()
        val rawPins = db.rawQuery(sql, arrayOf(pattern, pattern, pattern, pattern)).use { cursor ->
            readPinRows(cursor)
        }
        attachFolderIds(db, rawPins)
    }

    fun getSeedPins(limit: Int = 20): List<Pin> = synchronized(lock) {
        if (limit <= 0) return@synchronized emptyList()
        val db = dbHelper.readableDatabase
        val sql = "SELECT $PIN_COLUMNS FROM pins ORDER BY created_at DESC LIMIT ?"
        val rawPins = db.rawQuery(sql, arrayOf(limit.toString())).use { cursor ->
            readPinRows(cursor)
        }
        attachFolderIds(db, rawPins)
    }

    fun close() {
        synchronized(lock) {
            dbHelper.close()
        }
    }

    private fun upsertPinAndAssignFolder(pin: Pin, folderId: String): Pin {
        val db = dbHelper.writableDatabase
        val now = System.currentTimeMillis()
        val pinId = pin.id.ifBlank { "local-${UUID.randomUUID()}" }
        return inTransaction(db) {
            val existingCreatedAt = queryPinCreatedAt(db, pinId)
            val createdAt = existingCreatedAt ?: if (pin.savedAt > 0L) pin.savedAt else now
            val values = pinContentValues(pin, pinId, createdAt)
            if (existingCreatedAt != null) {
                db.update("pins", values, "id = ?", arrayOf(pinId))
            } else {
                db.insertOrThrow("pins", null, values)
            }
            if (folderId.isNotBlank()) {
                insertMembership(db, pinId, folderId, now)
            }
            val folderIds = queryPinFolderIds(db, pinId)
            pin.copy(
                id = pinId,
                width = pin.width.coerceAtLeast(1),
                height = pin.height.coerceAtLeast(1),
                color = pin.color.ifBlank { DEFAULT_PIN_COLOR },
                folderIds = folderIds,
                savedAt = createdAt,
            )
        }
    }

    private fun bumpRevision(): Long = revisionCounter.incrementAndGet()
}

private data class MembershipIndex(
    val folderToPins: Map<String, List<String>>,
    val pinToFolders: Map<String, List<String>>,
)

private data class DeletePinOutcome(
    val removed: Boolean,
    val localUris: List<String>,
)

private class LibraryDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE folders (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                parent_id TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE pins (
                id TEXT PRIMARY KEY,
                title TEXT,
                description TEXT,
                image TEXT,
                small_image TEXT,
                large_image TEXT,
                original_image TEXT,
                width INTEGER,
                height INTEGER,
                color TEXT,
                source_url TEXT,
                domain TEXT,
                is_local INTEGER DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE pin_folders (
                pin_id TEXT NOT NULL,
                folder_id TEXT NOT NULL,
                added_at INTEGER NOT NULL,
                PRIMARY KEY (pin_id, folder_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_pin_folders_folder_added ON pin_folders(folder_id, added_at DESC)")
        db.execSQL("CREATE INDEX idx_pins_created_at ON pins(created_at DESC)")
        db.execSQL("CREATE INDEX idx_folders_parent ON folders(parent_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

private inline fun <T> inTransaction(db: SQLiteDatabase, block: () -> T): T {
    db.beginTransaction()
    return try {
        val result = block()
        db.setTransactionSuccessful()
        result
    } finally {
        db.endTransaction()
    }
}

private fun readAllFolders(db: SQLiteDatabase): List<Folder> {
    val sql = "SELECT id, name, parent_id FROM folders ORDER BY created_at ASC, name COLLATE NOCASE ASC"
    return db.rawQuery(sql, null).use { cursor ->
        buildList(cursor.count) {
            while (cursor.moveToNext()) {
                add(
                    Folder(
                        id = cursor.getString(0),
                        name = cursor.getString(1),
                        parentId = if (cursor.isNull(2)) null else cursor.getString(2),
                    ),
                )
            }
        }
    }
}

private fun readAllMemberships(db: SQLiteDatabase): MembershipIndex {
    val folderToPins = LinkedHashMap<String, MutableList<String>>()
    val pinToFolders = LinkedHashMap<String, MutableList<String>>()
    val sql = "SELECT pin_id, folder_id FROM pin_folders ORDER BY added_at DESC"
    db.rawQuery(sql, null).use { cursor ->
        while (cursor.moveToNext()) {
            val pinId = cursor.getString(0)
            val folderId = cursor.getString(1)
            folderToPins.getOrPut(folderId) { mutableListOf() }.add(pinId)
            pinToFolders.getOrPut(pinId) { mutableListOf() }.add(folderId)
        }
    }
    return MembershipIndex(folderToPins, pinToFolders)
}

private fun readAllPins(db: SQLiteDatabase, pinToFolders: Map<String, List<String>>): Map<String, Pin> {
    val sql = "SELECT $PIN_COLUMNS FROM pins ORDER BY created_at DESC"
    return db.rawQuery(sql, null).use { cursor ->
        val result = LinkedHashMap<String, Pin>(cursor.count)
        while (cursor.moveToNext()) {
            val pin = readPinFromCursor(cursor)
            result[pin.id] = pin.copy(folderIds = pinToFolders[pin.id].orEmpty())
        }
        result
    }
}

private fun readPinRows(cursor: Cursor): List<Pin> = buildList(cursor.count) {
    while (cursor.moveToNext()) {
        add(readPinFromCursor(cursor))
    }
}

private fun readPinFromCursor(cursor: Cursor): Pin = Pin(
    id = cursor.getString(0).orEmpty(),
    title = cursor.getString(1).orEmpty(),
    image = cursor.getString(2).orEmpty(),
    smallImage = cursor.getString(3).orEmpty(),
    largeImage = cursor.getString(4).orEmpty(),
    originalImage = cursor.getString(5).orEmpty(),
    width = cursor.getInt(6).coerceAtLeast(1),
    height = cursor.getInt(7).coerceAtLeast(1),
    link = if (cursor.isNull(8)) null else cursor.getString(8).ifBlank { null },
    color = cursor.getString(9).orEmpty().ifBlank { DEFAULT_PIN_COLOR },
    folderIds = emptyList(),
    savedAt = cursor.getLong(10),
)

private fun attachFolderIds(db: SQLiteDatabase, pins: List<Pin>): List<Pin> {
    if (pins.isEmpty()) return pins
    val pinToFolders = HashMap<String, MutableList<String>>(pins.size)
    for (chunk in pins.chunked(500)) {
        val placeholders = chunk.joinToString(",") { "?" }
        val args = chunk.map { it.id }.toTypedArray()
        val sql = "SELECT pin_id, folder_id FROM pin_folders WHERE pin_id IN ($placeholders) ORDER BY added_at DESC"
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                val pinId = cursor.getString(0)
                val folderId = cursor.getString(1)
                pinToFolders.getOrPut(pinId) { mutableListOf() }.add(folderId)
            }
        }
    }
    return pins.map { pin -> pin.copy(folderIds = pinToFolders[pin.id].orEmpty()) }
}

private fun queryFolderParent(db: SQLiteDatabase, folderId: String): String? =
    db.rawQuery("SELECT parent_id FROM folders WHERE id = ?", arrayOf(folderId)).use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    }

private fun queryPinCreatedAt(db: SQLiteDatabase, pinId: String): Long? =
    db.rawQuery("SELECT created_at FROM pins WHERE id = ?", arrayOf(pinId)).use { cursor ->
        if (cursor.moveToFirst()) cursor.getLong(0) else null
    }

private fun queryPinFolderIds(db: SQLiteDatabase, pinId: String): List<String> =
    db.rawQuery(
        "SELECT folder_id FROM pin_folders WHERE pin_id = ? ORDER BY added_at DESC",
        arrayOf(pinId),
    ).use { cursor ->
        buildList(cursor.count) {
            while (cursor.moveToNext()) {
                add(cursor.getString(0))
            }
        }
    }

private fun queryLocalUris(db: SQLiteDatabase, pinId: String): List<String> =
    db.rawQuery(
        "SELECT is_local, image, small_image, large_image, original_image FROM pins WHERE id = ?",
        arrayOf(pinId),
    ).use { cursor ->
        if (!cursor.moveToFirst() || cursor.getInt(0) != 1) return@use emptyList()
        buildList {
            for (index in 1..4) {
                val value = if (cursor.isNull(index)) null else cursor.getString(index)
                if (!value.isNullOrBlank() && value.startsWith("file://")) add(value)
            }
        }.distinct()
    }

private fun insertMembership(db: SQLiteDatabase, pinId: String, folderId: String, addedAt: Long) {
    val values = ContentValues().apply {
        put("pin_id", pinId)
        put("folder_id", folderId)
        put("added_at", addedAt)
    }
    db.insertWithOnConflict("pin_folders", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

private fun pinContentValues(pin: Pin, pinId: String, createdAt: Long): ContentValues =
    ContentValues().apply {
        put("id", pinId)
        put("title", pin.title)
        put("image", pin.image)
        put("small_image", pin.smallImage)
        put("large_image", pin.largeImage)
        put("original_image", pin.originalImage)
        put("width", pin.width.coerceAtLeast(1))
        put("height", pin.height.coerceAtLeast(1))
        put("color", pin.color.ifBlank { DEFAULT_PIN_COLOR })
        put("source_url", pin.link)
        put("domain", extractDomain(pin.link))
        put("is_local", if (isLocalPin(pin)) 1 else 0)
        put("created_at", createdAt)
    }

private fun isLocalPin(pin: Pin): Boolean =
    pin.image.startsWith("file://") ||
        pin.smallImage.startsWith("file://") ||
        pin.largeImage.startsWith("file://") ||
        pin.originalImage.startsWith("file://")

private fun extractDomain(link: String?): String? {
    if (link.isNullOrBlank()) return null
    return Uri.parse(link).host?.lowercase(Locale.US)?.removePrefix("www.")?.ifBlank { null }
}

private fun escapeLike(value: String): String =
    value
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
