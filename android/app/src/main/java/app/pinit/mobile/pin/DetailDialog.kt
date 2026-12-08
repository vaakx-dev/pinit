package app.pinit.mobile.pin

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import app.pinit.mobile.R
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.media.saveBitmapToGallery
import app.pinit.mobile.media.sharePinUrl
import app.pinit.mobile.net.PinitClient
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.applyEdgeToEdge
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.headerIconButton
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.sectionHeader
import app.pinit.mobile.ui.showMultiFolderDialog
import app.pinit.mobile.ui.showTextInputDialog
import app.pinit.mobile.ui.showUndoSnackbar
import app.pinit.mobile.ui.surfaceDrawable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val VIEW_HERO = 0
private const val VIEW_PIN = 1
private const val VIEW_FOOTER = 2

private enum class DragMode { NONE, VERTICAL_DISMISS, HORIZONTAL_STEP }

class PinDetailDialog(
    private val context: Context,
    private val scope: CoroutineScope,
    private val client: PinitClient,
    private val images: ImageStore,
    private val libraryProvider: () -> Library,
    private val showTitlesProvider: () -> Boolean,
    private val dataSaverProvider: () -> Boolean,
    private val onLibraryMutated: () -> Unit,
) {
    fun show(
        initialPin: Pin,
        feedPins: List<Pin> = emptyList(),
        startIndex: Int = -1,
    ) {
        val dialog = Dialog(context, R.style.Theme_Pinit)
        dialog.window?.let { win ->
            win.applyEdgeToEdge()
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val history = ArrayDeque<Pin>()
        var activePin = initialPin
        var activeFeedIndex = if (startIndex in feedPins.indices) startIndex else -1
        var activeFullBitmap: Bitmap? = null
        var activeZoomView: ZoomImageView? = null
        val folderOverrides = mutableMapOf<String, List<String>>()

        var relatedPins = emptyList<Pin>()
        var relatedBookmark: String? = null
        var relatedLoading = false
        var relatedError: String? = null
        var relatedJob: Job? = null

        lateinit var recycler: RecyclerView
        lateinit var adapter: DetailAdapter
        lateinit var feedCounterView: TextView
        lateinit var contentCol: LinearLayout
        lateinit var overlayRoot: FrameLayout

        fun currentFolderIds(pinId: String): List<String> =
            folderOverrides[pinId] ?: libraryProvider().pins[pinId]?.folderIds.orEmpty()

        fun updateFeedCounter() {
            if (activeFeedIndex in feedPins.indices && feedPins.size > 1 && history.isEmpty()) {
                feedCounterView.visibility = View.VISIBLE
                feedCounterView.text = "${activeFeedIndex + 1} / ${feedPins.size}"
            } else {
                feedCounterView.visibility = View.GONE
            }
        }

        fun loadRelated(reset: Boolean) {
            if (relatedLoading && !reset) return
            if (reset) {
                relatedJob?.cancel()
                relatedPins = emptyList()
                relatedBookmark = null
                relatedError = null
            }
            relatedLoading = true
            adapter.updateState(activePin, relatedPins, relatedLoading, relatedError)
            val targetPinId = activePin.id
            relatedJob = scope.launch {
                client.related(targetPinId, relatedBookmark).onSuccess { page ->
                    if (activePin.id != targetPinId) return@onSuccess
                    relatedLoading = false
                    relatedBookmark = page.bookmark
                    relatedError = null
                    relatedPins = if (reset) {
                        page.pins
                    } else {
                        val seen = relatedPins.mapTo(HashSet(relatedPins.size)) { it.id }
                        relatedPins + page.pins.filter { seen.add(it.id) }
                    }
                    adapter.updateState(activePin, relatedPins, relatedLoading, relatedError)
                }.onFailure { err ->
                    if (activePin.id != targetPinId) return@onFailure
                    relatedLoading = false
                    relatedError = err.message ?: "Could not load related pins"
                    adapter.updateState(activePin, relatedPins, relatedLoading, relatedError)
                }
            }
        }

        fun openPin(pin: Pin, pushCurrent: Boolean, nextFeedIndex: Int = activeFeedIndex) {
            if (pushCurrent) {
                history.addLast(activePin)
            }
            activePin = pin
            activeFeedIndex = nextFeedIndex
            activeFullBitmap = null
            updateFeedCounter()
            recycler.scrollToPosition(0)
            loadRelated(reset = true)
        }

        fun stepFeed(delta: Int): Boolean {
            if (history.isNotEmpty() || activeFeedIndex !in feedPins.indices) return false
            val target = activeFeedIndex + delta
            if (target !in feedPins.indices) return false
            openPin(feedPins[target], pushCurrent = false, nextFeedIndex = target)
            return true
        }

        fun navigateBack(): Boolean {
            if (history.isNotEmpty()) {
                val previous = history.removeLast()
                openPin(previous, pushCurrent = false)
                return true
            }
            dialog.dismiss()
            return true
        }

        fun shareCurrentPin() {
            val url = activePin.link ?: activePin.fullUrl(client.baseUrl())
            sharePinUrl(context, url, activePin.title)
        }

        fun downloadCurrentPin() {
            val pin = activePin
            val cachedBitmap = activeFullBitmap
            scope.launch {
                val bitmap = cachedBitmap ?: images.fetchBitmap(pin.fullUrl(client.baseUrl()))
                if (bitmap == null) {
                    Toast.makeText(context, "Image not ready to save", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val saved = withContext(Dispatchers.IO) {
                    saveBitmapToGallery(context, bitmap, pin.title)
                }
                saved.onSuccess {
                    Toast.makeText(context, "Saved to Pictures/Pinit", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun openCurrentSource() {
            val url = activePin.link ?: activePin.fullUrl(client.baseUrl())
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                .onFailure { Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show() }
        }

        fun openFolderPicker(pin: Pin) {
            val folders = libraryProvider().folders
            val existing = currentFolderIds(pin.id).toSet()
            context.showMultiFolderDialog(
                title = if (existing.isEmpty()) "Save to folders" else "Manage folders",
                folders = folders,
                initialSelected = existing,
                onCreateFolder = {
                    context.showTextInputDialog("New folder", "Folder name", confirmLabel = "Create") { name ->
                        scope.launch {
                            client.createFolder(name).onSuccess { created ->
                                client.addPinToFolder(pin, created.id).onSuccess {
                                    folderOverrides[pin.id] = (existing + created.id).toList()
                                    Toast.makeText(context, "Saved to ${created.name}", Toast.LENGTH_SHORT).show()
                                    onLibraryMutated()
                                    adapter.refreshHero()
                                }.onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                                }
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Could not create folder", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                onApply = { chosen ->
                    val toAdd = chosen - existing
                    val toRemove = existing - chosen
                    if (toAdd.isEmpty() && toRemove.isEmpty()) return@showMultiFolderDialog
                    folderOverrides[pin.id] = chosen.toList()
                    adapter.refreshHero()
                    scope.launch {
                        var failed: Throwable? = null
                        for (fid in toAdd) {
                            client.addPinToFolder(pin, fid).onFailure { failed = it }
                        }
                        for (fid in toRemove) {
                            client.removePinFromFolder(pin.id, fid).onFailure { failed = it }
                        }
                        if (failed != null) {
                            folderOverrides.remove(pin.id)
                            Toast.makeText(context, failed?.message ?: "Update failed", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                context,
                                if (chosen.isEmpty()) "Removed from folders" else "Updated folders",
                                Toast.LENGTH_SHORT,
                            ).show()
                            onLibraryMutated()
                        }
                        adapter.refreshHero()
                    }
                },
            )
        }

        fun removePinWithUndo(pin: Pin) {
            val previousFolders = currentFolderIds(pin.id)
            if (previousFolders.isEmpty()) return
            folderOverrides[pin.id] = emptyList()
            adapter.refreshHero()
            showUndoSnackbar(
                host = overlayRoot,
                message = "Removed from library",
                bottomMarginDp = 16,
                onUndo = {
                    folderOverrides[pin.id] = previousFolders
                    adapter.refreshHero()
                },
                onCommit = {
                    scope.launch {
                        for (fid in previousFolders) {
                            client.removePinFromFolder(pin.id, fid)
                        }
                        onLibraryMutated()
                    }
                },
            )
        }

        contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        val (topBar, counter) = buildTopBar(
            onBack = { navigateBack() },
            onShare = { shareCurrentPin() },
            onDownload = { downloadCurrentPin() },
            onOpenSource = { openCurrentSource() },
        )
        feedCounterView = counter
        updateFeedCounter()
        contentCol.addView(topBar)
        contentCol.addView(context.hairlineDivider())

        adapter = DetailAdapter(
            currentFolderIds = ::currentFolderIds,
            onPinClick = { tapped -> openPin(tapped, pushCurrent = true) },
            onHeroZoomBound = { view -> activeZoomView = view },
            onHeroFullBitmap = { bmp -> activeFullBitmap = bmp },
            onManageFolders = ::openFolderPicker,
            onRemovePin = ::removePinWithUndo,
        )

        val lm = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
        }
        recycler = RecyclerView(context).apply {
            layoutManager = lm
            this.adapter = adapter
            setBackgroundColor(Palette.CANVAS)
            setPadding(context.dp(7), 0, context.dp(7), context.dp(20))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0 || relatedLoading || relatedBookmark == null) return
                    val last = lm.findLastVisibleItemPositions(null).maxOrNull() ?: 0
                    if (last >= adapter.itemCount - 6) {
                        loadRelated(reset = false)
                    }
                }
            })
        }
        contentCol.addView(recycler)

        overlayRoot = GestureDismissFrame(
            context = context,
            targetView = contentCol,
            canDismissDown = { activeZoomView?.isZoomed() != true && !recycler.canScrollVertically(-1) },
            canSwipeHorizontal = {
                activeZoomView?.isZoomed() != true && history.isEmpty() && activeFeedIndex in feedPins.indices && feedPins.size > 1
            },
            onDismiss = { dialog.dismiss() },
            onStepHorizontal = { delta -> stepFeed(delta) },
        ).apply {
            setBackgroundColor(Palette.CANVAS)
            addView(contentCol)
        }
        val baseTopStart = context.dp(10)
        val baseTopTop = context.dp(6)
        val baseTopEnd = context.dp(6)
        val baseTopBottom = context.dp(6)
        val baseGridSide = context.dp(7)
        val baseGridBottom = context.dp(20)
        ViewCompat.setOnApplyWindowInsetsListener(overlayRoot) { _, insets ->
            val topBars = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val sideLeft = maxOf(topBars.left, navBars.left)
            val sideRight = maxOf(topBars.right, navBars.right)
            topBar.setPadding(
                baseTopStart + sideLeft,
                baseTopTop + topBars.top,
                baseTopEnd + sideRight,
                baseTopBottom,
            )
            recycler.setPadding(
                baseGridSide + sideLeft,
                0,
                baseGridSide + sideRight,
                baseGridBottom + navBars.bottom,
            )
            insets
        }

        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                navigateBack()
            } else {
                false
            }
        }
        dialog.setOnDismissListener { relatedJob?.cancel() }
        dialog.setContentView(
            overlayRoot,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dialog.show()
        ViewCompat.requestApplyInsets(overlayRoot)
        loadRelated(reset = true)
    }

    private fun buildTopBar(
        onBack: () -> Unit,
        onShare: () -> Unit,
        onDownload: () -> Unit,
        onOpenSource: () -> Unit,
    ): Pair<LinearLayout, TextView> {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(context.dp(10), context.dp(6), context.dp(6), context.dp(6))
        }

        val backBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.interactiveDrawable(
                Palette.RAISED,
                Radii.CONTROL,
                Palette.MONO_RIPPLE,
                Palette.HAIRLINE,
            )
            setPadding(context.dp(12), context.dp(10), context.dp(14), context.dp(10))
            minimumHeight = context.dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener { onBack() }

            val icon = ImageView(context).apply {
                setImageResource(R.drawable.ic_back)
                layoutParams = LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply {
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
        bar.addView(backBtn)

        val counter = TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            fontFeatureSettings = "tnum"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(counter)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 0f)
        }
        bar.addView(spacer)

        bar.addView(context.headerIconButton(R.drawable.ic_share, "Share pin", Palette.TEXT, onShare))
        bar.addView(context.headerIconButton(R.drawable.ic_download, "Download image", Palette.TEXT, onDownload))
        bar.addView(context.headerIconButton(R.drawable.ic_link, "Open source", Palette.MUTED, onOpenSource))

        return bar to counter
    }

    private inner class DetailAdapter(
        private val currentFolderIds: (String) -> List<String>,
        private val onPinClick: (Pin) -> Unit,
        private val onHeroZoomBound: (ZoomImageView) -> Unit,
        private val onHeroFullBitmap: (Bitmap) -> Unit,
        private val onManageFolders: (Pin) -> Unit,
        private val onRemovePin: (Pin) -> Unit,
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var heroPin: Pin? = null
        private var pins: List<Pin> = emptyList()
        private var loading: Boolean = false
        private var error: String? = null
        private var tileWidthPx: Int = 420
        private var boundHeroPinId: String? = null
        private var heroCountView: TextView? = null
        private var heroBadgeHost: LinearLayout? = null
        private var heroActionHost: LinearLayout? = null

        fun updateState(pin: Pin, related: List<Pin>, isLoading: Boolean, err: String?) {
            val pinChanged = heroPin?.id != pin.id
            val oldTail = if (heroPin == null) 0 else itemCount - 1
            heroPin = pin
            pins = related
            loading = isLoading
            error = err
            if (pinChanged) {
                boundHeroPinId = null
                notifyDataSetChanged()
                return
            }
            heroCountView?.text = if (pins.isNotEmpty()) "${pins.size} pins" else ""
            val newTail = itemCount - 1
            val shared = minOf(oldTail, newTail)
            if (shared > 0) notifyItemRangeChanged(1, shared)
            if (newTail > oldTail) {
                notifyItemRangeInserted(1 + oldTail, newTail - oldTail)
            } else if (oldTail > newTail) {
                notifyItemRangeRemoved(1 + newTail, oldTail - newTail)
            }
        }

        fun refreshHero() {
            val pin = heroPin ?: return
            heroBadgeHost?.let { renderFolderBadges(it, pin) }
            heroActionHost?.let { renderActionRow(it, pin) }
        }

        private fun hasFooter(): Boolean = loading || error != null || pins.isEmpty()

        override fun getItemCount(): Int {
            if (heroPin == null) return 0
            return 1 + pins.size + if (hasFooter()) 1 else 0
        }

        override fun getItemViewType(position: Int): Int = when {
            position == 0 -> VIEW_HERO
            position <= pins.size -> VIEW_PIN
            else -> VIEW_FOOTER
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            when (viewType) {
                VIEW_HERO -> HeroHolder(buildHeroContainer())
                VIEW_PIN -> {
                    tileWidthPx = measureColumnWidth(parent, parent.context.dp(5))
                    PinHolder(buildPinTileViews(parent, tileWidthPx))
                }
                else -> FooterHolder(buildFooterContainer())
            }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is HeroHolder -> {
                    val pin = heroPin ?: return
                    if (boundHeroPinId != pin.id) {
                        boundHeroPinId = pin.id
                        populateHero(holder, pin)
                    } else {
                        heroCountView?.text = if (pins.isNotEmpty()) "${pins.size} pins" else ""
                        refreshHero()
                    }
                }
                is PinHolder -> {
                    val pin = pins[position - 1]
                    bindPinTile(
                        views = holder.views,
                        pin = pin,
                        tileWidthPx = tileWidthPx,
                        images = images,
                        baseUrl = client.baseUrl(),
                        showTitles = showTitlesProvider(),
                        compact = dataSaverProvider(),
                        onPinClick = onPinClick,
                    )
                }
                is FooterHolder -> {
                    if (loading) {
                        holder.spinner.visibility = View.VISIBLE
                        holder.status.visibility = View.GONE
                    } else {
                        holder.spinner.visibility = View.GONE
                        holder.status.visibility = View.VISIBLE
                        holder.status.text = error ?: "No related pins found."
                    }
                }
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            super.onViewRecycled(holder)
            if (holder is PinHolder) {
                images.cancel(holder.views.image)
            }
        }

        private fun buildHeroContainer(): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(9), context.dp(12), context.dp(9), context.dp(4))
            layoutParams = StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                isFullSpan = true
            }
        }

        private fun populateHero(holder: HeroHolder, pin: Pin) {
            holder.container.removeAllViews()

            val metrics = context.resources.displayMetrics
            val screenW = metrics.widthPixels
            val heroWidth = (screenW - context.dp(32)).coerceAtLeast(240)
            val minHeroH = context.dp(220)
            val maxHeroH = (metrics.heightPixels * 0.68f).toInt().coerceAtLeast(minHeroH)
            val heroHeight = (heroWidth / pin.aspectRatio()).toInt().coerceIn(minHeroH, maxHeroH)

            val heroRadius = context.dpF(Radii.CARD.toFloat())
            val placeholder = pin.placeholderColor()
            val frame = FrameLayout(context).apply {
                setBackgroundColor(placeholder)
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, heroRadius)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    heroHeight,
                )
            }

            val zoomView = ZoomImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
            }
            onHeroZoomBound(zoomView)

            val loadingSpinner = ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(Palette.TEXT)
                background = context.surfaceDrawable(0xB3141414.toInt(), Radii.CONTROL)
                setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
                layoutParams = FrameLayout.LayoutParams(context.dp(30), context.dp(30)).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    marginEnd = context.dp(10)
                    bottomMargin = context.dp(10)
                }
            }

            val retryBtn = ImageView(context).apply {
                setImageResource(R.drawable.ic_refresh)
                background = context.surfaceDrawable(Palette.RAISED, Radii.CONTROL, Palette.HAIRLINE)
                setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
                    gravity = Gravity.CENTER
                }
            }

            frame.addView(zoomView)
            frame.addView(loadingSpinner)
            frame.addView(retryBtn)

            val base = client.baseUrl()
            val thumbUrl = pin.thumbUrl(base, (screenW / 2).coerceAtLeast(240), dataSaverProvider())
            val fullUrl = pin.fullUrl(base)

            fun loadHero() {
                retryBtn.visibility = View.GONE
                loadingSpinner.visibility = View.VISIBLE
                images.loadProgressive(
                    view = zoomView,
                    thumbUrl = thumbUrl,
                    fullUrl = fullUrl,
                    targetWidth = screenW,
                    placeholderColor = placeholder,
                    onFullLoaded = { bitmap ->
                        loadingSpinner.visibility = View.GONE
                        retryBtn.visibility = View.GONE
                        frame.setBackgroundColor(Palette.SURFACE)
                        onHeroFullBitmap(bitmap)
                    },
                    onError = {
                        loadingSpinner.visibility = View.GONE
                        retryBtn.visibility = View.VISIBLE
                    },
                )
            }
            retryBtn.setOnClickListener {
                images.cancel(zoomView)
                loadHero()
            }
            loadHero()
            holder.container.addView(frame)

            if (pin.title.isNotBlank()) {
                val titleView = TextView(context).apply {
                    text = pin.title
                    includeFontPadding = false
                    setTextColor(Palette.TEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    letterSpacing = -0.01f
                    setPadding(context.dp(2), context.dp(12), context.dp(2), context.dp(4))
                }
                holder.container.addView(titleView)
            }

            val badgeHost = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            heroBadgeHost = badgeHost
            renderFolderBadges(badgeHost, pin)
            holder.container.addView(badgeHost)

            if (!pin.link.isNullOrBlank()) {
                holder.container.addView(buildLinkRow(pin.link))
            }

            val actionHost = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            heroActionHost = actionHost
            renderActionRow(actionHost, pin)
            holder.container.addView(actionHost)

            val meta = if (pins.isNotEmpty()) "${pins.size} pins" else ""
            val (relatedHeader, countView) = context.sectionHeader("More like this", meta)
            heroCountView = countView
            holder.container.addView(relatedHeader)
        }

        private fun renderFolderBadges(host: LinearLayout, pin: Pin) {
            host.removeAllViews()
            val folderIds = currentFolderIds(pin.id)
            if (folderIds.isEmpty()) {
                host.visibility = View.GONE
                return
            }
            val folderMap = libraryProvider().folders.associateBy { it.id }
            val names = folderIds.mapNotNull { folderMap[it]?.name }
            if (names.isEmpty()) {
                host.visibility = View.GONE
                return
            }
            host.visibility = View.VISIBLE
            val scroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                setPadding(0, context.dp(8), 0, context.dp(2))
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (name in names) {
                val badge = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = context.surfaceDrawable(Palette.RAISED, Radii.INNER)
                    setPadding(context.dp(8), context.dp(5), context.dp(9), context.dp(5))
                    val icon = ImageView(context).apply {
                        setImageResource(R.drawable.ic_folder)
                        setColorFilter(Palette.MUTED)
                        layoutParams = LinearLayout.LayoutParams(context.dp(12), context.dp(12)).apply {
                            marginEnd = context.dp(5)
                        }
                    }
                    val label = TextView(context).apply {
                        text = name
                        includeFontPadding = false
                        setTextColor(Palette.TEXT)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    }
                    addView(icon)
                    addView(label)
                }
                row.addView(
                    badge,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = context.dp(6) },
                )
            }
            scroll.addView(row)
            host.addView(scroll)
        }

        private fun buildLinkRow(url: String): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            setPadding(context.dp(2), context.dp(8), context.dp(6), context.dp(8))
            minimumHeight = context.dp(48)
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

        private fun renderActionRow(host: LinearLayout, pin: Pin) {
            host.removeAllViews()
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, context.dp(12), 0, context.dp(4))
            }
            val gap = context.dp(8)
            val savedFolders = currentFolderIds(pin.id)
            val isSaved = savedFolders.isNotEmpty()

            val saveBtn = if (isSaved) {
                val countSuffix = if (savedFolders.size > 1) " (${savedFolders.size})" else ""
                context.secondaryButton("Saved$countSuffix", textColor = Palette.TEXT) {
                    onManageFolders(pin)
                }
            } else {
                context.primaryButton("Save") {
                    onManageFolders(pin)
                }
            }
            row.addView(saveBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (isSaved) marginEnd = gap
            })

            if (isSaved) {
                val removeBtn = context.secondaryButton("Remove", textColor = Palette.MUTED) {
                    onRemovePin(pin)
                }
                row.addView(removeBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            host.addView(row)
        }

        private fun buildFooterContainer(): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(context.dp(16), context.dp(16), context.dp(16), context.dp(16))
            layoutParams = StaggeredGridLayoutManager.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                isFullSpan = true
            }

            val spinner = ProgressBar(context).apply {
                indeterminateTintList = ColorStateList.valueOf(Palette.MUTED)
                layoutParams = LinearLayout.LayoutParams(context.dp(24), context.dp(24))
            }
            val status = TextView(context).apply {
                includeFontPadding = false
                setTextColor(Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.CENTER
            }
            addView(spinner)
            addView(status)
        }
    }

    private class HeroHolder(val container: LinearLayout) : RecyclerView.ViewHolder(container)
    private class PinHolder(val views: PinTileViews) : RecyclerView.ViewHolder(views.root)
    private class FooterHolder(container: LinearLayout) : RecyclerView.ViewHolder(container) {
        val spinner: ProgressBar = container.getChildAt(0) as ProgressBar
        val status: TextView = container.getChildAt(1) as TextView
    }
}

