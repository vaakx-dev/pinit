package app.pinit.mobile.media

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val GALLERY_FOLDER = "Pinit"
private const val JPEG_MIME = "image/jpeg"
private const val JPEG_QUALITY = 92
private const val MAX_TITLE_LENGTH = 48
private val UNSAFE_FILE_CHARS = Regex("[^A-Za-z0-9_-]+")

fun saveBitmapToGallery(
    context: Context,
    bitmap: Bitmap,
    titleHint: String = "",
): Result<Uri> = runCatching {
    val resolver = context.contentResolver
    val fileName = buildGalleryFileName(titleHint)
    val uri = insertGalleryEntry(resolver, fileName)
    try {
        writeJpeg(resolver, uri, bitmap)
        publishGalleryEntry(resolver, uri)
        uri
    } catch (error: Throwable) {
        resolver.delete(uri, null, null)
        throw error
    }
}

fun sharePinUrl(context: Context, url: String, title: String = "") {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        if (title.isNotBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, title)
        }
    }
    val chooser = Intent.createChooser(shareIntent, title.ifBlank { "Share pin" }).apply {
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    context.startActivity(chooser)
}

fun copyToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun buildGalleryFileName(titleHint: String): String {
    val cleaned = UNSAFE_FILE_CHARS
        .replace(titleHint.trim(), "_")
        .trim('_')
        .take(MAX_TITLE_LENGTH)
        .ifBlank { "pinit" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    return "${cleaned}_$stamp.jpg"
}

private fun insertGalleryEntry(resolver: ContentResolver, fileName: String): Uri {
    val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    } else {
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, JPEG_MIME)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$GALLERY_FOLDER")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        } else {
            put(MediaStore.Images.Media.TITLE, fileName.removeSuffix(".jpg"))
            put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000L)
        }
    }
    return resolver.insert(collection, values)
        ?: throw IOException("Could not create MediaStore entry for $fileName")
}

private fun writeJpeg(resolver: ContentResolver, uri: Uri, bitmap: Bitmap) {
    val stream = resolver.openOutputStream(uri)
        ?: throw IOException("Could not open output stream for $uri")
    stream.use { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
            throw IOException("Failed to encode bitmap as JPEG")
        }
    }
}

private fun publishGalleryEntry(resolver: ContentResolver, uri: Uri) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.IS_PENDING, 0)
    }
    resolver.update(uri, values, null, null)
}
