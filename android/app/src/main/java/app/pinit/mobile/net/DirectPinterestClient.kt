package app.pinit.mobile.net

import android.util.Base64
import app.pinit.mobile.pin.Page
import app.pinit.mobile.pin.Pin
import app.pinit.mobile.update.ReleaseInfo
import app.pinit.mobile.update.UpdateStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.random.Random

private const val PINTEREST_ORIGIN = "https://www.pinterest.com/"
private const val RESOURCE_URL = "https://www.pinterest.com/resource"
private const val OEMBED_URL = "https://www.pinterest.com/oembed.json"
private const val GITHUB_API = "https://api.github.com"
private const val GITHUB_API_VERSION = "2022-11-28"
private const val DEFAULT_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:144.0) Gecko/20100101 Firefox/144.0"
private const val GITHUB_USER_AGENT = "pinit-android"
private const val PWS_HANDLER = "www/[username].js"
private const val DEFAULT_IMAGE_SIZE = 474
private const val FIRST_PAGE_SIZE = 15
private const val NEXT_PAGE_SIZE = 50
private const val MAX_RETRIES = 3
private const val BASE_BACKOFF_MS = 300L
private const val MAX_BACKOFF_MS = 10_000L
private const val MAX_REDIRECTS = 5
private const val MAX_HTML_BYTES = 512 * 1024
private const val MAX_SEARCH_HINTS = 500
private const val SEARCH_HINT_MAX_LENGTH = 80
private const val LIBRARY_SEED_COUNT = 4
private const val APK_FILENAME = "pinit-android.apk"
private const val MANIFEST_FILENAME = "update-manifest.json"
private const val DOWNLOAD_BUFFER_BYTES = 16 * 1024
private const val APK_DOWNLOAD_TIMEOUT_SECONDS = 120L
private const val PLACEHOLDER_COLOR = "#2a2a2e"
private const val DEFAULT_PIN_COLOR = "#ddd"
private const val ENCRYPTED_PIN_PREFIX = "e1_"

