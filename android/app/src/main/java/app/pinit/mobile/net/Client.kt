package app.pinit.mobile.net

import android.content.Context
import app.pinit.mobile.local.LocalLibraryStore
import app.pinit.mobile.local.LocalMediaStore
import app.pinit.mobile.pin.Folder
import app.pinit.mobile.pin.ImportResult
import app.pinit.mobile.pin.Library
import app.pinit.mobile.pin.Page
import app.pinit.mobile.pin.Pin
import app.pinit.mobile.pin.SyncStatus
import app.pinit.mobile.pin.parseImportResult
import app.pinit.mobile.pin.parseLibrary
import app.pinit.mobile.pin.parsePage
import app.pinit.mobile.pin.parsePin
import app.pinit.mobile.pin.parseSyncStatus
import app.pinit.mobile.settings.SettingsStore
import app.pinit.mobile.update.UpdateStatus
import app.pinit.mobile.update.parseUpdateStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Source
import okio.buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val HTTP_CACHE_BYTES = 25L * 1024L * 1024L
private const val HEALTH_TIMEOUT_SECONDS = 4L
private const val APK_DOWNLOAD_TIMEOUT_SECONDS = 120L
private const val DOWNLOAD_BUFFER_BYTES = 16 * 1024
private const val GITHUB_REPO = "vaakx-dev/pinit"
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)

data class LibraryFetch(
    val library: Library,
    val fromCache: Boolean,
)

