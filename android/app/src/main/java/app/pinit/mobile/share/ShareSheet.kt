package app.pinit.mobile.share

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import app.pinit.mobile.net.PinitClient
import app.pinit.mobile.pin.Folder
import app.pinit.mobile.pin.Library
import app.pinit.mobile.ui.showChoiceDialog
import app.pinit.mobile.ui.showTextInputDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val URL_REGEX = Regex("https?://\\S+")

class ShareSheet(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: PinitClient,
    private val libraryProvider: () -> Library,
    private val onImported: () -> Unit,
) {
    fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type.orEmpty()
        if (type.startsWith("text/")) {
            val rawText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            val url = URL_REGEX.find(rawText)?.value
            if (url == null) {
                Toast.makeText(context, "No URL found in shared text", Toast.LENGTH_SHORT).show()
                return
            }
            importUrlWithFolderPicker(url)
        } else if (type.startsWith("image/")) {
            val uri = readSharedStream(intent) ?: return
            uploadPickedImage(uri, type)
        }
    }

    fun importUrlWithFolderPicker(url: String) {
        pickFolder("Import URL to folder", allowAuto = true) { folder ->
            importUrl(url, folder?.id)
        }
    }

    fun uploadPickedImage(uri: Uri, mimeType: String? = null) {
        val resolvedMime = mimeType?.takeIf { it.startsWith("image/") }
            ?: context.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") }
            ?: "image/jpeg"
        pickFolder("Upload image to folder", allowAuto = false) { folder ->
            if (folder != null) uploadImage(uri, resolvedMime, folder)
        }
    }

    private fun readSharedStream(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

    private fun pickFolder(title: String, allowAuto: Boolean, onPicked: (Folder?) -> Unit) {
        val folders = libraryProvider().folders
        if (folders.isEmpty() && !allowAuto) {
            promptNewFolder { created -> onPicked(created) }
            return
        }
        val labels = buildList {
            if (allowAuto) add("Auto-create / Default folder")
            folders.forEach { add(it.name) }
            add("+ New folder")
        }
        context.showChoiceDialog(title, labels) { which ->
            val newIndex = labels.lastIndex
            if (which == newIndex) {
                promptNewFolder { created -> onPicked(created) }
            } else if (allowAuto) {
                onPicked(if (which == 0) null else folders[which - 1])
            } else {
                onPicked(folders[which])
            }
        }
    }

    private fun promptNewFolder(onCreated: (Folder) -> Unit) {
        context.showTextInputDialog(
            title = "New folder",
            hint = "Folder name",
            confirmLabel = "Create",
        ) { name ->
            scope.launch {
                client.createFolder(name).onSuccess { folder ->
                    Toast.makeText(context, "Created ${folder.name}", Toast.LENGTH_SHORT).show()
                    onImported()
                    onCreated(folder)
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "Could not create folder", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun importUrl(url: String, folderId: String?) {
        Toast.makeText(context, "Importing...", Toast.LENGTH_SHORT).show()
        scope.launch {
            client.importUrl(url, folderId).onSuccess { result ->
                val dest = result.folderName?.let { " into $it" }.orEmpty()
                Toast.makeText(context, "Imported ${result.imported} item(s)$dest", Toast.LENGTH_LONG).show()
                onImported()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "Import failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun uploadImage(uri: Uri, mimeType: String, folder: Folder) {
        Toast.makeText(context, "Uploading image...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val payload = withContext(Dispatchers.IO) { readImageBytes(uri) }
            if (payload == null) {
                Toast.makeText(context, "Could not read shared image", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (bytes, width, height) = payload
            val ext = mimeType.substringAfter('/', "jpg").substringBefore(';')
            client.uploadImage(folder.id, "share.$ext", mimeType, bytes, width, height).onSuccess {
                Toast.makeText(context, "Uploaded to ${folder.name}", Toast.LENGTH_LONG).show()
                onImported()
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "Upload failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun readImageBytes(uri: Uri): Triple<ByteArray, Int, Int>? = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val w = opts.outWidth.coerceAtLeast(1)
        val h = opts.outHeight.coerceAtLeast(1)
        Triple(bytes, w, h)
    }.getOrNull()
}
