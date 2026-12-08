package app.pinit.mobile.pin

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import app.pinit.mobile.R
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.net.PinitClient
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.sectionHeader
import app.pinit.mobile.ui.showChoiceDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class PinDetailDialog(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: PinitClient,
    private val images: ImageStore,
    private val libraryProvider: () -> Library,
    private val showTitlesProvider: () -> Boolean,
    private val onLibraryMutated: () -> Unit,
) {
    fun show(pin: Pin) {
        val dialog = Dialog(context, R.style.Theme_Pinit)
        dialog.window?.let { win ->
            WindowCompat.setDecorFitsSystemWindows(win, false)
            win.statusBarColor = Palette.PAGE
            win.navigationBarColor = Palette.PAGE
        }

        val pad = context.dp(14)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        root.addView(buildTopBar(dialog, pad))
        root.addView(context.hairlineDivider())

        val scroll = ScrollView(context).apply {
            setBackgroundColor(Palette.CANVAS)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(12), context.dp(16), pad * 2)
        }

        content.addView(buildZoomFrame(pin))
        content.addView(buildTitleView(pin, pad))
        if (!pin.link.isNullOrBlank()) {
            content.addView(buildLinkRow(pin.link))
        }
        content.addView(buildActionRow(pin, dialog))

        val (relatedHeader, relatedCount) = context.sectionHeader("More like this")
        content.addView(relatedHeader)

        val relatedStatus = TextView(context).apply {
            text = "Loading related pins..."
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(context.dp(2), 0, context.dp(2), context.dp(8))
        }
        content.addView(relatedStatus)

        val relatedAdapter = PinGridAdapter(images, { client.baseUrl() }, showTitlesProvider) { tapped ->
            dialog.dismiss()
            show(tapped)
        }
        val relatedGrid = RecyclerView(context).apply {
            layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL).apply {
                gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
            }
            adapter = relatedAdapter
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        content.addView(relatedGrid)

        scroll.addView(content)
        root.addView(scroll)
        dialog.setContentView(
            root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dialog.show()

        scope.launch {
            client.related(pin.id, null).onSuccess { page ->
                if (page.pins.isEmpty()) {
                    relatedCount.text = "0"
                    relatedStatus.text = "No related pins found."
                } else {
                    relatedCount.text = "${page.pins.size} pins"
                    relatedStatus.visibility = View.GONE
                    relatedAdapter.submitList(page.pins)
                }
            }.onFailure { err ->
                relatedStatus.text = err.message ?: "Could not load related pins"
            }
        }
    }

    private fun buildTopBar(dialog: Dialog, pad: Int): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))

            val backBtn = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = context.interactiveDrawable(
                    Palette.RAISED,
                    Radii.CONTROL,
                    Palette.MONO_RIPPLE,
                    Palette.HAIRLINE,
                )
                setPadding(context.dp(10), context.dp(7), context.dp(12), context.dp(7))
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss() }

                val icon = ImageView(context).apply {
                    setImageResource(R.drawable.ic_back)
                    layoutParams = LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply {
                        marginEnd = context.dp(6)
                    }
                }
                val label = TextView(context).apply {
                    text = "Back"
                    includeFontPadding = false
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(Palette.TEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                addView(icon)
                addView(label)
            }

            val hint = TextView(context).apply {
                text = "Pinch or double-tap to zoom"
                includeFontPadding = false
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setTextColor(Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(backBtn)
            addView(hint)
        }

    private fun buildZoomFrame(pin: Pin): ZoomImageView {
        val zoomHeight = (context.resources.displayMetrics.heightPixels * 0.54f).toInt()
        val radius = context.dpF(Radii.CARD.toFloat())
        val screenW = context.resources.displayMetrics.widthPixels
        return ZoomImageView(context).apply {
            setBackgroundColor(Palette.SURFACE)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                zoomHeight,
            )
            images.load(this, pin.fullUrl(client.baseUrl()), screenW, Palette.SURFACE)
        }
    }

    private fun buildTitleView(pin: Pin, pad: Int): TextView = TextView(context).apply {
        text = pin.title.ifBlank { "Untitled Pin" }
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = -0.01f
        setPadding(context.dp(2), pad, context.dp(2), context.dp(4))
    }

    private fun buildLinkRow(url: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = context.interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
        setPadding(context.dp(2), context.dp(6), context.dp(6), context.dp(8))
        isClickable = true
        isFocusable = true
        setOnClickListener {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }

        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_link)
            layoutParams = LinearLayout.LayoutParams(context.dp(14), context.dp(14)).apply {
                marginEnd = context.dp(6)
            }
        }
        val textView = TextView(context).apply {
            text = url
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(icon)
        addView(textView)
    }

    private fun buildActionRow(pin: Pin, dialog: Dialog): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(10), 0, context.dp(4))
        }
        val gap = context.dp(8)
        val existingFolderId = libraryProvider().pins[pin.id]?.folderIds?.firstOrNull()

        val saveBtn = context.primaryButton("Save") {
            pickFolder("Save to folder") { folder ->
                scope.launch {
                    client.addPinToFolder(pin, folder.id).onSuccess {
                        Toast.makeText(context, "Saved to ${folder.name}", Toast.LENGTH_SHORT).show()
                        onLibraryMutated()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        row.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (existingFolderId != null) marginEnd = gap
        })

        if (existingFolderId != null) {
            val moveBtn = context.secondaryButton("Move") {
                pickFolder("Move to folder") { folder ->
                    scope.launch {
                        client.movePin(pin.id, existingFolderId, folder.id).onSuccess {
                            Toast.makeText(context, "Moved to ${folder.name}", Toast.LENGTH_SHORT).show()
                            onLibraryMutated()
                        }.onFailure { err ->
                            Toast.makeText(context, err.message ?: "Move failed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            row.addView(moveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gap
            })

            val removeBtn = context.secondaryButton("Remove", textColor = Palette.MUTED) {
                scope.launch {
                    client.removePinFromFolder(pin.id, existingFolderId).onSuccess {
                        Toast.makeText(context, "Removed from folder", Toast.LENGTH_SHORT).show()
                        onLibraryMutated()
                        dialog.dismiss()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "Remove failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            row.addView(removeBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    private fun pickFolder(title: String, onPicked: (Folder) -> Unit) {
        val folders = libraryProvider().folders
        if (folders.isEmpty()) {
            Toast.makeText(context, "No folders in library yet", Toast.LENGTH_SHORT).show()
            return
        }
        context.showChoiceDialog(title, folders.map { it.name }) { which ->
            onPicked(folders[which])
        }
    }
}