class PinitClient(
    context: Context,
    private val settings: SettingsStore,
    val stats: DataStats,
) {
    private val jsonCacheDir = File(context.filesDir, "pinit_json_cache").apply { mkdirs() }
    private val httpCacheDir = File(context.cacheDir, "pinit_http_cache")
    private val activeSearchCall = AtomicReference<Call?>(null)

    @Volatile
    private var preferredBaseUrl: String? = null

    val http: OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(httpCacheDir, HTTP_CACHE_BYTES))
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .addNetworkInterceptor(ByteCountingInterceptor(stats))
        .build()

    private val healthHttp: OkHttpClient = http.newBuilder()
        .connectTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val downloadHttp: OkHttpClient = http.newBuilder()
        .readTimeout(APK_DOWNLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val localMedia = LocalMediaStore(context)
    private val localLibrary = LocalLibraryStore(context, localMedia)
    private val directPinterest = DirectPinterestClient(http)

    val isStandalone: Boolean
        get() = !settings.useRemoteServer || settings.serverUrl.isBlank()

    var secondaryBaseUrl: String?
        get() = settings.secondaryServerUrl.ifBlank { null }
        set(value) {
            settings.secondaryServerUrl = value.orEmpty()
        }

    fun close() {
        localLibrary.close()
    }

    suspend fun importLocalBackup(folders: List<Folder>, pins: List<Pin>): Result<Int> = runNetwork {
        val existing = localLibrary.getLibrary()
        val folderIdByName = existing.folders.associate { it.name.lowercase() to it.id }.toMutableMap()
        val remappedIds = mutableMapOf<String, String>()
        for (folder in folders) {
            val existingId = folderIdByName[folder.name.lowercase()]
            if (existingId != null) {
                remappedIds[folder.id] = existingId
            } else {
                val created = localLibrary.createFolder(folder.name, null)
                folderIdByName[created.name.lowercase()] = created.id
                remappedIds[folder.id] = created.id
            }
        }
        var importedPins = 0
        var fallbackFolderId: String? = null
        for (pin in pins) {
            val mappedFolders = pin.folderIds.mapNotNull { remappedIds[it] }.distinct()
            val primaryFolder = mappedFolders.firstOrNull() ?: run {
                fallbackFolderId ?: run {
                    val existing = folderIdByName["imported"]
                    val resolved = existing ?: localLibrary.createFolder("Imported", null).also {
                        folderIdByName[it.name.lowercase()] = it.id
                    }.id
                    fallbackFolderId = resolved
                    resolved
                }
            }
            localLibrary.savePin(pin, primaryFolder)
            mappedFolders.drop(1).forEach { extraFolder ->
                localLibrary.addPinToFolder(pin, extraFolder)
            }
            importedPins += 1
        }
        importedPins
    }

    fun baseUrl(): String {
        if (isStandalone) return ""
        val primary = settings.serverUrl
        val secondary = settings.secondaryServerUrl
        val preferred = preferredBaseUrl
        if (preferred != null && (preferred == primary || preferred == secondary)) {
            return preferred
        }
        return primary.ifBlank { secondary }
    }

    fun readCachedLibrary(): Library? {
        if (isStandalone) return runCatching { localLibrary.getLibrary() }.getOrNull()
        val file = File(jsonCacheDir, "library.json")
        if (!file.exists()) return null
        return runCatching { parseLibrary(file.readText()) }.getOrNull()
    }

    fun readCachedIdeas(): Page? {
        val file = File(jsonCacheDir, "ideas.json")
        if (!file.exists()) return null
        return runCatching { parsePage(file.readText()) }.getOrNull()
    }

    suspend fun checkServer(url: String): Result<SyncStatus> = runNetwork {
        val clean = url.trim().trimEnd('/')
        val request = Request.Builder().url("$clean/api/sync").get().build()
        execute(request) { response ->
            requireSuccess(response)
            stats.recordNetworkFetch()
            parseSyncStatus(response.body?.string().orEmpty())
        }
    }

    suspend fun checkHealth(): Boolean = withContext(Dispatchers.IO) {
        if (isStandalone) return@withContext true
        val candidates = candidateBaseUrls()
        for (candidate in candidates) {
            if (pingServer(candidate)) {
                preferredBaseUrl = candidate
                return@withContext true
            }
        }
        false
    }

    suspend fun triggerSync(): Result<Unit> = runNetwork {
        if (isStandalone) return@runNetwork Unit
        withFailover { base ->
            val request = Request.Builder().url("$base/api/sync").post(EMPTY_BODY).build()
            execute(request) { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
            }
        }
    }

    suspend fun syncLibrary(force: Boolean): Result<LibraryFetch> = runNetwork {
        if (isStandalone) {
            return@runNetwork LibraryFetch(localLibrary.getLibrary(), fromCache = true)
        }
        val cached = readCachedLibrary()
        withFailover { base ->
            if (!force && cached != null && !syncChanged(base)) {
                LibraryFetch(cached, fromCache = true)
            } else {
                fetchLibraryConditional(base, cached)
            }
        }
    }

    suspend fun ideas(bookmark: String?): Result<Page> = runNetwork {
        if (isStandalone) {
            val seeds = localLibrary.getSeedPins()
            return@runNetwork directPinterest.fetchIdeas(seeds, bookmark).getOrThrow()
        }
        val body = getJson("/api/feed/ideas", mapOf("bookmark" to bookmark))
        if (bookmark == null) {
            File(jsonCacheDir, "ideas.json").writeText(body)
        }
        parsePage(body)
    }

    suspend fun fetchIdeas(bookmark: String? = null): Result<Page> = ideas(bookmark)

    suspend fun fetchHomeFeed(bookmark: String? = null): Result<Page> = runNetwork {
        if (isStandalone) {
            return@runNetwork directPinterest.fetchExplore(null, bookmark).getOrThrow()
        }
        parsePage(getJson("/api/feed", mapOf("bookmark" to bookmark)))
    }

    suspend fun explore(bookmark: String?): Result<Page> =
        fetchExplore(category = null, bookmark = bookmark)

    suspend fun fetchExplore(category: String? = null, bookmark: String? = null): Result<Page> =
        runNetwork {
            if (isStandalone) {
                return@runNetwork directPinterest.fetchExplore(category, bookmark).getOrThrow()
            }
            parsePage(getJson("/api/explore", mapOf("category" to category, "bookmark" to bookmark)))
        }

    suspend fun search(query: String, bookmark: String?): Result<Page> = runNetwork {
        if (isStandalone) {
            return@runNetwork directPinterest.search(query, bookmark).getOrThrow()
        }
        cancelSearch()
        val body = getJson(
            path = "/api/search",
            query = mapOf("q" to query, "bookmark" to bookmark),
            callSlot = activeSearchCall,
        )
        parsePage(body)
    }

    fun cancelSearch() {
        activeSearchCall.getAndSet(null)?.cancel()
        directPinterest.cancelSearch()
    }

    suspend fun related(pinId: String, bookmark: String?): Result<Page> = runNetwork {
        if (isStandalone) {
            return@runNetwork directPinterest.related(pinId, bookmark).getOrThrow()
        }
        parsePage(getJson("/api/pins/$pinId/related", mapOf("bookmark" to bookmark)))
    }

    suspend fun createFolder(name: String, parentId: String? = null): Result<Folder> = runNetwork {
        if (isStandalone) {
            return@runNetwork localLibrary.createFolder(name, parentId)
        }
        val payload = JSONObject().apply {
            put("name", name)
            if (parentId != null) put("parentId", parentId) else put("parentId", JSONObject.NULL)
        }.toString()
        parseFolder(postJson("/api/folders", payload))
    }

    suspend fun renameFolder(folderId: String, name: String): Result<Unit> = runNetwork {
        if (isStandalone) {
            localLibrary.renameFolder(folderId, name)
            return@runNetwork Unit
        }
        val payload = JSONObject().put("name", name).toString()
        patchJson("/api/folders/$folderId", payload)
        Unit
    }

    suspend fun deleteFolder(folderId: String): Result<Unit> = runNetwork {
        if (isStandalone) {
            localLibrary.deleteFolder(folderId)
            return@runNetwork Unit
        }
        withFailover { base ->
            val request = Request.Builder().url("$base/api/folders/$folderId").delete().build()
            execute(request) { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
            }
        }
    }

    suspend fun addPinToFolder(pin: Pin, folderId: String): Result<Unit> = runNetwork {
        if (isStandalone) {
            localLibrary.addPinToFolder(pin, folderId)
            return@runNetwork Unit
        }
        val payload = JSONObject().put("pins", JSONArray().put(pin.toJson())).toString()
        postJson("/api/folders/$folderId/pins", payload)
        Unit
    }

    suspend fun movePin(pinId: String, fromFolderId: String, toFolderId: String): Result<Unit> =
        runNetwork {
            if (isStandalone) {
                localLibrary.movePin(pinId, fromFolderId, toFolderId)
                return@runNetwork Unit
            }
            val payload = JSONObject()
                .put("pinIds", JSONArray().put(pinId))
                .put("toFolderId", toFolderId)
                .toString()
            postJson("/api/folders/$fromFolderId/move-pins", payload)
            Unit
        }

    suspend fun removePinFromFolder(pinId: String, folderId: String): Result<Unit> = runNetwork {
        if (isStandalone) {
            localLibrary.removePinFromFolder(pinId, folderId)
            return@runNetwork Unit
        }
        val payload = JSONObject().put("pinIds", JSONArray().put(pinId)).toString()
        withFailover { base ->
            val request = Request.Builder()
                .url("$base/api/folders/$folderId/pins")
                .delete(payload.toRequestBody(JSON_MEDIA))
                .build()
            execute(request) { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
            }
        }
    }

    suspend fun importUrl(url: String, folderId: String?): Result<ImportResult> = runNetwork {
        if (isStandalone) {
            val pin = directPinterest.importUrl(url).getOrThrow()
            val folder = resolveLocalImportFolder(folderId)
            localLibrary.savePin(pin, folder.id)
            return@runNetwork ImportResult(kind = "pin", imported = 1, folderName = folder.name)
        }
        val payload = JSONObject().apply {
            put("url", url)
            if (!folderId.isNullOrBlank()) put("folderId", folderId)
        }.toString()
        parseImportResult(postJson("/api/import-url", payload))
    }

    suspend fun uploadImage(
        folderId: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        width: Int,
        height: Int,
    ): Result<Pin> = runNetwork {
        if (isStandalone) {
            val saved = localMedia.saveImage(bytes, filename)
            val title = filename.substringBeforeLast('.').trim()
            val localPin = Pin(
                id = "local-${UUID.randomUUID()}",
                title = title,
                image = saved.fileUri,
                smallImage = saved.thumbUri,
                largeImage = saved.fileUri,
                originalImage = saved.fileUri,
                width = saved.width,
                height = saved.height,
                link = null,
                color = "#1F1F1F",
                folderIds = listOf(folderId),
                savedAt = System.currentTimeMillis(),
            )
            return@runNetwork localLibrary.savePin(localPin, folderId)
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", filename, bytes.toRequestBody(mimeType.toMediaType()))
            .addFormDataPart("width", width.toString())
            .addFormDataPart("height", height.toString())
            .build()
        withFailover { base ->
            val request = Request.Builder()
                .url("$base/api/folders/$folderId/uploads")
                .post(body)
                .build()
            execute(request) { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
                parsePin(JSONObject(response.body?.string().orEmpty()))
            }
        }
    }

    suspend fun checkUpdate(
        channel: String,
        currentVersion: String,
        currentVersionCode: Int,
        force: Boolean = false,
    ): Result<UpdateStatus> = runNetwork {
        if (isStandalone) {
            return@runNetwork directPinterest.checkGitHubUpdate(
                repo = GITHUB_REPO,
                channel = channel,
                token = settings.githubToken.ifBlank { null },
                currentVersion = currentVersion,
                currentVersionCode = currentVersionCode,
            ).getOrThrow()
        }
        val query = linkedMapOf<String, String?>(
            "channel" to channel,
            "currentVersion" to currentVersion,
            "currentVersionCode" to currentVersionCode.toString(),
            "force" to if (force) "1" else null,
        )
        parseUpdateStatus(getJson("/api/update/status", query))
    }

    suspend fun downloadApk(
        channel: String,
        destFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> = runNetwork {
        if (isStandalone) {
            return@runNetwork directPinterest.downloadGitHubApk(
                repo = GITHUB_REPO,
                channel = channel,
                token = settings.githubToken.ifBlank { null },
                destFile = destFile,
                onProgress = onProgress,
            ).getOrThrow()
        }
        withFailover { base ->
            val url = buildUrl(base, "/api/update/apk", mapOf("channel" to channel))
            val request = Request.Builder().url(url).get().build()
            execute(request, client = downloadHttp) { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
                val body = response.body ?: throw IOException("Empty APK response")
                val totalBytes = body.contentLength()
                destFile.parentFile?.mkdirs()
                val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
                var downloaded = 0L
                try {
                    body.byteStream().use { input ->
                        tmpFile.outputStream().use { output ->
                            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                onProgress(downloaded, totalBytes)
                            }
                        }
                    }
                    if (destFile.exists()) destFile.delete()
                    if (!tmpFile.renameTo(destFile)) {
                        tmpFile.copyTo(destFile, overwrite = true)
                        tmpFile.delete()
                    }
                    destFile
                } catch (error: Throwable) {
                    tmpFile.delete()
                    throw error
                }
            }
        }
    }

    fun clearCache() {
        runCatching { http.cache?.evictAll() }
        jsonCacheDir.listFiles()?.forEach { it.delete() }
        settings.clearSyncState()
    }

    private fun resolveLocalImportFolder(folderId: String?): Folder {
        val current = localLibrary.getLibrary().folders
        if (!folderId.isNullOrBlank()) {
            current.firstOrNull { it.id == folderId }?.let { return it }
        }
        return current.firstOrNull { it.name.equals("Saved", ignoreCase = true) }
            ?: current.firstOrNull()
            ?: localLibrary.createFolder("Saved")
    }

    private suspend fun pingServer(base: String): Boolean {
        val request = Request.Builder().url("$base/api/sync").get().build()
        return try {
            execute(request, client = healthHttp) { response ->
                response.isSuccessful || response.code == 304
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun syncChanged(base: String): Boolean {
        val builder = Request.Builder().url("$base/api/sync").get()
        settings.syncEtag?.let { builder.header("If-None-Match", it) }
        return execute(builder.build()) { response ->
            if (response.code == 304 || response.networkResponse?.code == 304) {
                stats.recordNotModified()
                return@execute false
            }
            requireSuccess(response)
            recordFetchSource(response)
            response.header("ETag")?.let { settings.syncEtag = it }
            val status = parseSyncStatus(response.body?.string().orEmpty())
            val syncedAt = status.syncedAt ?: -1L
            val changed = syncedAt != settings.lastSyncedAt || settings.libraryEtag == null
            settings.lastSyncedAt = syncedAt
            changed
        }
    }

    private suspend fun fetchLibraryConditional(base: String, cached: Library?): LibraryFetch {
        val builder = Request.Builder().url("$base/api/library").get()
        if (cached != null) {
            settings.libraryEtag?.let { builder.header("If-None-Match", it) }
        }
        return execute(builder.build()) { response ->
            if ((response.code == 304 || response.networkResponse?.code == 304) && cached != null) {
                stats.recordNotModified()
                return@execute LibraryFetch(cached, fromCache = true)
            }
            requireSuccess(response)
            recordFetchSource(response)
            response.header("ETag")?.let { settings.libraryEtag = it }
            val body = response.body?.string().orEmpty()
            File(jsonCacheDir, "library.json").writeText(body)
            LibraryFetch(parseLibrary(body), fromCache = false)
        }
    }

    private suspend fun getJson(
        path: String,
        query: Map<String, String?> = emptyMap(),
        callSlot: AtomicReference<Call?>? = null,
    ): String = withFailover { base ->
        val request = Request.Builder().url(buildUrl(base, path, query)).get().build()
        execute(request, callSlot = callSlot) { response ->
            requireSuccess(response)
            recordFetchSource(response)
            response.body?.string().orEmpty()
        }
    }

    private suspend fun postJson(path: String, payload: String): String = withFailover { base ->
        val request = Request.Builder()
            .url("$base$path")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        execute(request) { response ->
            requireSuccess(response)
            stats.recordNetworkFetch()
            response.body?.string().orEmpty()
        }
    }

    private suspend fun patchJson(path: String, payload: String): String = withFailover { base ->
        val request = Request.Builder()
            .url("$base$path")
            .patch(payload.toRequestBody(JSON_MEDIA))
            .build()
        execute(request) { response ->
            requireSuccess(response)
            stats.recordNetworkFetch()
            response.body?.string().orEmpty()
        }
    }

    private suspend fun <T> withFailover(block: suspend (baseUrl: String) -> T): T {
        val candidates = candidateBaseUrls()
        if (candidates.isEmpty()) throw IOException("Server URL is not configured")
        var lastError: IOException? = null
        for (index in candidates.indices) {
            val candidate = candidates[index]
            try {
                val result = block(candidate)
                preferredBaseUrl = candidate
                return result
            } catch (error: HttpStatusException) {
                preferredBaseUrl = candidate
                throw error
            } catch (error: CallCancelledException) {
                throw error
            } catch (error: IOException) {
                lastError = error
                if (index == candidates.lastIndex) throw error
            }
        }
        throw lastError ?: IOException("Server unreachable")
    }

    private fun candidateBaseUrls(): List<String> {
        val primary = settings.serverUrl.ifBlank { null }
        val secondary = settings.secondaryServerUrl.ifBlank { null }
        val preferred = preferredBaseUrl
        if (preferred != null && preferred == secondary && primary != null && secondary != primary) {
            return listOf(secondary, primary)
        }
        return listOfNotNull(primary, secondary).distinct()
    }

    private suspend fun <T> execute(
        request: Request,
        client: OkHttpClient = http,
        callSlot: AtomicReference<Call?>? = null,
        handle: (Response) -> T,
    ): T {
        val call = client.newCall(request)
        callSlot?.getAndSet(call)?.cancel()
        try {
            return call.awaitResponse().use(handle)
        } catch (error: IOException) {
            if (call.isCanceled()) throw CallCancelledException(error)
            throw error
        } finally {
            callSlot?.compareAndSet(call, null)
        }
    }

    private fun recordFetchSource(response: Response) {
        if (response.networkResponse != null) {
            stats.recordNetworkFetch()
        } else {
            stats.recordCacheHit()
        }
    }

    private fun buildUrl(base: String, path: String, query: Map<String, String?>): String {
        val parsed = "$base$path".toHttpUrlOrNull() ?: throw IOException("Invalid server URL")
        val builder = parsed.newBuilder()
        for ((key, value) in query) {
            if (!value.isNullOrBlank()) builder.addQueryParameter(key, value)
        }
        return builder.build().toString()
    }

    private fun requireSuccess(response: Response) {
        if (!response.isSuccessful) {
            val detail = response.body?.string().orEmpty().take(180)
            throw HttpStatusException(response.code, "HTTP ${response.code}: ${detail.ifBlank { response.message }}")
        }
    }

    private suspend inline fun <T> runNetwork(crossinline block: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
        }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (continuation.isActive) {
                continuation.resume(response)
            } else {
                response.close()
            }
        }
    })
}

private fun parseFolder(json: String): Folder {
    val obj = JSONObject(json)
    val parentId = if (obj.isNull("parentId")) null else obj.optString("parentId", "").ifBlank { null }
    return Folder(
        id = obj.optString("id", ""),
        name = obj.optString("name", ""),
        parentId = parentId,
    )
}

private class HttpStatusException(val code: Int, message: String) : IOException(message)

private class CallCancelledException(cause: Throwable) : IOException("Request cancelled", cause)

private class ByteCountingInterceptor(private val stats: DataStats) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        return response.newBuilder()
            .body(CountingResponseBody(body, stats))
            .build()
    }
}

private class CountingResponseBody(
    private val delegate: ResponseBody,
    private val stats: DataStats,
) : ResponseBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun source() = countingSource(delegate.source()).buffer()

    private fun countingSource(source: Source): Source = object : ForwardingSource(source) {
        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = super.read(sink, byteCount)
            if (read > 0L) stats.recordNetworkBytes(read)
            return read
        }
    }
}
