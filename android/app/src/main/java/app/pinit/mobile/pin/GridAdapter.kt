package app.pinit.mobile.pin

import android.graphics.Outline
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF

class PinGridAdapter(
    private val images: ImageStore,
    private val baseUrlProvider: () -> String,
    private val showTitlesProvider: () -> Boolean = { true },
    private val dataSaverProvider: () -> Boolean = { true },
    private val onPinClick: (Pin) -> Unit,
) : RecyclerView.Adapter<PinGridAdapter.TileHolder>() {

    private var items: List<Pin> = emptyList()
    private var tileWidthPx: Int = 420

    fun submitList(pins: List<Pin>) {
        items = pins
        notifyDataSetChanged()
    }

    fun appendList(more: List<Pin>) {
        if (more.isEmpty()) return
        val start = items.size
        items = items + more
        notifyItemRangeInserted(start, more.size)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TileHolder {
        val ctx = parent.context
        val pad = ctx.dp(5)
        val radius = ctx.dpF(Radii.CARD.toFloat())
        val screenWidth = parent.resources.displayMetrics.widthPixels
        tileWidthPx = ((screenWidth - pad * 6) / 2).coerceAtLeast(240)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, ctx.dp(7))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val imageView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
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

        val titleView = TextView(ctx).apply {
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(ctx.dp(2), ctx.dp(6), ctx.dp(2), 0)
        }

        container.addView(imageView)
        container.addView(titleView)
        return TileHolder(container, imageView, titleView)
    }

    override fun onBindViewHolder(holder: TileHolder, position: Int) {
        val pin = items[position]
        val heightPx = (tileWidthPx / pin.aspectRatio()).toInt().coerceIn(tileWidthPx / 2, tileWidthPx * 2)
        val params = holder.image.layoutParams
        if (params.height != heightPx) {
            params.height = heightPx
            holder.image.layoutParams = params
        }

        if (!showTitlesProvider() || pin.title.isBlank()) {
            holder.title.visibility = View.GONE
        } else {
            holder.title.visibility = View.VISIBLE
            holder.title.text = pin.title
        }

        val compact = dataSaverProvider()
        val url = pin.thumbUrl(baseUrlProvider(), tileWidthPx, compact)
        val decodeWidth = if (compact) tileWidthPx else tileWidthPx * 2
        images.load(holder.image, url, decodeWidth, Palette.SURFACE)
        holder.itemView.setOnClickListener { onPinClick(pin) }
    }

    override fun onViewRecycled(holder: TileHolder) {
        super.onViewRecycled(holder)
        images.cancel(holder.image)
    }

    class TileHolder(
        root: View,
        val image: ImageView,
        val title: TextView,
    ) : RecyclerView.ViewHolder(root)
}
