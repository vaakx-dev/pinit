package app.pinit.mobile

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.net.DataStats
import app.pinit.mobile.net.PinitClient
import app.pinit.mobile.net.formatBytes
import app.pinit.mobile.pin.Library
import app.pinit.mobile.pin.LibraryFilter
import app.pinit.mobile.pin.PinDetailDialog
import app.pinit.mobile.pin.PinGridAdapter
import app.pinit.mobile.settings.SettingsStore
import app.pinit.mobile.settings.normalizeServerUrl
import app.pinit.mobile.share.ShareSheet
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.metricTile
import app.pinit.mobile.ui.panelContainer
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.sectionHeader
import app.pinit.mobile.ui.styleField
import app.pinit.mobile.ui.styleSearchInput
import app.pinit.mobile.ui.surfaceDrawable
import app.pinit.mobile.ui.toggleRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val iconRes: Int) {
    LIBRARY("Library", R.drawable.ic_library),
    EXPLORE("Explore", R.drawable.ic_explore),
    SEARCH("Search", R.drawable.ic_search),
    SETTINGS("Settings", R.drawable.ic_settings),
}

private data class TabItemViews(
    val container: LinearLayout,
    val icon: ImageView,
    val label: TextView,
)

class MainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var settings: SettingsStore
    private lateinit var stats: DataStats
    private lateinit var client: PinitClient
    private lateinit var images: ImageStore
    private lateinit var detailDialog: PinDetailDialog
    private lateinit var shareSheet: ShareSheet

    private lateinit var rootFrame: FrameLayout
    private lateinit var connectView: View
    private lateinit var mainView: View

    private lateinit var connectInput: EditText
    private lateinit var connectStatus: TextView
    private lateinit var connectButton: TextView

    private lateinit var tabContent: FrameLayout
    private lateinit var libraryPane: View
    private lateinit var explorePane: View
    private lateinit var searchPane: View
    private lateinit var settingsPane: View
    private val tabItems = mutableMapOf<Tab, TabItemViews>()

    private lateinit var libraryCountMeta: TextView
    private lateinit var chipContainer: LinearLayout
    private lateinit var libraryRefresh: SwipeRefreshLayout
    private lateinit var libraryEmpty: TextView
    private lateinit var libraryAdapter: PinGridAdapter

    private lateinit var exploreCountMeta: TextView
    private lateinit var exploreRefresh: SwipeRefreshLayout
    private lateinit var exploreEmpty: TextView
    private lateinit var exploreAdapter: PinGridAdapter
    private var exploreBookmark: String? = null
    private var exploreLoading = false
    private var exploreLoaded = false

    private lateinit var searchInput: EditText
    private lateinit var searchStatus: TextView
    private lateinit var searchAdapter: PinGridAdapter
    private var searchQuery = ""
    private var searchBookmark: String? = null
    private var searchLoading = false

    private lateinit var settingsServerMeta: TextView
    private lateinit var settingsServerInput: EditText
    private lateinit var settingsStatusText: TextView
    private lateinit var settingsConnLabel: TextView
    private lateinit var metricHitRate: TextView
    private lateinit var metricTransfer: TextView
    private lateinit var metricSaved304: TextView
    private lateinit var metricDiskCache: TextView

    private var library: Library = Library.EMPTY
    private var currentFilter: LibraryFilter = LibraryFilter.All
    private var currentTab: Tab = Tab.LIBRARY
    private var pendingShareIntent: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Palette.PAGE
        window.navigationBarColor = Palette.PAGE

        settings = SettingsStore(this)
        stats = DataStats()
        client = PinitClient(this, settings, stats)
        images = ImageStore(this, client.http, stats)
        detailDialog = PinDetailDialog(
            this,
            scope,
            client,
            images,
            { library },
            { settings.showTitles },
        ) {
            refreshLibrary(force = true)
        }
        shareSheet = ShareSheet(this, scope, client, { library }) {
            refreshLibrary(force = true)
        }

        buildRootUi()
        applyWindowInsets()

        if (intent?.action == Intent.ACTION_SEND) {
            pendingShareIntent = intent
        }

        if (settings.serverUrl.isBlank()) {
            showConnectScreen()
        } else {
            showMainScreen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            if (settings.serverUrl.isBlank()) {
                pendingShareIntent = intent
            } else {
                shareSheet.handleIntent(intent)
            }
        }
    }

    override fun onDestroy() {
        images.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildRootUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Palette.PAGE)
        }
        connectView = buildConnectView()
        mainView = buildMainView()
        rootFrame.addView(connectView)
        rootFrame.addView(mainView)
        setContentView(rootFrame)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun buildConnectView(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Palette.CANVAS)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(20))
        }

        val logoRadius = dpF(Radii.INNER.toFloat())
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_pinit_logo)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, logoRadius)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        }
        val title = TextView(this).apply {
            text = "Connect to Pinit"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Enter your Pinit server URL over Tailscale or LAN."
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(16))
        }

        val (serverHeader, _) = sectionHeader("Server", "HTTP or HTTPS")
        val panel = panelContainer(paddingDp = 12)

        connectInput = EditText(this).apply {
            hint = getString(R.string.server_hint)
            styleField(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine(true)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) {
                    attemptConnect(text.toString(), fromSettings = false)
                    true
                } else {
                    false
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        connectButton = primaryButton("Connect") {
            attemptConnect(connectInput.text.toString(), fromSettings = false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(12)
            }
        }

        connectStatus = TextView(this).apply {
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
            setPadding(dp(2), dp(10), dp(2), 0)
        }

        panel.addView(connectInput)
        panel.addView(connectButton)
        panel.addView(connectStatus)

        box.addView(logo)
        box.addView(title)
        box.addView(subtitle)
        box.addView(serverHeader)
        box.addView(panel)
        scroll.addView(box)
        return scroll
    }

    private fun buildMainView(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
        }

        tabContent = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        libraryPane = buildLibraryPane()
        explorePane = buildExplorePane()
        searchPane = buildSearchPane()
        settingsPane = buildSettingsPane()

        tabContent.addView(libraryPane)
        tabContent.addView(explorePane)
        tabContent.addView(searchPane)
        tabContent.addView(settingsPane)

        container.addView(tabContent)
        container.addView(buildBottomBar())
        return container
    }

    private fun buildTopHeader(titleText: String, metaText: String = ""): Pair<LinearLayout, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val title = TextView(this).apply {
            text = titleText
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val meta = TextView(this).apply {
            text = metaText
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            fontFeatureSettings = "tnum"
        }
        row.addView(title)
        row.addView(meta)
        return row to meta
    }

    private fun buildLibraryPane(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val (header, countMeta) = buildTopHeader("Library")
        libraryCountMeta = countMeta
        col.addView(header)
        col.addView(hairlineDivider())

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(12), dp(10), dp(12), dp(8))
            clipToPadding = false
        }
        val chipTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = surfaceDrawable(Palette.RAISED, Radii.CONTROL, Palette.HAIRLINE)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        chipContainer = chipTrack
        chipScroll.addView(chipTrack)
        col.addView(chipScroll)

        libraryAdapter = PinGridAdapter(images, { client.baseUrl() }, { settings.showTitles }, { settings.dataSaver }) { pin ->
            detailDialog.show(pin)
        }
        val grid = createMasonryGrid(libraryAdapter)

        libraryEmpty = TextView(this).apply {
            text = "No pins yet. Pull down to sync."
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        val holder = FrameLayout(this).apply {
            addView(grid)
            addView(libraryEmpty)
        }

        libraryRefresh = createSwipeRefresh(holder) { refreshLibrary(force = true) }
        col.addView(libraryRefresh)
        return col
    }

    private fun buildExplorePane(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val (header, countMeta) = buildTopHeader("Explore", "Ideas")
        exploreCountMeta = countMeta
        col.addView(header)
        col.addView(hairlineDivider())

        exploreAdapter = PinGridAdapter(images, { client.baseUrl() }, { settings.showTitles }, { settings.dataSaver }) { pin ->
            detailDialog.show(pin)
        }
        val grid = createMasonryGrid(exploreAdapter) {
            if (!exploreLoading && exploreBookmark != null) {
                loadExplore(reset = false)
            }
        }

        exploreEmpty = TextView(this).apply {
            text = "Loading ideas..."
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        val holder = FrameLayout(this).apply {
            addView(grid)
            addView(exploreEmpty)
        }

        exploreRefresh = createSwipeRefresh(holder) { loadExplore(reset = true) }
        col.addView(exploreRefresh)
        return col
    }

    private fun buildSearchPane(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        searchInput = EditText(this).apply {
            hint = "Search pins..."
            styleSearchInput(this)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    runSearch(text.toString(), reset = true)
                    hideKeyboard(this)
                    true
                } else {
                    false
                }
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val goButton = primaryButton("Go") {
            runSearch(searchInput.text.toString(), reset = true)
            hideKeyboard(searchInput)
        }
        bar.addView(searchInput)
        bar.addView(goButton)
        col.addView(bar)
        col.addView(hairlineDivider())

        searchStatus = TextView(this).apply {
            text = "Type a query to search Pinterest & ideas."
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            fontFeatureSettings = "tnum"
            setPadding(dp(16), dp(8), dp(16), dp(6))
        }
        col.addView(searchStatus)

        searchAdapter = PinGridAdapter(images, { client.baseUrl() }, { settings.showTitles }, { settings.dataSaver }) { pin ->
            detailDialog.show(pin)
        }
        val grid = createMasonryGrid(searchAdapter) {
            if (!searchLoading && searchBookmark != null && searchQuery.isNotBlank()) {
                runSearch(searchQuery, reset = false)
            }
        }
        col.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return col
    }

    private fun buildSettingsPane(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val (topRow, connLabel) = buildTopHeader("Settings", "Connected")
        settingsConnLabel = connLabel
        root.addView(topRow)
        root.addView(hairlineDivider())

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Palette.CANVAS)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(2), dp(16), dp(20))
        }

        val (serverHeader, serverMeta) = sectionHeader("Server")
        settingsServerMeta = serverMeta
        col.addView(serverHeader)

        val serverPanel = panelContainer(paddingDp = 12)
        settingsServerInput = EditText(this).apply {
            hint = getString(R.string.server_hint)
            styleField(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val saveServerBtn = primaryButton("Save & Connect") {
            attemptConnect(settingsServerInput.text.toString(), fromSettings = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(10)
            }
        }
        settingsStatusText = TextView(this).apply {
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            visibility = View.GONE
            setPadding(dp(2), dp(10), dp(2), 0)
        }
        serverPanel.addView(settingsServerInput)
        serverPanel.addView(saveServerBtn)
        serverPanel.addView(settingsStatusText)
        col.addView(serverPanel)

        val (statsHeader, _) = sectionHeader("Data Saver & Cache", "150 MB cap")
        col.addView(statsHeader)

        val (hitTile, hitVal) = metricTile("Cache hit rate")
        val (transferTile, transferVal) = metricTile("Session data")
        val (savedTile, savedVal) = metricTile("304 saved")
        val (diskTile, diskVal) = metricTile("Disk cache")
        metricHitRate = hitVal
        metricTransfer = transferVal
        metricSaved304 = savedVal
        metricDiskCache = diskVal

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(hitTile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            addView(transferTile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
            addView(savedTile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            addView(diskTile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        col.addView(row1)
        col.addView(row2)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val refreshStatsBtn = secondaryButton("Refresh Stats") { updateStatsView() }
        val clearCacheBtn = secondaryButton("Clear Cache", textColor = Palette.MUTED) {
            images.clear()
            client.clearCache()
            stats.reset()
            updateStatsView()
            Toast.makeText(this, "Cache cleared", Toast.LENGTH_SHORT).show()
        }
        btnRow.addView(refreshStatsBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        btnRow.addView(clearCacheBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(btnRow)

        val (prefsHeader, _) = sectionHeader("Preferences", "Local")
        col.addView(prefsHeader)

        val prefsPanel = panelContainer(paddingDp = 0)
        prefsPanel.addView(
            toggleRow(
                "Data saver thumbnails",
                "Request compact WebP tiles on grid views",
                settings.dataSaver,
            ) { enabled ->
                settings.dataSaver = enabled
                libraryAdapter.notifyDataSetChanged()
                exploreAdapter.notifyDataSetChanged()
                searchAdapter.notifyDataSetChanged()
            },
        )
        prefsPanel.addView(hairlineDivider(insetDp = 14))
        prefsPanel.addView(
            toggleRow(
                "Show pin titles",
                "Display captions under masonry tiles",
                settings.showTitles,
            ) { enabled ->
                settings.showTitles = enabled
                libraryAdapter.notifyDataSetChanged()
                exploreAdapter.notifyDataSetChanged()
                searchAdapter.notifyDataSetChanged()
            },
        )
        col.addView(prefsPanel)

        scroll.addView(col)
        root.addView(scroll)
        return root
    }

    private fun buildBottomBar(): View {
        val barRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
        }
        barRoot.addView(hairlineDivider())

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        for (tab in Tab.entries) {
            val icon = ImageView(this).apply {
                setImageResource(tab.iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(17), dp(17))
            }
            val label = TextView(this).apply {
                text = tab.label
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(0, dp(3), 0, 0)
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(7), dp(6), dp(7))
                isClickable = true
                isFocusable = true
                setOnClickListener { selectTab(tab) }
                addView(icon)
                addView(label)
            }
            tabItems[tab] = TabItemViews(item, icon, label)
            row.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        barRoot.addView(row)
        return barRoot
    }

    private fun createSwipeRefresh(child: View, onRefresh: () -> Unit): SwipeRefreshLayout =
        SwipeRefreshLayout(this).apply {
            setColorSchemeColors(Palette.INK)
            setProgressBackgroundColorSchemeColor(Palette.RAISED)
            setOnRefreshListener { onRefresh() }
            addView(child)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }

    private fun createMasonryGrid(
        adapter: PinGridAdapter,
        onNearBottom: (() -> Unit)? = null,
    ): RecyclerView {
        val lm = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
        }
        return RecyclerView(this).apply {
            layoutManager = lm
            this.adapter = adapter
            setPadding(dp(7), dp(2), dp(7), dp(12))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            if (onNearBottom != null) {
                addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                        if (dy <= 0) return
                        val last = lm.findLastVisibleItemPositions(null).maxOrNull() ?: 0
                        if (last >= adapter.itemCount - 8) {
                            onNearBottom()
                        }
                    }
                })
            }
        }
    }

    private fun showConnectScreen() {
        connectView.visibility = View.VISIBLE
        mainView.visibility = View.GONE
        connectInput.setText(settings.serverUrl)
    }

    private fun showMainScreen() {
        connectView.visibility = View.GONE
        mainView.visibility = View.VISIBLE
        settingsServerInput.setText(settings.serverUrl)
        settingsServerMeta.text = hostOf(settings.serverUrl)
        selectTab(currentTab)

        val cached = client.readCachedLibrary()
        if (cached != null) {
            applyLibrary(cached)
        }
        refreshLibrary(force = false)

        pendingShareIntent?.let { intent ->
            pendingShareIntent = null
            shareSheet.handleIntent(intent)
        }
    }

    private fun selectTab(tab: Tab) {
        currentTab = tab
        libraryPane.visibility = if (tab == Tab.LIBRARY) View.VISIBLE else View.GONE
        explorePane.visibility = if (tab == Tab.EXPLORE) View.VISIBLE else View.GONE
        searchPane.visibility = if (tab == Tab.SEARCH) View.VISIBLE else View.GONE
        settingsPane.visibility = if (tab == Tab.SETTINGS) View.VISIBLE else View.GONE

        for ((itemTab, views) in tabItems) {
            val active = itemTab == tab
            views.container.background = if (active) {
                interactiveDrawable(Palette.SURFACE, Radii.CONTROL)
            } else {
                interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            }
            val tint = if (active) Palette.TEXT else Palette.MUTED
            views.icon.imageTintList = ColorStateList.valueOf(tint)
            views.label.setTextColor(tint)
            views.label.typeface = if (active) {
                Typeface.create("sans-serif-medium", Typeface.NORMAL)
            } else {
                Typeface.DEFAULT
            }
        }

        if (tab == Tab.EXPLORE && !exploreLoaded) {
            loadExplore(reset = true)
        }
        if (tab == Tab.SETTINGS) {
            updateStatsView()
        }
    }

    private fun attemptConnect(rawUrl: String, fromSettings: Boolean) {
        val url = normalizeServerUrl(rawUrl)
        if (url.isBlank()) {
            showConnectStatus("Enter a valid server URL", fromSettings)
            return
        }
        hideKeyboard(if (fromSettings) settingsServerInput else connectInput)
        connectButton.isEnabled = false
        showConnectStatus("Checking server...", fromSettings)

        scope.launch {
            client.checkServer(url).onSuccess {
                settings.serverUrl = url
                settings.clearSyncState()
                connectButton.isEnabled = true
                if (fromSettings) {
                    settingsServerMeta.text = hostOf(url)
                    settingsConnLabel.text = "Connected"
                    showConnectStatus("Connected to $url", fromSettings = true)
                    refreshLibrary(force = true)
                } else {
                    connectStatus.visibility = View.GONE
                    showMainScreen()
                }
            }.onFailure { err ->
                connectButton.isEnabled = true
                if (fromSettings) {
                    settingsConnLabel.text = "Offline"
                }
                showConnectStatus(err.message ?: "Could not reach server", fromSettings)
            }
        }
    }

    private fun showConnectStatus(message: String, fromSettings: Boolean) {
        if (fromSettings) {
            settingsStatusText.visibility = View.VISIBLE
            settingsStatusText.text = message
        } else {
            connectStatus.visibility = View.VISIBLE
            connectStatus.text = message
        }
    }

    private fun refreshLibrary(force: Boolean) {
        libraryRefresh.isRefreshing = true
        scope.launch {
            client.syncLibrary(force).onSuccess { fetch ->
                applyLibrary(fetch.library)
                libraryRefresh.isRefreshing = false
                logStats(if (fetch.fromCache) "library_cache" else "library_network")
            }.onFailure { err ->
                libraryRefresh.isRefreshing = false
                Toast.makeText(this@MainActivity, err.message ?: "Sync failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyLibrary(next: Library) {
        library = next
        rebuildChips()
        val pins = library.pinsForFilter(currentFilter)
        libraryCountMeta.text = "${pins.size} pins"
        libraryAdapter.submitList(pins)
        libraryEmpty.visibility = if (pins.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun rebuildChips() {
        chipContainer.removeAllViews()
        val filters = buildList<Pair<String, LibraryFilter>> {
            add("All (${library.pins.size})" to LibraryFilter.All)
            for (folder in library.folders) {
                val count = library.folderPins[folder.id]?.size ?: 0
                add("${folder.name} ($count)" to LibraryFilter.ByFolder(folder.id, folder.name))
            }
            for (board in library.boards) {
                val count = library.boardPins[board.id]?.size ?: 0
                add("${board.name} ($count)" to LibraryFilter.ByBoard(board.id, board.name))
            }
        }

        for ((label, filter) in filters) {
            val selected = filter == currentFilter
            val chip = TextView(this).apply {
                text = label
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextColor(if (selected) Palette.TEXT else Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                fontFeatureSettings = "tnum"
                background = if (selected) {
                    interactiveDrawable(Palette.SELECTED, Radii.INNER)
                } else {
                    interactiveDrawable(Color.TRANSPARENT, Radii.INNER)
                }
                setPadding(dp(10), dp(6), dp(10), dp(6))
                minHeight = dp(28)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    currentFilter = filter
                    applyLibrary(library)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(2)
            }
            chipContainer.addView(chip, lp)
        }
    }

    private fun loadExplore(reset: Boolean) {
        if (exploreLoading) return
        exploreLoading = true
        if (reset) {
            exploreBookmark = null
            exploreRefresh.isRefreshing = true
        }
        scope.launch {
            val result = client.ideas(exploreBookmark).recoverCatching {
                client.explore(exploreBookmark).getOrThrow()
            }
            exploreLoading = false
            exploreRefresh.isRefreshing = false
            result.onSuccess { page ->
                exploreLoaded = true
                exploreBookmark = page.bookmark
                if (reset) {
                    exploreAdapter.submitList(page.pins)
                } else {
                    exploreAdapter.appendList(page.pins)
                }
                exploreCountMeta.text = "${exploreAdapter.itemCount} ideas"
                exploreEmpty.visibility = if (exploreAdapter.itemCount == 0) View.VISIBLE else View.GONE
                if (exploreAdapter.itemCount == 0) {
                    exploreEmpty.text = "No ideas available right now."
                }
                logStats("explore")
            }.onFailure { err ->
                if (exploreAdapter.itemCount == 0) {
                    exploreEmpty.visibility = View.VISIBLE
                    exploreEmpty.text = err.message ?: "Could not load explore feed"
                }
            }
        }
    }

    private fun runSearch(rawQuery: String, reset: Boolean) {
        val q = rawQuery.trim()
        if (q.isEmpty() || searchLoading) return
        searchLoading = true
        if (reset) {
            searchQuery = q
            searchBookmark = null
            searchStatus.text = "Searching \"$q\"..."
        }
        scope.launch {
            client.search(q, searchBookmark).onSuccess { page ->
                searchLoading = false
                searchBookmark = page.bookmark
                if (reset) {
                    searchAdapter.submitList(page.pins)
                } else {
                    searchAdapter.appendList(page.pins)
                }
                searchStatus.text = "${searchAdapter.itemCount} results for \"$q\""
                logStats("search")
            }.onFailure { err ->
                searchLoading = false
                searchStatus.text = err.message ?: "Search failed"
            }
        }
    }

    private fun updateStatsView() {
        val snap = stats.snapshot()
        metricHitRate.text = "${snap.hitRatePercent}%"
        metricTransfer.text = formatBytes(snap.networkBytes)
        metricSaved304.text = "${snap.notModifiedCount}"
        metricDiskCache.text = formatBytes(images.diskBytes())
        settingsServerMeta.text = hostOf(settings.serverUrl)
        logStats("settings_view")
    }

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).let { listOfNotNull(it.host, it.port.takeIf { p -> p > 0 }).joinToString(":") } }
            .getOrDefault("")

    private fun logStats(tag: String) {
        val snap = stats.snapshot()
        Log.i(
            "PinitStats",
            "event=$tag bytes=${snap.networkBytes} hits=${snap.cacheHits} fetches=${snap.networkFetches} notMod=${snap.notModifiedCount} hitRate=${snap.hitRatePercent}% disk=${images.diskBytes()}",
        )
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }
}