private val PINIMG_SIZE_RE = Regex("(https?://i\\.pinimg\\.com/)(?:236x|474x|564x|736x)(/)")
private val PINTEREST_PIN_RE = Regex("(?:^|\\.)pinterest\\.[a-z.]+/pin/(\\d+)", RegexOption.IGNORE_CASE)
private val PIN_ID_PATH_RE = Regex("/pin/(\\d+)")
private val NUMERIC_ID_RE = Regex("^\\d+$")
private val META_TAG_RE = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
private val META_NAME_RE = Regex("\\b(?:property|name)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
private val META_CONTENT_RE = Regex("\\bcontent\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
private val HTML_TITLE_RE = Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE)
private val IPV6_LINK_LOCAL_RE = Regex("^fe[89ab]")
private val IPV6_MAPPED_HEX_RE = Regex("^([0-9a-f]{1,4}):([0-9a-f]{1,4})$")
private val LEADING_V_RE = Regex("^v", RegexOption.IGNORE_CASE)

private data class ResourceResponse(
    val data: Any?,
    val bookmark: String?,
    val message: String?,
)

private data class ResolvedImages(
    val image: String,
    val smallImage: String,
    val largeImage: String,
    val originalImage: String,
    val width: Int,
    val height: Int,
)

private data class IdeaSeed(
    val pinId: String,
    val bookmark: String?,
)

private data class GitHubAsset(
    val name: String,
    val url: String,
    val size: Long,
)

private data class ResolvedGitHubRelease(
    val release: ReleaseInfo,
    val apkAssetUrl: String?,
)

private data class SafeFetchResult(
    val response: Response?,
    val redirectedPinUrl: String?,
    val redirectedPinId: String?,
)

private class DirectHttpException(val statusCode: Int, message: String) : IOException(message)

private class SearchCancelledException(cause: Throwable) : IOException("Search cancelled", cause)

private class MemoryCookieJar : CookieJar {
    private val lock = Any()
    private val store = LinkedHashMap<String, Cookie>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            for (cookie in cookies) {
                val key = "${cookie.domain}|${cookie.path}|${cookie.name}"
                if (cookie.expiresAt <= now) {
                    store.remove(key)
                } else {
                    store[key] = cookie
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val iterator = store.values.iterator()
            val matching = ArrayList<Cookie>()
            while (iterator.hasNext()) {
                val cookie = iterator.next()
                if (cookie.expiresAt <= now) {
                    iterator.remove()
                } else if (cookie.matches(url)) {
                    matching.add(cookie)
                }
            }
            return matching
        }
    }

    fun cookieValue(url: HttpUrl, name: String): String? =
        loadForRequest(url).firstOrNull { it.name == name }?.value
}

class DirectPinterestClient(
    baseHttp: OkHttpClient? = null,
) {
    private val cookieJar = MemoryCookieJar()
    private val activeSearchCall = AtomicReference<Call?>(null)
    private val searchHintsLock = Any()
    private val searchHints = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_SEARCH_HINTS
    }

    private val http: OkHttpClient = (baseHttp?.newBuilder() ?: OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS))
        .cookieJar(cookieJar)
        .build()

    private val noRedirectHttp: OkHttpClient = http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val downloadHttp: OkHttpClient = http.newBuilder()
        .readTimeout(APK_DOWNLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    fun cancelSearch() {
        activeSearchCall.getAndSet(null)?.cancel()
    }

    suspend fun fetchExplore(category: String? = null, bookmark: String? = null): Result<Page> =
        runNetwork { exploreFeed(category, bookmark) }

    suspend fun fetchIdeas(seedPins: List<Pin>, bookmark: String? = null): Result<Page> =
        runNetwork { ideasFeed(seedPins, bookmark) }

    suspend fun search(query: String, bookmark: String? = null): Result<Page> =
        runNetwork { searchPins(query, bookmark) }

    suspend fun related(pinId: String, bookmark: String? = null): Result<Page> =
        runNetwork { relatedPins(pinId, bookmark) }

    suspend fun fetchPin(pinId: String): Result<Pin> =
        runNetwork { loadPinterestPin(pinId) }

    suspend fun importUrl(url: String): Result<Pin> =
        runNetwork { resolveImportUrl(url) }

    suspend fun checkGitHubUpdate(
        repo: String,
        channel: String,
        token: String?,
        currentVersion: String,
        currentVersionCode: Int,
    ): Result<UpdateStatus> = runNetwork {
        val normalizedChannel = normalizeChannel(channel)
        val checkedAt = System.currentTimeMillis()
        try {
            val resolved = resolveGitHubRelease(repo.trim(), normalizedChannel, token?.trim()?.ifBlank { null })
            val latest = resolved?.release
            UpdateStatus(
                channel = normalizedChannel,
                latest = latest,
                androidUpdateAvailable = isAndroidUpdateAvailable(latest, currentVersion, currentVersionCode),
                checkedAt = checkedAt,
                error = if (latest == null) "No $normalizedChannel release published yet" else null,
            )
        } catch (error: DirectHttpException) {
            UpdateStatus(
                channel = normalizedChannel,
                latest = null,
                androidUpdateAvailable = false,
                checkedAt = checkedAt,
                error = error.message,
            )
        }
    }

    suspend fun downloadGitHubApk(
        repo: String,
        channel: String,
        token: String?,
        destFile: File,
        onProgress: (Long, Long) -> Unit,
    ): Result<File> = runNetwork {
        val normalizedChannel = normalizeChannel(channel)
        val cleanToken = token?.trim()?.ifBlank { null }
        val resolved = resolveGitHubRelease(repo.trim(), normalizedChannel, cleanToken)
        val apkAssetUrl = resolved?.apkAssetUrl
            ?: throw DirectHttpException(404, "No Android APK found for the $normalizedChannel channel")

        fetchGitHubAsset(apkAssetUrl, cleanToken, downloadHttp).use { response ->
            if (!response.isSuccessful) {
                throw DirectHttpException(response.code, "Could not download APK from GitHub (HTTP ${response.code})")
            }
            val body = response.body ?: throw IOException("Empty APK response from GitHub")
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: resolved.release.apkSize
            streamResponseToFile(body.byteStream(), destFile, totalBytes, onProgress)
            destFile
        }
    }

    private suspend fun exploreFeed(category: String?, bookmark: String?): Page {
        val feed = category?.trim()?.lowercase()?.ifBlank { null } ?: "featured"
        val options = JSONObject()
            .put("feed", feed)
            .put("is_category_feed", true)
        val response = callResource("CategoryFeedResource", pagedOptions(options, bookmark), "/ideas/")
        return pageFrom(response.data as? JSONArray, response)
    }

    private suspend fun ideasFeed(seedPins: List<Pin>, bookmark: String?): Page {
        if (!bookmark.isNullOrBlank()) {
            val decoded = decodeIdeaBookmark(bookmark)
            return if (decoded != null) {
                ideasForSeeds(decoded)
            } else {
                exploreFeed(null, bookmark)
            }
        }

        val seeds = selectIdeaSeeds(seedPins)
        if (seeds.isEmpty()) return exploreFeed(null, null)

        val seededPage = ideasForSeeds(seeds)
        if (seededPage.pins.isEmpty()) return exploreFeed(null, null)
        return seededPage
    }

    private suspend fun ideasForSeeds(seeds: List<IdeaSeed>): Page = coroutineScope {
        val results = seeds.map { seed ->
            async {
                runCatching { relatedPins(seed.pinId, seed.bookmark) }.getOrNull()
            }
        }.awaitAll()

        val pinLists = ArrayList<List<Pin>>(results.size)
        val nextSeeds = ArrayList<IdeaSeed>(results.size)
        for (index in results.indices) {
            val page = results[index] ?: continue
            pinLists.add(page.pins)
            val nextBookmark = page.bookmark
            if (!nextBookmark.isNullOrBlank()) {
                nextSeeds.add(IdeaSeed(seeds[index].pinId, nextBookmark))
            }
        }
        Page(
            pins = interleavePins(pinLists),
            bookmark = if (nextSeeds.isEmpty()) null else encodeIdeaBookmark(nextSeeds),
        )
    }

    private suspend fun searchPins(query: String, bookmark: String?): Page {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            cancelSearch()
            return Page(emptyList(), null)
        }
        val options = JSONObject()
            .put("query", trimmed)
            .put("scope", "pins")
            .put("rs", "typed")
        val sourceUrl = "/search/pins/?q=${encodeUriComponent(trimmed)}"
        val response = callResource(
            resource = "BaseSearchResource",
            options = pagedOptions(options, bookmark),
            sourceUrl = sourceUrl,
            callSlot = activeSearchCall,
        )
        val results = (response.data as? JSONObject)?.optJSONArray("results")
        return pageFrom(results, response)
    }

    private suspend fun relatedPins(pinId: String, bookmark: String?): Page {
        if (!isPinterestPinId(pinId)) return relatedFallback(pinId, bookmark)
        val options = JSONObject()
            .put("pin", pinId)
            .put("field_set_key", "react_grid_pin")
        return try {
            val response = callResource(
                resource = "RelatedPinFeedResource",
                options = pagedOptions(options, bookmark),
                sourceUrl = "/pin/$pinId/",
            )
            pageFrom(response.data as? JSONArray, response)
        } catch (error: DirectHttpException) {
            if (error.statusCode == 404) {
                relatedFallback(pinId, bookmark)
            } else {
                throw error
            }
        }
    }

    private suspend fun relatedFallback(pinId: String, bookmark: String?): Page {
        val hint = synchronized(searchHintsLock) { searchHints[pinId] } ?: return Page(emptyList(), null)
        return runCatching { searchPins(hint, bookmark) }.getOrDefault(Page(emptyList(), null))
    }

    private suspend fun loadPinterestPin(pinId: String): Pin {
        val options = JSONObject()
            .put("id", pinId)
            .put("field_set_key", "auth_web_main_pin")
        val response = callResource("PinResource", options, "/pin/$pinId/")
        val raw = response.data as? JSONObject
        val found = raw?.let { toPin(JSONObject(it.toString()).put("type", "pin")) }
            ?: throw DirectHttpException(404, "That pin no longer exists")
        return found
    }

    private suspend fun fetchOembedPin(pinUrl: String): Pin? {
        val requestUrl = "$OEMBED_URL?url=${encodeUriComponent(pinUrl)}"
        val request = Request.Builder()
            .url(requestUrl)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            execute(request).use { response ->
                if (!response.isSuccessful) return@use null
                val data = JSONObject(response.body?.string().orEmpty())
                val thumbnailUrl = data.optCleanString("thumbnail_url").ifBlank { return@use null }
                val pinId = extractPinId(data.optCleanString("url")) ?: extractPinId(pinUrl) ?: return@use null
                val largeImage = thumbnailUrl.replace("/236x/", "/736x/")
                val width = positiveSize(
                    data.optInt("thumbnail_width", 0).takeIf { it > 0 } ?: data.optInt("width", 0),
                )
                val height = positiveSize(
                    data.optInt("thumbnail_height", 0).takeIf { it > 0 } ?: data.optInt("height", 0),
                )
                Pin(
                    id = pinId,
                    title = data.optCleanString("title").trim(),
                    image = largeImage,
                    smallImage = thumbnailUrl,
                    largeImage = largeImage,
                    originalImage = derivePinimgSize(largeImage, "originals"),
                    width = width,
                    height = height,
                    link = null,
                    color = DEFAULT_PIN_COLOR,
                    savedAt = System.currentTimeMillis(),
                )
            }
        }.getOrNull()
    }

    private suspend fun resolveImportUrl(rawUrl: String): Pin {
        val initialUrl = assertSafeUrl(rawUrl)
        val initialPinId = matchPinterestPinId(initialUrl)
        if (initialPinId != null) {
            return importPinterestPin(initialUrl.toString(), initialPinId)
        }

        val fetched = safeFetchOrPinRedirect(initialUrl)
        if (fetched.redirectedPinUrl != null && fetched.redirectedPinId != null) {
            return importPinterestPin(fetched.redirectedPinUrl, fetched.redirectedPinId)
        }

        fetched.response!!.use { response ->
            val finalUrl = response.request.url
            val redirectedPinId = matchPinterestPinId(finalUrl)
            if (redirectedPinId != null) {
                return importPinterestPin(finalUrl.toString(), redirectedPinId)
            }

            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (contentType.startsWith("image/")) {
                return buildWebPin(
                    title = titleFromUrl(finalUrl),
                    imageUrl = finalUrl.toString(),
                    link = null,
                )
            }

            if (contentType.contains("text/html") || contentType.contains("application/xhtml")) {
                val html = readLimitedText(response, MAX_HTML_BYTES)
                val canonicalUrl = extractMetaContent(html, listOf("og:url"))
                val canonicalPinId = canonicalUrl?.let { extractPinId(it) }
                if (canonicalPinId != null && canonicalUrl.contains("pinterest.", ignoreCase = true)) {
                    return importPinterestPin(canonicalUrl, canonicalPinId)
                }
                val rawImage = extractMetaContent(html, listOf("og:image", "twitter:image"))
                    ?: throw DirectHttpException(400, "No og:image or twitter:image found on that page")
                val resolvedImage = finalUrl.resolve(rawImage)
                    ?: throw DirectHttpException(400, "Invalid image URL on page")
                assertSafeUrl(resolvedImage.toString())
                val title = extractHtmlTitle(html, titleFromUrl(finalUrl))
                return buildWebPin(
                    title = title,
                    imageUrl = resolvedImage.toString(),
                    link = finalUrl.toString(),
                )
            }

            throw DirectHttpException(400, "URL must point to a Pinterest pin, an image, or a webpage with an image")
        }
    }

    private suspend fun importPinterestPin(pinUrl: String, pinId: String): Pin {
        val loaded = runCatching { loadPinterestPin(pinId) }.getOrNull()
            ?: fetchOembedPin(pinUrl)
            ?: throw DirectHttpException(404, "Could not load that Pinterest pin")
        return loaded.copy(savedAt = System.currentTimeMillis())
    }

    private suspend fun safeFetchOrPinRedirect(initialUrl: HttpUrl): SafeFetchResult {
        var current = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            assertSafeUrl(current.toString())
            val request = Request.Builder()
                .url(current)
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,image/*,*/*;q=0.8")
                .get()
                .build()
            val response = execute(request, client = noRedirectHttp)
            if (response.code in 300..399) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) throw DirectHttpException(502, "Redirect without location")
                current = current.resolve(location)
                    ?: throw DirectHttpException(502, "Invalid redirect location")
                val pinId = matchPinterestPinId(current)
                if (pinId != null) {
                    return SafeFetchResult(null, current.toString(), pinId)
                }
                continue
            }
            if (!response.isSuccessful) {
                val code = response.code
                response.close()
                throw DirectHttpException(502, "Could not fetch URL (HTTP $code)")
            }
            return SafeFetchResult(response, null, null)
        }
        throw DirectHttpException(502, "Too many redirects")
    }

    private suspend fun callResource(
        resource: String,
        options: JSONObject,
        sourceUrl: String = "/",
        callSlot: AtomicReference<Call?>? = null,
    ): ResourceResponse {
        var response = sendResourceWithRetry(resource, options, sourceUrl, callSlot)
        if ((response.code == 401 || response.code == 403) && cookieJar.cookieValue(PINTEREST_ORIGIN.toHttpUrl(), "csrftoken") == null) {
            response.close()
            bootstrapSession()
            response = sendResourceWithRetry(resource, options, sourceUrl, callSlot)
        }
        response.use { res ->
            val statusCode = res.code
            val rawBody = res.body?.string().orEmpty()
            val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
            val resourceObj = parsed?.optJSONObject("resource_response")
            val message = resourceObj?.optCleanString("message")?.ifBlank { null }

            if (statusCode == 401) {
                throw DirectHttpException(401, message ?: "Pinterest rejected the request")
            }
            if (statusCode == 404) {
                throw DirectHttpException(404, message ?: "Pinterest pin or resource not found")
            }
            if (!res.isSuccessful || resourceObj == null) {
                throw DirectHttpException(502, message ?: "Pinterest answered HTTP $statusCode")
            }

            val bookmark = resourceObj.optCleanString("bookmark").let { value ->
                if (value.isBlank() || value == "-end-") null else value
            }
            return ResourceResponse(
                data = resourceObj.opt("data"),
                bookmark = bookmark,
                message = message,
            )
        }
    }

    private suspend fun bootstrapSession() {
        val request = Request.Builder()
            .url(PINTEREST_ORIGIN)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .get()
            .build()
        runCatching { execute(request).close() }
    }

    private suspend fun sendResourceWithRetry(
        resource: String,
        options: JSONObject,
        sourceUrl: String,
        callSlot: AtomicReference<Call?>?,
    ): Response {
        var lastError: Throwable? = null
        for (attempt in 0..MAX_RETRIES) {
            try {
                val request = buildResourceRequest(resource, options, sourceUrl)
                val response = execute(request, callSlot = callSlot)
                if (!isRetryableStatus(response.code) || attempt == MAX_RETRIES) return response
                val waitMs = retryDelayMs(response.header("Retry-After"), attempt)
                response.close()
                delay(waitMs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cancelled: SearchCancelledException) {
                throw cancelled
            } catch (error: IOException) {
                lastError = error
                if (attempt == MAX_RETRIES) break
                delay(retryDelayMs(null, attempt))
            }
        }
        throw DirectHttpException(502, "Pinterest request failed: ${lastError?.message ?: "Network error"}")
    }

    private fun buildResourceRequest(
        resource: String,
        options: JSONObject,
        sourceUrl: String,
    ): Request {
        val payload = JSONObject()
            .put("options", options)
            .put("context", JSONObject())
            .toString()
        val url = "$RESOURCE_URL/$resource/get/".toHttpUrl().newBuilder()
            .addQueryParameter("source_url", sourceUrl)
            .addQueryParameter("data", payload)
            .build()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "application/json")
            .header("X-Pinterest-PWS-Handler", PWS_HANDLER)
            .get()
        val csrf = cookieJar.cookieValue(url, "csrftoken")
        if (!csrf.isNullOrBlank()) builder.header("X-CSRFToken", csrf)
        return builder.build()
    }

    private fun pageFrom(items: JSONArray?, response: ResourceResponse): Page {
        if (items == null) return Page(emptyList(), response.bookmark)
        rememberHints(items)
        val pins = ArrayList<Pin>(items.length())
        for (i in 0 until items.length()) {
            val raw = items.optJSONObject(i) ?: continue
            val pin = toPin(raw)
            if (pin != null) pins.add(pin)
        }
        return Page(pins, response.bookmark)
    }

    private fun rememberHints(items: JSONArray) {
        synchronized(searchHintsLock) {
            for (i in 0 until items.length()) {
                val raw = items.optJSONObject(i) ?: continue
                val id = raw.optCleanString("id")
            if (id.isBlank()) continue
                val hint = searchHintFor(raw) ?: continue
                searchHints.remove(id)
                searchHints[id] = hint
            }
        }
    }

    private suspend fun resolveGitHubRelease(
        repo: String,
        channel: String,
        token: String?,
    ): ResolvedGitHubRelease? {
        if (repo.isBlank() || !repo.contains("/")) {
            throw DirectHttpException(400, "Invalid GitHub repository (expected owner/repo)")
        }
        val request = buildGitHubRequest(
            url = "$GITHUB_API/repos/$repo/releases?per_page=20",
            accept = "application/vnd.github+json",
            token = token,
        )
        val releases = execute(request).use { response ->
            when (response.code) {
                404 -> throw DirectHttpException(
                    404,
                    if (token == null) {
                        "Releases not found for $repo. If this is a private repo, add a GitHub token in Settings."
                    } else {
                        "Repository $repo or its releases could not be found."
                    },
                )
                401 -> throw DirectHttpException(401, "GitHub token was rejected. Check your token in Settings.")
                403 -> throw DirectHttpException(403, "GitHub API access denied or rate limit reached.")
            }
            if (!response.isSuccessful) {
                throw DirectHttpException(response.code, "GitHub Releases returned HTTP ${response.code}")
            }
            JSONArray(response.body?.string().orEmpty())
        }

        val match = selectGitHubRelease(releases, channel) ?: return null
        val assets = parseGitHubAssets(match.optJSONArray("assets"))
        val manifestAsset = assets.firstOrNull { it.name == MANIFEST_FILENAME }
        val apkAsset = findApkAsset(assets)
        val manifest = manifestAsset?.let { fetchReleaseManifest(it.url, token) }

        val tagName = match.optCleanString("tag_name")
        val version = normalizeVersion(
            manifest?.optCleanString("version")?.ifBlank { null } ?: tagName,
        )
        val versionCode = manifest?.optInt("versionCode", 0)?.coerceAtLeast(0) ?: 0
        val commit = (manifest?.optCleanString("commit")?.ifBlank { null }
            ?: match.optCleanString("target_commitish")).trim()
        val publishedAt = manifest?.optCleanString("publishedAt")?.ifBlank { null }
            ?: match.optCleanString("published_at").ifBlank { null }
            ?: match.optCleanString("created_at")
        val notes = (manifest?.optCleanString("notes")?.ifBlank { null }
            ?: match.optCleanString("body")).trim()
        val apkSize = apkAsset?.size ?: manifest?.optLong("apkSize", 0L)?.coerceAtLeast(0L) ?: 0L
        val apkSha256 = (manifest?.optCleanString("apkSha256")?.ifBlank { null }
            ?: manifest?.optCleanString("sha256")?.ifBlank { null }
            ?: "").lowercase()

        return ResolvedGitHubRelease(
            release = ReleaseInfo(
                version = version,
                versionCode = versionCode,
                commit = commit,
                publishedAt = publishedAt,
                notes = notes,
                hasApk = apkAsset != null,
                apkSize = apkSize,
                apkSha256 = apkSha256,
            ),
            apkAssetUrl = apkAsset?.url,
        )
    }

    private suspend fun fetchReleaseManifest(assetUrl: String, token: String?): JSONObject? =
        runCatching {
            fetchGitHubAsset(assetUrl, token, http).use { response ->
                if (!response.isSuccessful) return@use null
                JSONObject(response.body?.string().orEmpty())
            }
        }.getOrNull()

    private suspend fun fetchGitHubAsset(
        assetUrl: String,
        token: String?,
        finalClient: OkHttpClient,
    ): Response {
        val request = buildGitHubRequest(
            url = assetUrl,
            accept = "application/octet-stream",
            token = token,
        )
        val initial = execute(request, client = noRedirectHttp)
        if (initial.code in 300..399) {
            val location = initial.header("Location")
            initial.close()
            if (location.isNullOrBlank()) throw DirectHttpException(502, "GitHub asset redirect missing location")
            val redirectRequest = Request.Builder()
                .url(location)
                .header("User-Agent", GITHUB_USER_AGENT)
                .get()
                .build()
            return execute(redirectRequest, client = finalClient)
        }
        return initial
    }

    private fun buildGitHubRequest(url: String, accept: String, token: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", GITHUB_USER_AGENT)
            .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
            .get()
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    private suspend fun execute(
        request: Request,
        client: OkHttpClient = http,
        callSlot: AtomicReference<Call?>? = null,
    ): Response {
        val call = client.newCall(request)
        callSlot?.getAndSet(call)?.cancel()
        try {
            return call.awaitResponse()
        } catch (error: IOException) {
            if (call.isCanceled()) throw SearchCancelledException(error)
            throw error
        } finally {
            callSlot?.compareAndSet(call, null)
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

private fun pagedOptions(base: JSONObject, bookmark: String?): JSONObject {
    val copy = JSONObject(base.toString())
    if (!bookmark.isNullOrBlank()) {
        copy.put("page_size", NEXT_PAGE_SIZE)
        copy.put("bookmarks", JSONArray().put(bookmark))
    } else {
        copy.put("page_size", FIRST_PAGE_SIZE)
    }
    return copy
}

private fun isRetryableStatus(status: Int): Boolean = status == 429 || status >= 500

private fun retryDelayMs(retryAfterHeader: String?, attempt: Int): Long {
    val retryAfterSeconds = retryAfterHeader?.trim()?.toDoubleOrNull()
    if (retryAfterSeconds != null && retryAfterSeconds.isFinite() && retryAfterSeconds >= 0.0) {
        return min((retryAfterSeconds * 1000.0).toLong(), MAX_BACKOFF_MS)
    }
    val ceiling = min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * (1L shl attempt))
    return (ceiling * (0.5 + Random.nextDouble() * 0.5)).toLong()
}

private fun derivePinimgSize(url: String, size: String): String =
    PINIMG_SIZE_RE.replace(url, "$1$size$2")

private fun positiveSize(value: Int): Int =
    if (value > 0) value else DEFAULT_IMAGE_SIZE

private fun JSONObject.optCleanString(key: String): String =
    if (isNull(key)) "" else optString(key, "")

private fun resolveImages(raw: JSONObject): ResolvedImages? {
    val images = raw.optJSONObject("images")
    if (images != null) {
        val small = images.optJSONObject("236x")
        val grid = images.optJSONObject("474x") ?: small
        val gridUrl = grid?.optCleanString("url")?.ifBlank { null }
        if (grid != null && gridUrl != null) {
            val orig = images.optJSONObject("orig")
            val large = images.optJSONObject("736x") ?: orig ?: grid
            val smallUrl = small?.optCleanString("url")?.ifBlank { null } ?: gridUrl
            val largeUrl = large.optCleanString("url").ifBlank { gridUrl }
            val origUrl = orig?.optCleanString("url")?.ifBlank { null } ?: largeUrl
            return ResolvedImages(
                image = gridUrl,
                smallImage = smallUrl,
                largeImage = largeUrl,
                originalImage = origUrl,
                width = positiveSize(grid.optInt("width", 0)),
                height = positiveSize(grid.optInt("height", 0)),
            )
        }
    }

    val largeUrl = raw.optCleanString("image_large_url").ifBlank { null }
    val mediumUrl = raw.optCleanString("image_medium_url").ifBlank { null }
    val primaryUrl = largeUrl ?: mediumUrl ?: return null
    val resolvedLarge = largeUrl ?: derivePinimgSize(mediumUrl!!, "736x")
    val sizePixels = raw.optJSONObject("image_large_size_pixels")
    return ResolvedImages(
        image = primaryUrl,
        smallImage = mediumUrl ?: primaryUrl,
        largeImage = resolvedLarge,
        originalImage = derivePinimgSize(resolvedLarge, "originals"),
        width = positiveSize(sizePixels?.optInt("width", 0) ?: 0),
        height = positiveSize(sizePixels?.optInt("height", 0) ?: 0),
    )
}

private fun firstText(vararg values: String?): String? =
    values.firstNotNullOfOrNull { it?.trim()?.ifBlank { null } }

private fun toPin(raw: JSONObject): Pin? {
    val id = raw.optCleanString("id").ifBlank { return null }
    val type = raw.optCleanString("type")
    if (type.isNotEmpty() && type != "pin") return null
    if (raw.optBoolean("is_promoted", false)) return null

    val images = resolveImages(raw) ?: return null
    val description = raw.optCleanString("description").take(100)
    val title = firstText(raw.optCleanString("grid_title"), raw.optCleanString("title"), description).orEmpty()
    val link = raw.optCleanString("link").ifBlank { null }
    val color = raw.optCleanString("dominant_color").ifBlank { DEFAULT_PIN_COLOR }

    return Pin(
        id = id,
        title = title,
        image = images.image,
        smallImage = images.smallImage,
        largeImage = images.largeImage,
        originalImage = images.originalImage,
        width = images.width,
        height = images.height,
        link = link,
        color = color,
    )
}

private fun searchHintFor(raw: JSONObject): String? {
    val text = firstText(
        raw.optCleanString("grid_title"),
        raw.optCleanString("title"),
        raw.optCleanString("seo_alt_text"),
        raw.optCleanString("auto_alt_text"),
        raw.optCleanString("description"),
    ) ?: return null
    return text.take(SEARCH_HINT_MAX_LENGTH).trim().ifBlank { null }
}

private fun isPinterestPinId(pinId: String): Boolean =
    pinId.isNotBlank() && !pinId.startsWith(ENCRYPTED_PIN_PREFIX) && NUMERIC_ID_RE.matches(pinId)

private fun selectIdeaSeeds(seedPins: List<Pin>): List<IdeaSeed> {
    val eligible = seedPins
        .filter { isPinterestPinId(it.id) }
        .sortedByDescending { it.savedAt }
    if (eligible.isEmpty()) return emptyList()

    val chosen = LinkedHashSet<String>(LIBRARY_SEED_COUNT)
    val seenFolders = HashSet<String>()
    for (pin in eligible) {
        if (chosen.size >= LIBRARY_SEED_COUNT) break
        val folderId = pin.folderIds.firstOrNull()
        if (folderId != null && seenFolders.add(folderId)) {
            chosen.add(pin.id)
        }
    }
    for (pin in eligible) {
        if (chosen.size >= LIBRARY_SEED_COUNT) break
        chosen.add(pin.id)
    }
    return chosen.map { IdeaSeed(it, null) }
}

private fun encodeIdeaBookmark(seeds: List<IdeaSeed>): String {
    val arr = JSONArray()
    for (seed in seeds) {
        arr.put(
            JSONObject()
                .put("pinId", seed.pinId)
                .put("bookmark", seed.bookmark ?: JSONObject.NULL),
        )
    }
    return Base64.encodeToString(arr.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
}

private fun decodeIdeaBookmark(bookmark: String): List<IdeaSeed>? = runCatching {
    val decoded = String(Base64.decode(bookmark, Base64.DEFAULT), Charsets.UTF_8)
    if (!decoded.startsWith("[")) return null
    val arr = JSONArray(decoded)
    if (arr.length() == 0) return null
    buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: return null
            val pinId = obj.optCleanString("pinId").ifBlank { return null }
            val next = obj.optCleanString("bookmark").ifBlank { null }
            add(IdeaSeed(pinId, next))
        }
    }
}.getOrNull()

private fun interleavePins(lists: List<List<Pin>>): List<Pin> {
    val maxLen = lists.maxOfOrNull { it.size } ?: 0
    val seen = HashSet<String>()
    val mixed = ArrayList<Pin>()
    for (index in 0 until maxLen) {
        for (list in lists) {
            if (index < list.size) {
                val pin = list[index]
                if (seen.add(pin.id)) mixed.add(pin)
            }
        }
    }
    return mixed
}

private fun matchPinterestPinId(url: HttpUrl): String? =
    PINTEREST_PIN_RE.find("${url.host}${url.encodedPath}")?.groupValues?.getOrNull(1)

private fun extractPinId(url: String): String? =
    PIN_ID_PATH_RE.find(url)?.groupValues?.getOrNull(1)

private fun assertSafeUrl(rawUrl: String): HttpUrl {
    val parsed = rawUrl.trim().toHttpUrlOrNull()
        ?: throw DirectHttpException(400, "Enter a valid URL")
    if (parsed.scheme != "http" && parsed.scheme != "https") {
        throw DirectHttpException(400, "Only http and https URLs are supported")
    }
    if (isBlockedHost(parsed.host)) {
        throw DirectHttpException(400, "Local and private network URLs are not allowed")
    }
    return parsed
}

private fun isBlockedHost(hostname: String): Boolean {
    val lower = hostname.lowercase().removePrefix("[").removeSuffix("]").removeSuffix(".")
    if (lower.isEmpty() || lower == "localhost" || lower.endsWith(".localhost")) return true
    if (lower.endsWith(".local") || lower.endsWith(".internal")) return true
    if (lower == "::1" || lower == "::") return true
    if (lower.startsWith("fc") || lower.startsWith("fd") || IPV6_LINK_LOCAL_RE.containsMatchIn(lower)) return true

    val ipv4 = ipv4Octets(lower)
    if (ipv4 != null) return isPrivateIpv4(ipv4)

    if (lower.startsWith("::ffff:")) {
        val rest = lower.removePrefix("::ffff:")
        val mappedDotted = ipv4Octets(rest)
        if (mappedDotted != null) return isPrivateIpv4(mappedDotted)
        val mappedHex = IPV6_MAPPED_HEX_RE.matchEntire(rest)
        if (mappedHex != null) {
            val hi = mappedHex.groupValues[1].toInt(16)
            val lo = mappedHex.groupValues[2].toInt(16)
            return isPrivateIpv4(intArrayOf(hi shr 8, hi and 0xff, lo shr 8, lo and 0xff))
        }
    }
    return false
}

private fun ipv4Octets(host: String): IntArray? {
    val parts = host.split(".")
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for (i in 0..3) {
        val value = parts[i].toIntOrNull() ?: return null
        if (value !in 0..255) return null
        octets[i] = value
    }
    return octets
}

private fun isPrivateIpv4(octets: IntArray): Boolean {
    val a = octets[0]
    val b = octets[1]
    if (a == 0 || a == 10 || a == 127) return true
    if (a == 169 && b == 254) return true
    if (a == 192 && b == 168) return true
    return a == 172 && b in 16..31
}

private fun readLimitedText(response: Response, maxBytes: Int): String {
    val stream = response.body?.byteStream() ?: return ""
    val buffer = ByteArray(8192)
    val out = java.io.ByteArrayOutputStream()
    var remaining = maxBytes
    while (remaining > 0) {
        val read = stream.read(buffer, 0, min(buffer.size, remaining))
        if (read <= 0) break
        out.write(buffer, 0, read)
        remaining -= read
    }
    return out.toString("UTF-8")
}

private fun decodeHtmlEntities(text: String): String = text
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .trim()

private fun extractMetaContent(html: String, names: List<String>): String? {
    for (match in META_TAG_RE.findAll(html)) {
        val tag = match.value
        val nameMatch = META_NAME_RE.find(tag) ?: continue
        val key = (nameMatch.groupValues[1].ifEmpty { nameMatch.groupValues[2] }).lowercase()
        if (key !in names) continue
        val contentMatch = META_CONTENT_RE.find(tag) ?: continue
        val value = contentMatch.groupValues[1].ifEmpty { contentMatch.groupValues[2] }
        if (value.isNotBlank()) return decodeHtmlEntities(value)
    }
    return null
}

private fun extractHtmlTitle(html: String, fallback: String): String {
    val ogTitle = extractMetaContent(html, listOf("og:title", "twitter:title"))
    if (!ogTitle.isNullOrBlank()) return ogTitle
    val titleMatch = HTML_TITLE_RE.find(html)
    val rawTitle = titleMatch?.groupValues?.getOrNull(1)
    return if (!rawTitle.isNullOrBlank()) decodeHtmlEntities(rawTitle) else fallback
}

private fun titleFromUrl(url: HttpUrl): String {
    val lastSegment = url.pathSegments.lastOrNull { it.isNotBlank() } ?: return url.host
    val decoded = runCatching { URLDecoder.decode(lastSegment, "UTF-8") }.getOrDefault(lastSegment)
    val dot = decoded.lastIndexOf('.')
    val base = if (dot > 0) decoded.substring(0, dot) else decoded
    return base.ifBlank { url.host }
}

private fun buildWebPin(title: String, imageUrl: String, link: String?): Pin = Pin(
    id = "web-${UUID.randomUUID()}",
    title = title,
    image = imageUrl,
    smallImage = imageUrl,
    largeImage = imageUrl,
    originalImage = imageUrl,
    width = DEFAULT_IMAGE_SIZE,
    height = DEFAULT_IMAGE_SIZE,
    link = link,
    color = PLACEHOLDER_COLOR,
    savedAt = System.currentTimeMillis(),
)

private fun encodeUriComponent(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private fun normalizeChannel(channel: String): String =
    if (channel.trim().equals("nightly", ignoreCase = true)) "nightly" else "stable"

private fun normalizeVersion(version: String): String =
    LEADING_V_RE.replace(version.trim(), "")

private fun commitsMatch(localCommit: String, remoteCommit: String): Boolean {
    val a = localCommit.trim().lowercase()
    val b = remoteCommit.trim().lowercase()
    if (a.isEmpty() || b.isEmpty()) return false
    return a == b || a.startsWith(b) || b.startsWith(a)
}

private fun selectGitHubRelease(releases: JSONArray, channel: String): JSONObject? {
    val published = ArrayList<JSONObject>()
    for (i in 0 until releases.length()) {
        val release = releases.optJSONObject(i) ?: continue
        if (!release.optBoolean("draft", false)) published.add(release)
    }
    if (channel == "stable") {
        return published.firstOrNull { !it.optBoolean("prerelease", false) }
    }
    val nightlyTag = published.firstOrNull { it.optCleanString("tag_name").equals("nightly", ignoreCase = true) }
    return nightlyTag ?: published.firstOrNull { it.optBoolean("prerelease", false) }
}

private fun parseGitHubAssets(arr: JSONArray?): List<GitHubAsset> {
    if (arr == null) return emptyList()
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optCleanString("name")
            val url = obj.optCleanString("url")
            if (name.isBlank() || url.isBlank()) continue
            add(GitHubAsset(name = name, url = url, size = obj.optLong("size", 0L).coerceAtLeast(0L)))
        }
    }
}

