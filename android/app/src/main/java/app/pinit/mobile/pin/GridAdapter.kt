package app.pinit.mobile.pin

import android.content.res.ColorStateList
import android.graphics.Outline
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import app.pinit.mobile.R
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.surfaceDrawable

private object PinDiffCallback : DiffUtil.ItemCallback<Pin>() {
    override fun areItemsTheSame(oldItem: Pin, newItem: Pin): Boolean = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: Pin, newItem: Pin): Boolean = oldItem == newItem
}

fun stablePinId(id: String): Long {
    var hash = 1125899906842597L
    for (ch in id) {
        hash = 31L * hash + ch.code
    }
    return hash
}

fun measureColumnWidth(parent: ViewGroup, tilePadPx: Int): Int {
    val available = (parent.measuredWidth - parent.paddingLeft - parent.paddingRight)
        .takeIf { it > 0 }
        ?: (parent.resources.displayMetrics.widthPixels - parent.paddingLeft - parent.paddingRight)
    return ((available / 2) - tilePadPx * 2).coerceAtLeast(180)
}

fun buildPinTileViews(parent: ViewGroup, tileWidthPx: Int): PinTileViews {
    val ctx = parent.context
    val pad = ctx.dp(5)
    val radius = ctx.dpF(Radii.CARD.toFloat())

    val container = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, ctx.dp(7))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }

    val card = FrameLayout(ctx).apply {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            tileWidthPx,
        )
    }

    val imageView = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }

    val retryIcon = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_refresh)
        background = ctx.surfaceDrawable(Palette.RAISED, Radii.CONTROL, Palette.HAIRLINE)
        setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(ctx.dp(36), ctx.dp(36)).apply {
            gravity = Gravity.CENTER
        }
    }

    card.addView(imageView)
    card.addView(retryIcon)

    val titleView = TextView(ctx).apply {
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(ctx.dp(2), ctx.dp(6), ctx.dp(2), 0)
    }

    container.addView(card)
    container.addView(titleView)
    return PinTileViews(container, card, imageView, retryIcon, titleView)
}

data class PinTileViews(
    val root: View,
    val card: FrameLayout,
    val image: ImageView,
    val retryIcon: ImageView,
    val title: TextView,
)

fun bindPinTile(
    views: PinTileViews,
    pin: Pin,
    tileWidthPx: Int,
    images: ImageStore,
    baseUrl: String,
    showTitles: Boolean,
    compact: Boolean,
    onPinClick: (Pin) -> Unit,
    onPinLongClick: ((Pin) -> Unit)? = null,
) {
    val heightPx = (tileWidthPx / pin.aspectRatio()).toInt().coerceIn(tileWidthPx / 2, tileWidthPx * 2)
    val params = views.card.layoutParams
    if (params.height != heightPx) {
        params.height = heightPx
        views.card.layoutParams = params
    }

    if (!showTitles || pin.title.isBlank()) {
        views.title.visibility = View.GONE
    } else {
        views.title.visibility = View.VISIBLE
        views.title.text = pin.title
    }

    val url = pin.thumbUrl(baseUrl, tileWidthPx, compact)
    val decodeWidth = if (compact) tileWidthPx else tileWidthPx * 2
    val placeholder = pin.placeholderColor()
    var failed = false

    fun loadTile() {
        failed = false
        views.retryIcon.visibility = View.GONE
        views.card.setBackgroundColor(placeholder)
        images.load(
            view = views.image,
            url = url,
            targetWidth = decodeWidth,
            placeholderColor = placeholder,
            onLoaded = {
                failed = false
                views.retryIcon.visibility = View.GONE
                views.card.setBackgroundColor(0)
            },
            onError = {
                failed = true
                views.retryIcon.visibility = View.VISIBLE
            },
        )
    }

    loadTile()
    views.root.setOnClickListener {
        if (failed) {
            images.cancel(views.image)
            loadTile()
        } else {
            onPinClick(pin)
        }
    }
    if (onPinLongClick != null) {
        views.root.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onPinLongClick(pin)
            true
        }
    } else {
        views.root.setOnLongClickListener(null)
    }
}

private const val VIEW_TYPE_PIN = 0
private const val VIEW_TYPE_FOOTER = 1
private const val FOOTER_ITEM_ID = -1L

class PinGridAdapter(
    private val images: ImageStore,
    private val baseUrlProvider: () -> String,
    private val showTitlesProvider: () -> Boolean = { true },
    private val dataSaverProvider: () -> Boolean = { true },
    private val onPinLongClick: ((Pin) -> Unit)? = null,
    private val onPinClick: (Pin) -> Unit,
) : ListAdapter<Pin, RecyclerView.ViewHolder>(PinDiffCallback) {

    private var tileWidthPx: Int = 420
    private var loadingMore: Boolean = false

    init {
        setHasStableIds(true)
    }

    fun currentPins(): List<Pin> = currentList

    fun setLoadingMore(loading: Boolean) {
        if (loadingMore == loading) return
        val footerPos = currentList.size
        loadingMore = loading
        if (loading) {
            notifyItemInserted(footerPos)
        } else {
            notifyItemRemoved(footerPos)
        }
    }

    fun appendList(more: List<Pin>) {
        if (more.isEmpty()) return
        val existing = currentList.mapTo(HashSet(currentList.size)) { it.id }
        val fresh = more.filter { existing.add(it.id) }
        if (fresh.isNotEmpty()) {
            submitList(currentList + fresh)
        }
    }

    override fun getItemCount(): Int = currentList.size + if (loadingMore) 1 else 0

    override fun getItemViewType(position: Int): Int =
        if (position < currentList.size) VIEW_TYPE_PIN else VIEW_TYPE_FOOTER

    override fun getItemId(position: Int): Long =
        if (position < currentList.size) stablePinId(getItem(position).id) else FOOTER_ITEM_ID

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == VIEW_TYPE_FOOTER) {
            val ctx = parent.context
            val box = FrameLayout(ctx).apply {
                setPadding(0, ctx.dp(14), 0, ctx.dp(18))
                layoutParams = StaggeredGridLayoutManager.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    isFullSpan = true
                }
                addView(
                    ProgressBar(ctx).apply {
                        indeterminateTintList = ColorStateList.valueOf(Palette.MUTED)
                        layoutParams = FrameLayout.LayoutParams(ctx.dp(22), ctx.dp(22), Gravity.CENTER)
                    },
                )
            }
            return FooterHolder(box)
        }
        tileWidthPx = measureColumnWidth(parent, parent.context.dp(5))
        return TileHolder(buildPinTileViews(parent, tileWidthPx))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is TileHolder || position >= currentList.size) return
        bindPinTile(
            views = holder.views,
            pin = getItem(position),
            tileWidthPx = tileWidthPx,
            images = images,
            baseUrl = baseUrlProvider(),
            showTitles = showTitlesProvider(),
            compact = dataSaverProvider(),
            onPinClick = onPinClick,
            onPinLongClick = onPinLongClick,
        )
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        if (holder is TileHolder) {
            images.cancel(holder.views.image)
        }
    }

    class TileHolder(val views: PinTileViews) : RecyclerView.ViewHolder(views.root)
    private class FooterHolder(view: View) : RecyclerView.ViewHolder(view)
}
