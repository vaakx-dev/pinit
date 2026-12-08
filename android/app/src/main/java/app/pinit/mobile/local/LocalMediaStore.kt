package app.pinit.mobile.local

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

private const val UPLOADS_DIR_NAME = "pinit_uploads"
private const val THUMBS_DIR_NAME = "thumbs"
private const val THUMB_MAX_PX = 360
private const val THUMB_QUALITY = 82
private val ALLOWED_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif")
private val THUMB_EXTENSIONS = listOf("webp", "jpg", "png")

data class SavedLocalImage(
    val fileUri: String,
    val thumbUri: String,
    val width: Int,
    val height: Int,
)

class LocalMediaStore(context: Context) {
    private val uploadsDir = File(context.filesDir, UPLOADS_DIR_NAME)
    private val thumbsDir = File(uploadsDir, THUMBS_DIR_NAME)

    fun saveImage(bytes: ByteArray, fileNameHint: String = "image.jpg"): SavedLocalImage {
        ensureDirectories()
        val bounds = measureBounds(bytes)
        val extension = resolveExtension(fileNameHint, bounds.mimeType)
        val baseName = UUID.randomUUID().toString()
        val originalFile = File(uploadsDir, "$baseName.$extension")
        originalFile.writeBytes(bytes)

        val fileUri = Uri.fromFile(originalFile).toString()
        val thumbUri = writeThumbnail(bytes, bounds, baseName) ?: fileUri
        return SavedLocalImage(
            fileUri = fileUri,
            thumbUri = thumbUri,
            width = bounds.width.coerceAtLeast(1),
            height = bounds.height.coerceAtLeast(1),
        )
    }

    fun deleteImage(fileUri: String?) {
        val target = resolveManagedFile(fileUri) ?: return
        val baseName = target.nameWithoutExtension
        if (target.exists()) target.delete()
        deleteMatchingOriginals(baseName)
        deleteMatchingThumbnails(baseName)
    }

    private fun ensureDirectories() {
        if (!uploadsDir.exists()) uploadsDir.mkdirs()
        if (!thumbsDir.exists()) thumbsDir.mkdirs()
    }

    private fun measureBounds(bytes: ByteArray): ImageBounds {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return ImageBounds(
            width = options.outWidth,
            height = options.outHeight,
            mimeType = options.outMimeType,
        )
    }

    private fun writeThumbnail(bytes: ByteArray, bounds: ImageBounds, baseName: String): String? {
        if (bounds.width <= 0 || bounds.height <= 0) return null
        val sampled = decodeSampledBitmap(bytes, bounds.width, bounds.height) ?: return null
        val scaled = scaleDownIfNeeded(sampled)
        return try {
            val format = selectThumbFormat(scaled.hasAlpha())
            val thumbFile = File(thumbsDir, "$baseName.${format.extension}")
            FileOutputStream(thumbFile).use { stream ->
                if (!scaled.compress(format.compressFormat, THUMB_QUALITY, stream)) {
                    thumbFile.delete()
                    return null
                }
            }
            Uri.fromFile(thumbFile).toString()
        } finally {
            if (scaled !== sampled) scaled.recycle()
            sampled.recycle()
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, width: Int, height: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(width, height, THUMB_MAX_PX)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap): Bitmap {
        val longestEdge = maxOf(bitmap.width, bitmap.height)
        if (longestEdge <= THUMB_MAX_PX) return bitmap
        val ratio = THUMB_MAX_PX.toFloat() / longestEdge.toFloat()
        val targetWidth = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }

    private fun selectThumbFormat(hasAlpha: Boolean): ThumbFormat {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return ThumbFormat(Bitmap.CompressFormat.WEBP_LOSSY, "webp")
        }
        if (hasAlpha) {
            return ThumbFormat(Bitmap.CompressFormat.PNG, "png")
        }
        return ThumbFormat(Bitmap.CompressFormat.JPEG, "jpg")
    }

    private fun resolveExtension(fileNameHint: String, mimeType: String?): String {
        val fromMime = when (mimeType?.lowercase(Locale.US)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/avif" -> "avif"
            "image/jpeg" -> "jpg"
            else -> null
        }
        if (fromMime != null) return fromMime

        val fromHint = fileNameHint.substringAfterLast('.', "").lowercase(Locale.US)
        return if (fromHint in ALLOWED_EXTENSIONS) fromHint else "jpg"
    }

    private fun resolveManagedFile(fileUri: String?): File? {
        if (fileUri.isNullOrBlank()) return null
        val parsed = Uri.parse(fileUri)
        if (parsed.scheme != "file") return null
        val path = parsed.path ?: return null
        return runCatching {
            val candidate = File(path).canonicalFile
            val rootPath = uploadsDir.canonicalPath
            if (candidate.path.startsWith(rootPath + File.separator)) candidate else null
        }.getOrNull()
    }

    private fun deleteMatchingOriginals(baseName: String) {
        if (baseName.isBlank()) return
        for (ext in ALLOWED_EXTENSIONS) {
            val file = File(uploadsDir, "$baseName.$ext")
            if (file.exists()) file.delete()
        }
    }

    private fun deleteMatchingThumbnails(baseName: String) {
        if (baseName.isBlank()) return
        for (ext in THUMB_EXTENSIONS) {
            val file = File(thumbsDir, "$baseName.$ext")
            if (file.exists()) file.delete()
        }
    }
}

private data class ImageBounds(
    val width: Int,
    val height: Int,
    val mimeType: String?,
)

private data class ThumbFormat(
    val compressFormat: Bitmap.CompressFormat,
    val extension: String,
)

private fun computeSampleSize(width: Int, height: Int, maxEdge: Int): Int {
    var sample = 1
    var halfWidth = width / 2
    var halfHeight = height / 2
    while (maxOf(halfWidth, halfHeight) >= maxEdge) {
        sample *= 2
        halfWidth /= 2
        halfHeight /= 2
    }
    return sample
}