private fun findApkAsset(assets: List<GitHubAsset>): GitHubAsset? =
    assets.firstOrNull { it.name == APK_FILENAME }
        ?: assets.firstOrNull { it.name.lowercase().endsWith(".apk") }

private fun isAndroidUpdateAvailable(
    latest: ReleaseInfo?,
    currentVersion: String,
    currentVersionCode: Int,
): Boolean {
    if (latest == null || !latest.hasApk) return false
    if (currentVersionCode > 0 && latest.versionCode > 0) {
        return latest.versionCode > currentVersionCode
    }
    val normalizedCurrent = normalizeVersion(currentVersion)
    if (normalizedCurrent.isEmpty()) return false
    if (latest.commit.isNotEmpty() && commitsMatch(normalizedCurrent, latest.commit)) return false
    return normalizeVersion(latest.version) != normalizedCurrent
}

private fun streamResponseToFile(
    input: java.io.InputStream,
    destFile: File,
    totalBytes: Long,
    onProgress: (Long, Long) -> Unit,
) {
    destFile.parentFile?.mkdirs()
    val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
    var downloaded = 0L
    try {
        input.use { src ->
            tmpFile.outputStream().use { dst ->
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                while (true) {
                    val read = src.read(buffer)
                    if (read <= 0) break
                    dst.write(buffer, 0, read)
                    downloaded += read
                    onProgress(downloaded, totalBytes)
                }
                dst.flush()
            }
        }
        if (destFile.exists()) destFile.delete()
        if (!tmpFile.renameTo(destFile)) {
            tmpFile.copyTo(destFile, overwrite = true)
            tmpFile.delete()
        }
    } catch (error: Throwable) {
        tmpFile.delete()
        throw error
    }
}