private class GestureDismissFrame(
    context: Context,
    private val targetView: View,
    private val canDismissDown: () -> Boolean,
    private val canSwipeHorizontal: () -> Boolean,
    private val onDismiss: () -> Unit,
    private val onStepHorizontal: (Int) -> Boolean,
) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val dismissThresholdPx = context.dpF(110f)
    private val stepThresholdPx = context.dpF(72f)
    private var downX = 0f
    private var downY = 0f
    private var dragMode = DragMode.NONE

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.pointerCount > 1) {
            dragMode = DragMode.NONE
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                dragMode = DragMode.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (dy > touchSlop && dy > abs(dx) * 1.4f && canDismissDown()) {
                    dragMode = DragMode.VERTICAL_DISMISS
                    return true
                }
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.5f && canSwipeHorizontal()) {
                    dragMode = DragMode.HORIZONTAL_STEP
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = DragMode.NONE
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dragMode == DragMode.NONE) return super.onTouchEvent(event)
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (dragMode == DragMode.VERTICAL_DISMISS) {
                    val shift = dy.coerceAtLeast(0f) * 0.85f
                    targetView.translationY = shift
                    val fade = (1f - shift / (height.coerceAtLeast(1) * 0.65f)).coerceIn(0.45f, 1f)
                    targetView.alpha = fade
                } else if (dragMode == DragMode.HORIZONTAL_STEP) {
                    targetView.translationX = dx * 0.45f
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val mode = dragMode
                dragMode = DragMode.NONE
                if (mode == DragMode.VERTICAL_DISMISS) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && dy > dismissThresholdPx) {
                        onDismiss()
                    } else {
                        targetView.animate().translationY(0f).alpha(1f).setDuration(160L).start()
                    }
                } else if (mode == DragMode.HORIZONTAL_STEP) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && abs(dx) > stepThresholdPx) {
                        onStepHorizontal(if (dx < 0f) 1 else -1)
                    }
                    targetView.animate().translationX(0f).setDuration(150L).start()
                }
            }
        }
        return true
    }
}
