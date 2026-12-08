package app.pinit.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.ImageView
import app.pinit.mobile.R
import app.pinit.mobile.net.DataStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resume

private const val MAX_DISK_BYTES = 150L * 1024L * 1024L
private const val DISK_TRIM_TARGET_BYTES = 120L * 1024L * 1024L
private const val TRIM_CHECK_INTERVAL = 32
private const val FADE_IN_MS = 150L

class ImageStore(
    context: Context,
    private val http: OkHttpClient,
    private val stats: DataStats,
) {
    private val diskDir = File(context.cacheDir, "pinit_image_lru").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var writesSinceTrim = 0

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 8).coerceIn(8 * 1024, 64 * 1024)
        object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun cancel(view: ImageView) {
        (view.getTag(R.id.tag_image_job) as? Job)?.cancel()
        view.animate().cancel()
        view.alpha = 1f
        view.setTag(R.id.tag_image_job, null)
        view.setTag(R.id.tag_image_key, null)
    }

    fun load(
        view: ImageView,
        url: String,
        targetWidth: Int,
        placeholderColor: Int,
        onLoaded: (() -> Unit)? = null,
        onError: (() -> Unit)? = null,
    ) {
        val key = "$url@$targetWidth"
        if (view.getTag(R.id.tag_image_key) == key && view.drawable != null) {
            onLoaded?.invoke()
            return
        }

        cancel(view)
        view.setTag(R.id.tag_image_key, key)

        val memHit = memoryCache.get(key)
        if (memHit != null && !memHit.isRecycled) {
            stats.recordCacheHit()
            view.setBackgroundColor(0)
            view.alpha = 1f
            view.setImageBitmap(memHit)
            onLoaded?.invoke()
            return
        }

        view.setImageDrawable(null)
        view.setBackgroundColor(placeholderColor)

        val job = scope.launch {
            val bitmap = withContext(Dispatchers.IO) { fetchAndDecode(url, targetWidth) }
            if (!isActive || view.getTag(R.id.tag_image_key) != key) return@launch
            if (bitmap != null) {
                memoryCache.put(key, bitmap)
                view.setBackgroundColor(0)
                view.alpha = 0f
                view.setImageBitmap(bitmap)
                view.animate().alpha(1f).setDuration(FADE_IN_MS).start()
                onLoaded?.invoke()
            } else {
                onError?.invoke()
            }
        }
        view.setTag(R.id.tag_image_job, job)
    }

    fun findInMemory(url: String): Bitmap? {
        val prefix = "$url@"
        val snapshot = memoryCache.snapshot()
        for ((key, bitmap) in snapshot) {
            if (key.startsWith(prefix) && !bitmap.isRecycled) {
                return bitmap
            }
        }
        return null
    }

    suspend fun fetchBitmap(url: String, targetWidth: Int = 0): Bitmap? {
        val key = "$url@$targetWidth"
        val memHit = memoryCache.get(key)
        if (memHit != null && !memHit.isRecycled) {
            stats.recordCacheHit()
            return memHit
        }
        val decoded = withContext(Dispatchers.IO) { fetchAndDecode(url, targetWidth) }
        if (decoded != null) {
            memoryCache.put(key, decoded)
        }
        return decoded
    }

    fun loadProgressive(
        view: ImageView,
        thumbUrl: String,
        fullUrl: String,
        targetWidth: Int,
        placeholderColor: Int,
        onFullLoaded: ((Bitmap) -> Unit)? = null,
        onError: (() -> Unit)? = null,
    ) {
        val key = "$fullUrl@$targetWidth"
        if (view.getTag(R.id.tag_image_key) == key && view.drawable != null) {
            memoryCache.get(key)?.takeIf { !it.isRecycled }?.let { onFullLoaded?.invoke(it) }
            return
        }

        cancel(view)
        view.setTag(R.id.tag_image_key, key)

        val fullHit = memoryCache.get(key)
        if (fullHit != null && !fullHit.isRecycled) {
            stats.recordCacheHit()
            view.setBackgroundColor(0)
            view.alpha = 1f
            view.setImageBitmap(fullHit)
            onFullLoaded?.invoke(fullHit)
            return
        }

        val thumbHit = findInMemory(thumbUrl)
        val hasThumb = thumbHit != null
        if (thumbHit != null) {
            view.setBackgroundColor(0)
            view.alpha = 1f
            view.setImageBitmap(thumbHit)
        } else {
            view.setImageDrawable(null)
            view.setBackgroundColor(placeholderColor)
        }

        val job = scope.launch {
            var showedThumb = hasThumb
            if (!showedThumb && thumbUrl != fullUrl) {
                val diskThumb = withContext(Dispatchers.IO) { decodeDiskOnly(thumbUrl, targetWidth / 2) }
                if (isActive && view.getTag(R.id.tag_image_key) == key && diskThumb != null) {
                    showedThumb = true
                    view.setBackgroundColor(0)
                    view.alpha = 1f
                    view.setImageBitmap(diskThumb)
                }
            }
            val bitmap = withContext(Dispatchers.IO) { fetchAndDecode(fullUrl, targetWidth) }
            if (!isActive || view.getTag(R.id.tag_image_key) != key) return@launch
            if (bitmap != null) {
                memoryCache.put(key, bitmap)
                view.setBackgroundColor(0)
                if (showedThumb) {
                    view.alpha = 1f
                    view.setImageBitmap(bitmap)
                } else {
                    view.alpha = 0f
                    view.setImageBitmap(bitmap)
                    view.animate().alpha(1f).setDuration(FADE_IN_MS).start()
                }
                onFullLoaded?.invoke(bitmap)
            } else if (!showedThumb) {
                onError?.invoke()
            }
        }
        view.setTag(R.id.tag_image_job, job)
    }

    fun clear() {
        memoryCache.evictAll()
        diskDir.listFiles()?.forEach { it.delete() }
    }

    fun diskBytes(): Long = diskDir.listFiles()?.sumOf { it.length() } ?: 0L

    fun close() {
        scope.cancel()
    }

    private fun decodeDiskOnly(url: String, targetWidth: Int): Bitmap? {
        val diskFile = File(diskDir, sha256(url))
        if (!diskFile.exists() || diskFile.length() <= 0L) return null
        return decodeSampled(diskFile, targetWidth)
    }

    private suspend fun fetchAndDecode(url: String, targetWidth: Int): Bitmap? {
        if (url.startsWith("file://")) {
            val localFile = Uri.parse(url).path?.let { File(it) } ?: return null
            if (!localFile.exists() || localFile.length() <= 0L) return null
            stats.recordCacheHit()
            return decodeSampled(localFile, targetWidth)
        }

        val diskFile = File(diskDir, sha256(url))
        if (diskFile.exists() && diskFile.length() > 0L) {
            diskFile.setLastModified(System.currentTimeMillis())
            stats.recordCacheHit()
            val decoded = decodeSampled(diskFile, targetWidth)
            if (decoded != null) return decoded
            diskFile.delete()
        }

        val bytes = fetchBytesCancellable(url) ?: return null
        writeDiskFile(diskFile, bytes)
        return decodeSampled(diskFile, targetWidth)
    }

    private suspend fun fetchBytesCancellable(url: String): ByteArray? =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(Request.Builder().url(url).get().build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        if (!res.isSuccessful) {
                            if (cont.isActive) cont.resume(null)
                            return
                        }
                        if (res.networkResponse != null) {
                            stats.recordNetworkFetch()
                        } else {
                            stats.recordCacheHit()
                        }
                        val bytes = runCatching { res.body?.bytes() }.getOrNull()
                        if (cont.isActive) cont.resume(bytes)
                    }
                }
            })
        }

    @Synchronized
    private fun writeDiskFile(target: File, bytes: ByteArray) {
        val tmp = File(diskDir, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        writesSinceTrim++
        if (writesSinceTrim >= TRIM_CHECK_INTERVAL) {
            writesSinceTrim = 0
            trimDiskCache()
        }
    }

    private fun trimDiskCache() {
        val files = diskDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        val oldestFirst = files.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (total <= DISK_TRIM_TARGET_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private fun decodeSampled(file: File, targetWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sample = calculateSampleSize(bounds.outWidth, targetWidth)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
    }

    private fun calculateSampleSize(sourceWidth: Int, targetWidth: Int): Int {
        if (targetWidth <= 0 || sourceWidth <= targetWidth) return 1
        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth) {
            sample *= 2
        }
        return sample
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
