package app.pinit.mobile.net

import android.content.Context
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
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
import java.util.concurrent.TimeUnit

private const val HTTP_CACHE_BYTES = 25L * 1024L * 1024L
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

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

    val http: OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(httpCacheDir, HTTP_CACHE_BYTES))
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .addNetworkInterceptor(ByteCountingInterceptor(stats))
        .build()

    fun baseUrl(): String = settings.serverUrl

    fun readCachedLibrary(): Library? {
        val file = File(jsonCacheDir, "library.json")
        if (!file.exists()) return null
        return runCatching { parseLibrary(file.readText()) }.getOrNull()
    }

    fun readCachedIdeas(): Page? {
        val file = File(jsonCacheDir, "ideas.json")
        if (!file.exists()) return null
        return runCatching { parsePage(file.readText()) }.getOrNull()
    }

    suspend fun checkServer(url: String): Result<SyncStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = url.trim().trimEnd('/')
            val request = Request.Builder().url("$clean/api/sync").get().build()
            http.newCall(request).execute().use { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
                parseSyncStatus(response.body?.string().orEmpty())
            }
        }
    }

    suspend fun syncLibrary(force: Boolean): Result<LibraryFetch> = withContext(Dispatchers.IO) {
        runCatching {
            val base = requireBaseUrl()
            val cached = readCachedLibrary()
            if (!force && cached != null && !syncChanged(base)) {
                return@runCatching LibraryFetch(cached, fromCache = true)
            }
            fetchLibraryConditional(base, cached)
        }
    }

    suspend fun ideas(bookmark: String?): Result<Page> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildUrl("/api/feed/ideas", mapOf("bookmark" to bookmark))
            val body = getJson(url)
            if (bookmark == null) {
                File(jsonCacheDir, "ideas.json").writeText(body)
            }
            parsePage(body)
        }
    }

    suspend fun explore(bookmark: String?): Result<Page> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildUrl("/api/explore", mapOf("bookmark" to bookmark))
            parsePage(getJson(url))
        }
    }

    suspend fun search(query: String, bookmark: String?): Result<Page> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildUrl("/api/search", mapOf("q" to query, "bookmark" to bookmark))
            parsePage(getJson(url))
        }
    }

    suspend fun related(pinId: String, bookmark: String?): Result<Page> = withContext(Dispatchers.IO) {
        runCatching {
            val url = buildUrl("/api/pins/$pinId/related", mapOf("bookmark" to bookmark))
            parsePage(getJson(url))
        }
    }

    suspend fun addPinToFolder(pin: Pin, folderId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().put("pins", JSONArray().put(pin.toJson())).toString()
            postJson("/api/folders/$folderId/pins", payload)
            Unit
        }
    }

    suspend fun movePin(pinId: String, fromFolderId: String, toFolderId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject()
                    .put("pinIds", JSONArray().put(pinId))
                    .put("toFolderId", toFolderId)
                    .toString()
                postJson("/api/folders/$fromFolderId/move-pins", payload)
                Unit
            }
        }

    suspend fun removePinFromFolder(pinId: String, folderId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().put("pinIds", JSONArray().put(pinId)).toString()
                val request = Request.Builder()
                    .url("${requireBaseUrl()}/api/folders/$folderId/pins")
                    .delete(payload.toRequestBody(JSON_MEDIA))
                    .build()
                http.newCall(request).execute().use { response ->
                    requireSuccess(response)
                    stats.recordNetworkFetch()
                }
            }
        }

    suspend fun importUrl(url: String, folderId: String?): Result<ImportResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("url", url)
                    if (!folderId.isNullOrBlank()) put("folderId", folderId)
                }.toString()
                parseImportResult(postJson("/api/import-url", payload))
            }
        }

    suspend fun uploadImage(
        folderId: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray,
        width: Int,
        height: Int,
    ): Result<Pin> = withContext(Dispatchers.IO) {
        runCatching {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", filename, bytes.toRequestBody(mimeType.toMediaType()))
                .addFormDataPart("width", width.toString())
                .addFormDataPart("height", height.toString())
                .build()
            val request = Request.Builder()
                .url("${requireBaseUrl()}/api/folders/$folderId/uploads")
                .post(body)
                .build()
            http.newCall(request).execute().use { response ->
                requireSuccess(response)
                stats.recordNetworkFetch()
                parsePin(JSONObject(response.body?.string().orEmpty()))
            }
        }
    }

    fun clearCache() {
        runCatching { http.cache?.evictAll() }
        jsonCacheDir.listFiles()?.forEach { it.delete() }
        settings.clearSyncState()
    }

    private fun syncChanged(base: String): Boolean {
        val builder = Request.Builder().url("$base/api/sync").get()
        settings.syncEtag?.let { builder.header("If-None-Match", it) }
        return http.newCall(builder.build()).execute().use { response ->
            if (response.code == 304 || response.networkResponse?.code == 304) {
                stats.recordNotModified()
                return false
            }
            requireSuccess(response)
            if (response.networkResponse != null) stats.recordNetworkFetch() else stats.recordCacheHit()
            response.header("ETag")?.let { settings.syncEtag = it }
            val status = parseSyncStatus(response.body?.string().orEmpty())
            val syncedAt = status.syncedAt ?: -1L
            val changed = syncedAt != settings.lastSyncedAt || settings.libraryEtag == null
            settings.lastSyncedAt = syncedAt
            changed
        }
    }

    private fun fetchLibraryConditional(base: String, cached: Library?): LibraryFetch {
        val builder = Request.Builder().url("$base/api/library").get()
        if (cached != null) {
            settings.libraryEtag?.let { builder.header("If-None-Match", it) }
        }
        return http.newCall(builder.build()).execute().use { response ->
            if ((response.code == 304 || response.networkResponse?.code == 304) && cached != null) {
                stats.recordNotModified()
                return LibraryFetch(cached, fromCache = true)
            }
            requireSuccess(response)
            if (response.networkResponse != null) stats.recordNetworkFetch() else stats.recordCacheHit()
            response.header("ETag")?.let { settings.libraryEtag = it }
            val body = response.body?.string().orEmpty()
            File(jsonCacheDir, "library.json").writeText(body)
            LibraryFetch(parseLibrary(body), fromCache = false)
        }
    }

    private fun getJson(url: String): String {
        val request = Request.Builder().url(url).get().build()
        return http.newCall(request).execute().use { response ->
            requireSuccess(response)
            if (response.networkResponse != null) {
                stats.recordNetworkFetch()
            } else {
                stats.recordCacheHit()
            }
            response.body?.string().orEmpty()
        }
    }

    private fun postJson(path: String, payload: String): String {
        val request = Request.Builder()
            .url("${requireBaseUrl()}$path")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        return http.newCall(request).execute().use { response ->
            requireSuccess(response)
            stats.recordNetworkFetch()
            response.body?.string().orEmpty()
        }
    }

    private fun buildUrl(path: String, query: Map<String, String?>): String {
        val base = "${requireBaseUrl()}$path".toHttpUrlOrNull()
            ?: throw IOException("Invalid server URL")
        val builder = base.newBuilder()
        for ((key, value) in query) {
            if (!value.isNullOrBlank()) builder.addQueryParameter(key, value)
        }
        return builder.build().toString()
    }

    private fun requireBaseUrl(): String {
        val url = settings.serverUrl
        if (url.isBlank()) throw IOException("Server URL is not configured")
        return url
    }

    private fun requireSuccess(response: Response) {
        if (!response.isSuccessful) {
            val detail = response.body?.string().orEmpty().take(180)
            throw IOException("HTTP ${response.code}: ${detail.ifBlank { response.message }}")
        }
    }
}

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
