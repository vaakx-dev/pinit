package app.pinit.mobile

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.pinit.mobile.media.ImageStore
import app.pinit.mobile.media.copyToClipboard
import app.pinit.mobile.media.saveBitmapToGallery
import app.pinit.mobile.media.sharePinUrl
import app.pinit.mobile.net.ConnectivityObserver
import app.pinit.mobile.net.DataStats
import app.pinit.mobile.net.PinitClient
import app.pinit.mobile.net.formatBytes
import app.pinit.mobile.pin.Folder
import app.pinit.mobile.pin.Library
import app.pinit.mobile.pin.LibraryFilter
import app.pinit.mobile.pin.Pin
import app.pinit.mobile.pin.PinDetailDialog
import app.pinit.mobile.pin.PinGridAdapter
import app.pinit.mobile.settings.SettingsStore
import app.pinit.mobile.settings.normalizeServerUrl
import app.pinit.mobile.share.ShareSheet
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.PinQuickAction
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.applyEdgeToEdge
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.headerIconButton
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.metricTile
import app.pinit.mobile.ui.panelContainer
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.sectionHeader
import app.pinit.mobile.ui.segmentedControl
import app.pinit.mobile.ui.showActionSheet
import app.pinit.mobile.ui.showChoiceDialog
import app.pinit.mobile.ui.showConfirmDialog
import app.pinit.mobile.ui.showMultiFolderDialog
import app.pinit.mobile.ui.showPinQuickSheet
import app.pinit.mobile.ui.showTextInputDialog
import app.pinit.mobile.ui.showUndoSnackbar
import app.pinit.mobile.ui.styleField
import app.pinit.mobile.ui.surfaceDrawable
import app.pinit.mobile.ui.toggleRow
import app.pinit.mobile.update.AppUpdater
import app.pinit.mobile.update.UpdateStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class Tab(val label: String, val iconRes: Int) {
    LIBRARY("Library", R.drawable.ic_library),
    EXPLORE("Explore", R.drawable.ic_explore),
    SEARCH("Search", R.drawable.ic_search),
    SETTINGS("Settings", R.drawable.ic_settings),
}

private enum class ExploreMode { IDEAS, EXPLORE }

private enum class SearchScope { PINTEREST, LIBRARY }

private data class ExploreTopic(val label: String, val category: String?)

private val EXPLORE_TOPICS = listOf(
    ExploreTopic("Featured", null),
    ExploreTopic("Art", "art"),
    ExploreTopic("Architecture", "architecture"),
    ExploreTopic("Design", "design"),
    ExploreTopic("Photography", "photography"),
    ExploreTopic("Fashion", "fashion"),
    ExploreTopic("Illustrations", "illustrations"),
    ExploreTopic("3D", "3d"),
)

private const val SEARCH_DEBOUNCE_MS = 350L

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
    private lateinit var connectivity: ConnectivityObserver
    private lateinit var updater: AppUpdater
    private lateinit var detailDialog: PinDetailDialog
    private lateinit var shareSheet: ShareSheet

    private lateinit var rootFrame: FrameLayout
    private lateinit var mainView: View
    private lateinit var bottomBar: View
    private lateinit var offlineBanner: LinearLayout
    private lateinit var offlineBannerText: TextView
    private lateinit var updateBanner: LinearLayout
    private lateinit var updateBannerText: TextView
    private lateinit var updateBannerInstallBtn: TextView
    private lateinit var libraryHeader: LinearLayout
    private lateinit var librarySyncBtn: ImageView
    private lateinit var exploreHeader: LinearLayout
    private lateinit var searchChrome: LinearLayout
    private lateinit var settingsHeader: LinearLayout
    private var topInsetPx = 0
    private var navBottomInsetPx = 0
    private var imeBottomInsetPx = 0
    private var sideLeftInsetPx = 0
    private var sideRightInsetPx = 0

    private lateinit var tabContent: FrameLayout
    private lateinit var libraryPane: View
    private lateinit var explorePane: View
    private lateinit var searchPane: View
    private lateinit var settingsPane: View
    private val tabItems = mutableMapOf<Tab, TabItemViews>()

    private lateinit var libraryCountMeta: TextView
    private lateinit var chipContainer: LinearLayout
    private lateinit var libraryGrid: RecyclerView
    private lateinit var libraryRefresh: SwipeRefreshLayout
    private lateinit var libraryEmpty: LinearLayout
    private lateinit var libraryAdapter: PinGridAdapter

    private lateinit var exploreCountMeta: TextView
    private lateinit var exploreTopicScroll: HorizontalScrollView
    private lateinit var exploreTopicContainer: LinearLayout
    private lateinit var exploreGrid: RecyclerView
    private lateinit var exploreRefresh: SwipeRefreshLayout
    private lateinit var exploreEmpty: TextView
    private lateinit var exploreAdapter: PinGridAdapter
    private var exploreMode: ExploreMode = ExploreMode.IDEAS
    private var exploreTopic: ExploreTopic = EXPLORE_TOPICS.first()
    private var exploreBookmark: String? = null
    private var exploreLoading = false
    private var exploreLoaded = false

    private lateinit var searchInput: EditText
    private lateinit var searchClearBtn: ImageView
    private lateinit var searchRecentSection: LinearLayout
    private lateinit var searchRecentChips: LinearLayout
    private lateinit var searchStatus: TextView
    private lateinit var searchGrid: RecyclerView
    private lateinit var searchAdapter: PinGridAdapter
    private var searchScope: SearchScope = SearchScope.PINTEREST
    private var searchQuery = ""
    private var searchBookmark: String? = null
    private var searchLoading = false
    private var searchDebounceJob: Job? = null

    private lateinit var settingsServerMeta: TextView
    private lateinit var settingsLocalHint: TextView
    private lateinit var settingsRemoteFields: LinearLayout
    private lateinit var settingsServerInput: EditText
    private lateinit var settingsFallbackInput: EditText
    private lateinit var settingsStatusText: TextView
    private lateinit var settingsConnLabel: TextView
    private lateinit var updateStatusText: TextView
    private lateinit var updateNotesText: TextView
    private lateinit var updateProgressTrack: FrameLayout
    private lateinit var updateProgressFill: View
    private lateinit var updateCheckBtn: TextView
    private lateinit var updateInstallBtn: TextView
    private lateinit var githubTokenBox: LinearLayout
    private lateinit var githubTokenInput: EditText
    private var latestUpdateStatus: UpdateStatus? = null
    private var updateCheckRunning = false
    private var updateDownloadRunning = false
    private var updateBannerDismissed = false
    private var startupUpdateChecked = false
    private var pendingInstallApk: File? = null
    private lateinit var diagnosticsBody: LinearLayout
    private lateinit var diagnosticsChevron: ImageView
    private var diagnosticsExpanded = false
    private lateinit var metricHitRate: TextView
    private lateinit var metricTransfer: TextView
    private lateinit var metricSaved304: TextView
    private lateinit var metricDiskCache: TextView

    private var library: Library = Library.EMPTY
    private val hiddenPinIds = mutableSetOf<String>()
    private var currentFilter: LibraryFilter = LibraryFilter.All
    private var currentTab: Tab = Tab.LIBRARY
    private var pendingShareIntent: Intent? = null
    private var networkOnline = true
    private var serverReachable = true

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            shareSheet.uploadPickedImage(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.applyEdgeToEdge()

        settings = SettingsStore(this)
        stats = DataStats()
        client = PinitClient(this, settings, stats)
        images = ImageStore(this, client.http, stats)
        connectivity = ConnectivityObserver(this)
        updater = AppUpdater(this, client)
        detailDialog = PinDetailDialog(
            this,
            scope,
            client,
            images,
            { library },
            { settings.showTitles },
            { settings.dataSaver },
        ) {
            refreshLibrary(force = true)
        }
        shareSheet = ShareSheet(this, scope, client, { library }) {
            refreshLibrary(force = true)
        }

        buildRootUi()
        applyWindowInsets()
        wireBackNavigation()

        if (intent?.action == Intent.ACTION_SEND) {
            pendingShareIntent = intent
        }

        showMainScreen()
    }

    override fun onStart() {
        super.onStart()
        connectivity.start { online ->
            val wasOffline = !networkOnline
            networkOnline = online
            if (!online && !client.isStandalone) {
                serverReachable = false
            }
            updateConnectivityUi()
            if (online) {
                if (client.isStandalone) {
                    if (wasOffline && currentTab == Tab.EXPLORE && exploreAdapter.currentPins().isEmpty()) {
                        loadExplore(reset = true)
                    }
                } else {
                    checkServerHealthAndRefresh(refreshIfBack = wasOffline || !serverReachable)
                }
            }
        }
    }

    override fun onStop() {
        connectivity.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val apk = pendingInstallApk
        if (apk != null && apk.exists() && updater.canInstallPackages()) {
            pendingInstallApk = null
            launchApkInstall(apk)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_SEND) {
            shareSheet.handleIntent(intent)
        }
    }

    override fun onDestroy() {
        searchDebounceJob?.cancel()
        client.cancelSearch()
        client.close()
        images.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun buildRootUi() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Palette.PAGE)
        }
        mainView = buildMainView()
        rootFrame.addView(mainView)
        setContentView(rootFrame)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val topBars = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val imeBars = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInsetPx = topBars.top
            navBottomInsetPx = navBars.bottom
            imeBottomInsetPx = imeBars.bottom
            sideLeftInsetPx = maxOf(topBars.left, navBars.left)
            sideRightInsetPx = maxOf(topBars.right, navBars.right)
            applyEdgeInsets()
            insets
        }
        ViewCompat.requestApplyInsets(rootFrame)
    }

    private fun applyEdgeInsets() {
        val offlineVisible = offlineBanner.visibility == View.VISIBLE
        val updateVisible = updateBanner.visibility == View.VISIBLE
        offlineBanner.setPadding(0, if (offlineVisible) topInsetPx else 0, 0, 0)
        updateBanner.setPadding(0, if (!offlineVisible && updateVisible) topInsetPx else 0, 0, 0)
        val headerTopExtra = if (offlineVisible || updateVisible) 0 else topInsetPx
        libraryHeader.setPadding(dp(16), dp(6) + headerTopExtra, dp(10), dp(6))
        exploreHeader.setPadding(dp(16), dp(6) + headerTopExtra, dp(10), dp(6))
        settingsHeader.setPadding(dp(16), dp(6) + headerTopExtra, dp(10), dp(6))
        searchChrome.setPadding(dp(16), dp(10) + headerTopExtra, dp(16), dp(10))

        val imeOpen = imeBottomInsetPx > navBottomInsetPx
        mainView.setPadding(sideLeftInsetPx, 0, sideRightInsetPx, if (imeOpen) imeBottomInsetPx else 0)
        bottomBar.setPadding(0, 0, 0, if (imeOpen) 0 else navBottomInsetPx)
    }

    private fun buildMainView(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
        }

        offlineBanner = buildOfflineBanner()
        updateBanner = buildUpdateBanner()
        container.addView(offlineBanner)
        container.addView(updateBanner)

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
        bottomBar = buildBottomBar()
        container.addView(bottomBar)
        return container
    }

    private fun buildOfflineBanner(): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.SURFACE)
            visibility = View.GONE
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(2), dp(8), dp(2))
            minimumHeight = dp(48)
        }
        offlineBannerText = TextView(this).apply {
            text = "Offline · Showing cached data"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val retryBtn = TextView(this).apply {
            text = "Retry"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = interactiveDrawable(Palette.RAISED, Radii.CONTROL, Palette.MONO_RIPPLE, Palette.HAIRLINE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minHeight = dp(36)
            isClickable = true
            isFocusable = true
        }
        val retryTouch = FrameLayout(this).apply {
            minimumHeight = dp(48)
            minimumWidth = dp(48)
            isClickable = true
            isFocusable = true
            addView(
                retryBtn,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER
                },
            )
            setOnClickListener {
                checkServerHealthAndRefresh(refreshIfBack = true)
            }
        }
        row.addView(offlineBannerText)
        row.addView(retryTouch)
        wrapper.addView(row)
        wrapper.addView(hairlineDivider())
        return wrapper
    }

    private fun buildUpdateBanner(): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.SURFACE)
            visibility = View.GONE
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(2), dp(4), dp(2))
            minimumHeight = dp(48)
        }
        updateBannerText = TextView(this).apply {
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        updateBannerInstallBtn = TextView(this).apply {
            text = "Install"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Palette.ON_INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = interactiveDrawable(Palette.INK, Radii.CONTROL, Palette.INK_RIPPLE)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minHeight = dp(36)
            isClickable = true
            isFocusable = true
        }
        val installTouch = FrameLayout(this).apply {
            minimumHeight = dp(48)
            minimumWidth = dp(48)
            isClickable = true
            isFocusable = true
            addView(
                updateBannerInstallBtn,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER
                },
            )
            setOnClickListener { startApkUpdateDownload() }
        }
        val dismissBtn = headerIconButton(R.drawable.ic_close, "Dismiss update", Palette.MUTED) {
            updateBannerDismissed = true
            updateBanner.visibility = View.GONE
            applyEdgeInsets()
        }
        row.addView(updateBannerText)
        row.addView(installTouch)
        row.addView(dismissBtn)
        wrapper.addView(row)
        wrapper.addView(hairlineDivider())
        return wrapper
    }

    private fun buildTopHeader(title: String, metaText: String = ""): Pair<LinearLayout, TextView> {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(dp(16), dp(6), dp(10), dp(6))
            minimumHeight = dp(52)
        }
        val titleView = TextView(this).apply {
            text = title
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val metaView = TextView(this).apply {
            text = metaText
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            fontFeatureSettings = "tnum"
            setPadding(dp(4), 0, dp(6), 0)
        }
        header.addView(titleView)
        header.addView(metaView)
        return header to metaView
    }

    private fun buildLibraryPane(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val (header, countMeta) = buildTopHeader("Library", "0 pins")
        libraryHeader = header
        libraryCountMeta = countMeta
        librarySyncBtn = headerIconButton(R.drawable.ic_refresh, "Sync Pinterest", Palette.MUTED) {
            triggerPinterestSync()
        }
        val addBtn = headerIconButton(R.drawable.ic_plus, "Add to library", Palette.TEXT) {
            openLibraryAddSheet()
        }
        header.addView(librarySyncBtn)
        header.addView(addBtn)
        col.addView(header)
        col.addView(hairlineDivider())

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(16), dp(2), dp(16), dp(2))
            clipToPadding = false
        }
        chipContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(chipContainer)
        col.addView(chipScroll)

        libraryAdapter = PinGridAdapter(
            images = images,
            baseUrlProvider = { client.baseUrl() },
            showTitlesProvider = { settings.showTitles },
            dataSaverProvider = { settings.dataSaver },
            onPinLongClick = { pin -> handlePinLongClick(pin) },
        ) { pin ->
            openPinDetail(pin, libraryAdapter.currentPins())
        }
        libraryGrid = createMasonryGrid(libraryAdapter)

        libraryEmpty = buildLibraryEmptyState()

        val holder = FrameLayout(this).apply {
            addView(libraryGrid)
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
        exploreHeader = header
        exploreCountMeta = countMeta
        col.addView(header)
        col.addView(hairlineDivider())

        val controlsWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }
        val (modeSegment, _) = segmentedControl(listOf("Ideas", "Explore"), 0) { index ->
            val next = if (index == 0) ExploreMode.IDEAS else ExploreMode.EXPLORE
            if (next != exploreMode) {
                exploreMode = next
                exploreTopicScroll.visibility = if (exploreMode == ExploreMode.EXPLORE) View.VISIBLE else View.GONE
                loadExplore(reset = true)
            }
        }
        controlsWrap.addView(
            modeSegment,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        col.addView(controlsWrap)

        exploreTopicScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(16), dp(2), dp(16), dp(2))
            clipToPadding = false
            visibility = View.GONE
        }
        exploreTopicContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        exploreTopicScroll.addView(exploreTopicContainer)
        col.addView(exploreTopicScroll)
        rebuildExploreTopics()

        exploreAdapter = PinGridAdapter(
            images = images,
            baseUrlProvider = { client.baseUrl() },
            showTitlesProvider = { settings.showTitles },
            dataSaverProvider = { settings.dataSaver },
            onPinLongClick = { pin -> handlePinLongClick(pin) },
        ) { pin ->
            openPinDetail(pin, exploreAdapter.currentPins())
        }
        exploreGrid = createMasonryGrid(exploreAdapter) {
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
            addView(exploreGrid)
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

        val chrome = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        searchChrome = chrome

        val searchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = surfaceDrawable(Palette.SURFACE, Radii.CONTROL, Palette.HAIRLINE)
            minimumHeight = dp(48)
        }
        val searchIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_search)
            setColorFilter(Palette.MUTED)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        searchInput = EditText(this).apply {
            hint = "Search Pinterest or your pins..."
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            background = null
            setPadding(0, dp(10), dp(4), dp(10))
            minHeight = dp(48)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine(true)
            setOnFocusChangeListener { _, hasFocus ->
                val border = if (hasFocus) Palette.INDICATOR else Palette.HAIRLINE
                searchBox.background = surfaceDrawable(Palette.SURFACE, Radii.CONTROL, border)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    val q = text.toString().trim()
                    if (q.isNotEmpty()) {
                        searchDebounceJob?.cancel()
                        settings.addRecentSearch(q)
                        rebuildRecentSearches()
                        runSearch(q, reset = true)
                    }
                    hideKeyboard(this)
                    true
                } else {
                    false
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    onSearchTextChanged(s?.toString().orEmpty())
                }
            })
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchClearBtn = headerIconButton(R.drawable.ic_close, "Clear search", Palette.MUTED) {
            clearSearchState()
        }.apply {
            visibility = View.GONE
        }
        searchBox.addView(searchIcon)
        searchBox.addView(searchInput)
        searchBox.addView(searchClearBtn)
        chrome.addView(searchBox)

        val (scopeToggle, _) = segmentedControl(listOf("Pinterest", "Your pins"), 0) { index ->
            val next = if (index == 0) SearchScope.PINTEREST else SearchScope.LIBRARY
            if (next != searchScope) {
                searchScope = next
                client.cancelSearch()
                searchDebounceJob?.cancel()
                val q = searchInput.text.toString().trim()
                if (q.isNotEmpty()) {
                    runSearch(q, reset = true)
                } else {
                    updateSearchIdleState()
                }
            }
        }
        chrome.addView(
            scopeToggle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            },
        )

        col.addView(chrome)
        col.addView(hairlineDivider())

        searchRecentSection = buildRecentSearchesSection()
        col.addView(searchRecentSection)

        searchStatus = TextView(this).apply {
            text = "Search Pinterest or your saved pins."
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            fontFeatureSettings = "tnum"
            setPadding(dp(16), dp(8), dp(16), dp(6))
        }
        col.addView(searchStatus)

        searchAdapter = PinGridAdapter(
            images = images,
            baseUrlProvider = { client.baseUrl() },
            showTitlesProvider = { settings.showTitles },
            dataSaverProvider = { settings.dataSaver },
            onPinLongClick = { pin -> handlePinLongClick(pin) },
        ) { pin ->
            openPinDetail(pin, searchAdapter.currentPins())
        }
        searchGrid = createMasonryGrid(
            adapter = searchAdapter,
            onNearBottom = {
                if (searchScope == SearchScope.PINTEREST && !searchLoading && searchBookmark != null && searchQuery.isNotBlank()) {
                    runSearch(searchQuery, reset = false)
                }
            },
            onScrollDrag = { hideKeyboard(searchInput) },
        )
        col.addView(searchGrid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        rebuildRecentSearches()
        return col
    }

    private fun buildRecentSearchesSection(): LinearLayout {
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(6), dp(16), dp(2))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = "RECENT SEARCHES"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.06f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearAll = TextView(this).apply {
            text = "Clear all"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = interactiveDrawable(Color.TRANSPARENT, Radii.INNER)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                settings.clearRecentSearches()
                rebuildRecentSearches()
            }
        }
        headerRow.addView(label)
        headerRow.addView(clearAll)
        section.addView(headerRow)

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        searchRecentChips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(searchRecentChips)
        section.addView(chipScroll)
        return section
    }

    private fun buildSettingsPane(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
        }

        val (topRow, connLabel) = buildTopHeader("Settings", "Checking...")
        settingsHeader = topRow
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

        val (serverHeader, serverMeta) = sectionHeader("Storage & Sync")
        settingsServerMeta = serverMeta
        col.addView(serverHeader)

        val serverPanel = panelContainer(paddingDp = 12)
        val initialModeIndex = if (settings.useRemoteServer) 1 else 0
        val (storageModeSegment, _) = segmentedControl(
            listOf("On this phone", "Remote server"),
            initialModeIndex,
        ) { index ->
            val remote = index == 1
            if (settings.useRemoteServer != remote) {
                settings.useRemoteServer = remote
                applyStorageModeUi()
                if (!remote) {
                    currentFilter = LibraryFilter.All
                    refreshLibrary(force = true)
                } else if (settings.serverUrl.isNotBlank()) {
                    checkServerHealthAndRefresh(refreshIfBack = true)
                }
            }
        }
        serverPanel.addView(
            storageModeSegment,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        settingsLocalHint = TextView(this).apply {
            text = "On-device library · No server required"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(dp(2), dp(10), dp(2), dp(2))
        }
        serverPanel.addView(settingsLocalHint)

        settingsRemoteFields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val primaryLabel = TextView(this).apply {
            text = "Primary URL"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        settingsServerInput = EditText(this).apply {
            hint = getString(R.string.server_hint)
            styleField(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val fallbackLabel = TextView(this).apply {
            text = "Fallback URL (optional, LAN / Tailscale)"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(2), dp(10), dp(2), dp(6))
        }
        settingsFallbackInput = EditText(this).apply {
            hint = "http://192.168.1.10:4321"
            styleField(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val serverActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val saveServerBtn = primaryButton("Save & Connect") {
            val fallback = normalizeServerUrl(settingsFallbackInput.text.toString())
            settings.secondaryServerUrl = fallback
            client.secondaryBaseUrl = fallback.ifBlank { null }
            attemptConnect(settingsServerInput.text.toString())
        }
        val syncPinterestBtn = secondaryButton("Sync Pinterest") {
            triggerPinterestSync()
        }
        serverActions.addView(saveServerBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        serverActions.addView(syncPinterestBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        settingsStatusText = TextView(this).apply {
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            visibility = View.GONE
            setPadding(dp(2), dp(10), dp(2), 0)
        }
        settingsRemoteFields.addView(primaryLabel)
        settingsRemoteFields.addView(settingsServerInput)
        settingsRemoteFields.addView(fallbackLabel)
        settingsRemoteFields.addView(settingsFallbackInput)
        settingsRemoteFields.addView(serverActions)
        settingsRemoteFields.addView(settingsStatusText)
        serverPanel.addView(settingsRemoteFields)
        col.addView(serverPanel)

        val (prefsHeader, _) = sectionHeader("Preferences", "Local")
        col.addView(prefsHeader)

        val prefsPanel = panelContainer(paddingDp = 0)
        prefsPanel.addView(
            toggleRow(
                "Data saver thumbnails",
                "Use 236px grid tiles to save mobile data",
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

        val (updatesHeader, _) = sectionHeader("App Updates", "v${BuildConfig.VERSION_NAME}")
        col.addView(updatesHeader)
        col.addView(buildUpdatesPanel())

        val (diagHeader, _) = sectionHeader("Storage & Diagnostics", "150 MB cap")
        col.addView(diagHeader)

        val diagPanel = panelContainer(paddingDp = 0)
        val diagToggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
        }
        val diagTitle = TextView(this).apply {
            text = "Cache & Diagnostics"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        diagnosticsChevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
        }
        diagToggleRow.addView(diagTitle)
        diagToggleRow.addView(diagnosticsChevron)
        diagPanel.addView(diagToggleRow)

        diagnosticsBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val diagDivider = hairlineDivider(insetDp = 14).apply {
            visibility = View.GONE
        }
        diagPanel.addView(diagDivider)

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

        diagnosticsBody.addView(row1)
        diagnosticsBody.addView(row2)
        diagnosticsBody.addView(btnRow)
        diagPanel.addView(diagnosticsBody)
        col.addView(diagPanel)

        diagToggleRow.setOnClickListener {
            diagnosticsExpanded = !diagnosticsExpanded
            val vis = if (diagnosticsExpanded) View.VISIBLE else View.GONE
            diagDivider.visibility = vis
            diagnosticsBody.visibility = vis
            diagnosticsChevron.animate().rotation(if (diagnosticsExpanded) 180f else 0f).setDuration(150L).start()
            if (diagnosticsExpanded) {
                updateStatsView()
            }
        }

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
                setPadding(dp(6), dp(8), dp(6), dp(8))
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                setOnClickListener { onTabTapped(tab) }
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
        onScrollDrag: (() -> Unit)? = null,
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
            if (onNearBottom != null || onScrollDrag != null) {
                addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                        if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                            onScrollDrag?.invoke()
                        }
                    }

                    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                        if (onNearBottom == null || dy <= 0) return
                        val last = lm.findLastVisibleItemPositions(null).maxOrNull() ?: 0
                        if (last >= adapter.itemCount - 8) {
                            onNearBottom()
                        }
                    }
                })
            }
        }
    }

    private fun buildLibraryEmptyState(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(dp(24), dp(48), dp(24), dp(32))
        }
        val title = TextView(this).apply {
            text = "No saved pins yet"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Save pins from Explore or Search, or add your own."
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(18))
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val exploreBtn = primaryButton("Explore pins") {
            selectTab(Tab.EXPLORE)
        }
        val addBtn = secondaryButton("Add pin / folder") {
            openLibraryAddSheet()
        }
        actions.addView(exploreBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        actions.addView(addBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(title)
        box.addView(subtitle)
        box.addView(actions)
        return box
    }

    private fun applyStorageModeUi() {
        val remote = settings.useRemoteServer
        settingsLocalHint.visibility = if (remote) View.GONE else View.VISIBLE
        settingsRemoteFields.visibility = if (remote) View.VISIBLE else View.GONE
        librarySyncBtn.visibility = if (client.isStandalone) View.GONE else View.VISIBLE
        settingsServerMeta.text = if (client.isStandalone) {
            "On this phone"
        } else {
            hostOf(client.baseUrl()).ifBlank { "Not connected" }
        }
        updateConnectivityUi()
    }

    private fun showMainScreen() {
        mainView.visibility = View.VISIBLE
        settingsServerInput.setText(settings.serverUrl)
        settingsFallbackInput.setText(settings.secondaryServerUrl)
        applyStorageModeUi()

        val initialLib = client.readCachedLibrary()
        if (initialLib != null) {
            applyLibrary(initialLib)
        }
        if (!client.isStandalone) {
            client.readCachedIdeas()?.let { cached ->
                exploreAdapter.submitList(cached.pins)
                exploreCountMeta.text = "${cached.pins.size} ideas"
                exploreEmpty.visibility = if (cached.pins.isEmpty()) View.VISIBLE else View.GONE
            }
        }

        val startOnExplore = client.isStandalone && (initialLib == null || initialLib.pins.isEmpty())
        selectTab(if (startOnExplore) Tab.EXPLORE else Tab.LIBRARY)

        checkServerHealthAndRefresh(refreshIfBack = false)
        refreshLibrary(force = false)
        if (settings.autoCheckUpdates && !startupUpdateChecked) {
            startupUpdateChecked = true
            checkForUpdates(force = false, showToast = false)
        }

        pendingShareIntent?.let { intent ->
            pendingShareIntent = null
            shareSheet.handleIntent(intent)
        }
    }

    private fun wireBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        currentTab == Tab.SEARCH && (searchQuery.isNotBlank() || searchInput.text.isNotBlank()) -> {
                            clearSearchState()
                        }
                        currentTab == Tab.LIBRARY && currentFilter != LibraryFilter.All -> {
                            currentFilter = LibraryFilter.All
                            applyLibrary(library)
                        }
                        currentTab != Tab.LIBRARY -> selectTab(Tab.LIBRARY)
                        else -> {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            },
        )
    }

    private fun onTabTapped(tab: Tab) {
        if (tab == currentTab) {
            val target = when (tab) {
                Tab.LIBRARY -> libraryGrid
                Tab.EXPLORE -> exploreGrid
                Tab.SEARCH -> searchGrid
                Tab.SETTINGS -> null
            }
            target?.smoothScrollToPosition(0)
            return
        }
        selectTab(tab)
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
                interactiveDrawable(Palette.RAISED, Radii.CONTROL)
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
            checkServerHealthAndRefresh(refreshIfBack = false)
        }
    }

    private fun openPinDetail(pin: Pin, feed: List<Pin>) {
        val index = feed.indexOfFirst { it.id == pin.id }
        detailDialog.show(pin, feed, index)
    }

    private fun openLibraryAddSheet() {
        showActionSheet(
            title = "Add to library",
            items = listOf(
                R.drawable.ic_plus to "Upload photo",
                R.drawable.ic_link to "Import from URL",
                R.drawable.ic_folder to "New folder",
            ),
        ) { which ->
            when (which) {
                0 -> pickImageLauncher.launch("image/*")
                1 -> promptImportUrl()
                2 -> promptCreateFolder()
            }
        }
    }

    private fun promptImportUrl() {
        showTextInputDialog(
            title = "Import from URL",
            hint = "https://pinterest.com/pin/...",
            confirmLabel = "Import",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ) { url ->
            shareSheet.importUrlWithFolderPicker(url)
        }
    }

    private fun promptCreateFolder() {
        showTextInputDialog(
            title = "New folder",
            hint = "Folder name",
            confirmLabel = "Create",
        ) { name ->
            val folders = library.folders
            if (folders.isEmpty()) {
                createFolderRequest(name, null)
            } else {
                val labels = listOf("None (top-level)") + orderedFolderItems(library).map { it.first }
                val ordered = orderedFolderItems(library)
                showChoiceDialog("Parent folder", labels) { which ->
                    val parentId = if (which == 0) null else ordered[which - 1].second.id
                    createFolderRequest(name, parentId)
                }
            }
        }
    }

    private fun createFolderRequest(name: String, parentId: String?) {
        scope.launch {
            client.createFolder(name, parentId).onSuccess { folder ->
                Toast.makeText(this@MainActivity, "Created ${folder.name}", Toast.LENGTH_SHORT).show()
                refreshLibrary(force = true)
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, err.message ?: "Could not create folder", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openFolderActions(folder: Folder) {
        showActionSheet(
            title = folder.name,
            items = listOf(
                R.drawable.ic_folder to "Rename folder",
                R.drawable.ic_trash to "Delete folder",
            ),
        ) { which ->
            when (which) {
                0 -> showTextInputDialog(
                    title = "Rename folder",
                    hint = "Folder name",
                    initialValue = folder.name,
                    confirmLabel = "Rename",
                ) { nextName ->
                    scope.launch {
                        client.renameFolder(folder.id, nextName).onSuccess {
                            Toast.makeText(this@MainActivity, "Renamed to $nextName", Toast.LENGTH_SHORT).show()
                            refreshLibrary(force = true)
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Rename failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                1 -> showConfirmDialog(
                    title = "Delete folder",
                    message = "Delete \"${folder.name}\"? Pins inside will be removed from this folder.",
                    confirmLabel = "Delete",
                ) {
                    scope.launch {
                        client.deleteFolder(folder.id).onSuccess {
                            val active = currentFilter
                            if (active is LibraryFilter.ByFolder && active.folderId == folder.id) {
                                currentFilter = LibraryFilter.All
                            }
                            Toast.makeText(this@MainActivity, "Deleted ${folder.name}", Toast.LENGTH_SHORT).show()
                            refreshLibrary(force = true)
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Delete failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun handlePinLongClick(pin: Pin) {
        val savedFolders = library.pins[pin.id]?.folderIds.orEmpty()
        val saved = savedFolders.isNotEmpty()
        showPinQuickSheet(pin, saved) { action ->
            when (action) {
                PinQuickAction.SAVE_OR_FOLDERS -> openPinFolderPicker(pin, savedFolders)
                PinQuickAction.DOWNLOAD -> downloadPin(pin)
                PinQuickAction.SHARE -> {
                    val url = pin.link?.ifBlank { null } ?: pin.fullUrl(client.baseUrl())
                    sharePinUrl(this, url, pin.title)
                }
                PinQuickAction.COPY_LINK -> {
                    val url = pin.link?.ifBlank { null } ?: pin.fullUrl(client.baseUrl())
                    copyToClipboard(this, "Pin link", url)
                    Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
                }
                PinQuickAction.OPEN_IN_BROWSER -> {
                    val url = pin.link?.ifBlank { null } ?: pin.fullUrl(client.baseUrl())
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
                PinQuickAction.REMOVE -> removePinWithUndo(pin, savedFolders)
            }
        }
    }

    private fun openPinFolderPicker(pin: Pin, currentFolders: List<String>) {
        val existing = currentFolders.toSet()
        showMultiFolderDialog(
            title = if (existing.isEmpty()) "Save to folders" else "Manage folders",
            folders = library.folders,
            initialSelected = existing,
            onCreateFolder = {
                showTextInputDialog("New folder", "Folder name", confirmLabel = "Create") { name ->
                    scope.launch {
                        client.createFolder(name).onSuccess { created ->
                            client.addPinToFolder(pin, created.id).onSuccess {
                                Toast.makeText(this@MainActivity, "Saved to ${created.name}", Toast.LENGTH_SHORT).show()
                                refreshLibrary(force = true)
                            }.onFailure { err ->
                                Toast.makeText(this@MainActivity, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure { err ->
                            Toast.makeText(this@MainActivity, err.message ?: "Could not create folder", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onApply = { chosen ->
                val toAdd = chosen - existing
                val toRemove = existing - chosen
                if (toAdd.isEmpty() && toRemove.isEmpty()) return@showMultiFolderDialog
                scope.launch {
                    var failed: Throwable? = null
                    for (fid in toAdd) {
                        client.addPinToFolder(pin, fid).onFailure { failed = it }
                    }
                    for (fid in toRemove) {
                        client.removePinFromFolder(pin.id, fid).onFailure { failed = it }
                    }
                    if (failed != null) {
                        Toast.makeText(this@MainActivity, failed?.message ?: "Update failed", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            if (chosen.isEmpty()) "Removed from folders" else "Updated folders",
                            Toast.LENGTH_SHORT,
                        ).show()
                        refreshLibrary(force = true)
                    }
                }
            },
        )
    }

    private fun downloadPin(pin: Pin) {
        Toast.makeText(this, "Saving to gallery...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val bitmap = images.fetchBitmap(pin.fullUrl(client.baseUrl()))
            if (bitmap == null) {
                Toast.makeText(this@MainActivity, "Could not load image", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val saved = withContext(Dispatchers.IO) {
                saveBitmapToGallery(this@MainActivity, bitmap, pin.title)
            }
            saved.onSuccess {
                Toast.makeText(this@MainActivity, "Saved to Pictures/Pinit", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(this@MainActivity, err.message ?: "Save failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun removePinWithUndo(pin: Pin, folderIds: List<String>) {
        if (folderIds.isEmpty()) return
        hiddenPinIds.add(pin.id)
        applyLibrary(library)
        showUndoSnackbar(
            host = rootFrame,
            message = "Removed from library",
            bottomMarginDp = 76,
            onUndo = {
                hiddenPinIds.remove(pin.id)
                applyLibrary(library)
            },
            onCommit = {
                scope.launch {
                    for (fid in folderIds) {
                        client.removePinFromFolder(pin.id, fid)
                    }
                    hiddenPinIds.remove(pin.id)
                    refreshLibrary(force = true)
                }
            },
        )
    }

    private fun triggerPinterestSync() {
        Toast.makeText(this, "Syncing Pinterest...", Toast.LENGTH_SHORT).show()
        scope.launch {
            client.triggerSync().onSuccess {
                markReachable(true)
                Toast.makeText(this@MainActivity, "Pinterest sync started", Toast.LENGTH_SHORT).show()
                refreshLibrary(force = true)
            }.onFailure { err ->
                markReachable(false)
                Toast.makeText(this@MainActivity, err.message ?: "Sync failed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun checkServerHealthAndRefresh(refreshIfBack: Boolean) {
        if (client.isStandalone) {
            serverReachable = true
            updateConnectivityUi()
            return
        }
        scope.launch {
            val healthy = client.checkHealth()
            serverReachable = healthy
            updateConnectivityUi()
            if (healthy) {
                settingsServerMeta.text = hostOf(client.baseUrl())
                if (refreshIfBack) {
                    refreshLibrary(force = false)
                }
            }
        }
    }

    private fun markReachable(reachable: Boolean) {
        if (client.isStandalone) {
            serverReachable = true
            updateConnectivityUi()
            return
        }
        serverReachable = reachable
        updateConnectivityUi()
    }

    private fun updateConnectivityUi() {
        if (client.isStandalone) {
            offlineBanner.visibility = if (networkOnline) View.GONE else View.VISIBLE
            offlineBannerText.text = "Offline · Local library available"
            settingsConnLabel.text = "On-device"
            applyEdgeInsets()
            return
        }
        val online = networkOnline && serverReachable
        offlineBanner.visibility = if (online || settings.serverUrl.isBlank()) View.GONE else View.VISIBLE
        applyEdgeInsets()
        offlineBannerText.text = if (!networkOnline) {
            "No internet connection · Showing cached data"
        } else {
            "Server unreachable · Showing cached data"
        }
        settingsConnLabel.text = if (online) "Connected" else "Offline"
    }

    private fun attemptConnect(rawUrl: String) {
        val url = normalizeServerUrl(rawUrl)
        if (url.isBlank()) {
            showConnectStatus("Enter a valid server URL")
            return
        }
        hideKeyboard(settingsServerInput)
        showConnectStatus("Checking server...")

        scope.launch {
            client.checkServer(url).onSuccess {
                settings.serverUrl = url
                settings.useRemoteServer = true
                settings.clearSyncState()
                markReachable(true)
                applyStorageModeUi()
                showConnectStatus("Connected to $url")
                refreshLibrary(force = true)
            }.onFailure { err ->
                markReachable(false)
                showConnectStatus(err.message ?: "Could not reach server")
            }
        }
    }

    private fun showConnectStatus(message: String) {
        settingsStatusText.visibility = View.VISIBLE
        settingsStatusText.text = message
    }

    private fun refreshLibrary(force: Boolean) {
        libraryRefresh.isRefreshing = true
        scope.launch {
            client.syncLibrary(force).onSuccess { fetch ->
                markReachable(true)
                applyLibrary(fetch.library)
                libraryRefresh.isRefreshing = false
                logStats(if (fetch.fromCache) "library_cache" else "library_network")
            }.onFailure { err ->
                markReachable(false)
                libraryRefresh.isRefreshing = false
                Toast.makeText(this@MainActivity, err.message ?: "Sync failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun applyLibrary(next: Library) {
        library = next
        rebuildChips()
        val pins = library.pinsForFilter(currentFilter).filterNot { it.id in hiddenPinIds }
        libraryCountMeta.text = "${pins.size} pins"
        libraryAdapter.submitList(pins)
        libraryEmpty.visibility = if (pins.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun rebuildChips() {
        chipContainer.removeAllViews()
        val orderedFolders = orderedFolderItems(library)

        addFilterPill("All", LibraryFilter.All)
        for ((label, folder) in orderedFolders) {
            addFilterPill(label, LibraryFilter.ByFolder(folder.id, folder.name), folder)
        }
        if (orderedFolders.isNotEmpty() && library.boards.isNotEmpty()) {
            val sep = View(this).apply {
                setBackgroundColor(Palette.HAIRLINE)
                layoutParams = LinearLayout.LayoutParams(dp(1).coerceAtLeast(1), dp(18)).apply {
                    marginStart = dp(2)
                    marginEnd = dp(10)
                }
            }
            chipContainer.addView(sep)
        }
        for (board in library.boards) {
            addFilterPill(board.name, LibraryFilter.ByBoard(board.id, board.name))
        }
    }

    private fun orderedFolderItems(lib: Library): List<Pair<String, Folder>> {
        val byParent = lib.folders.groupBy { it.parentId }
        val result = mutableListOf<Pair<String, Folder>>()
        fun visit(parentId: String?, prefix: String) {
            val children = byParent[parentId].orEmpty()
            for (folder in children) {
                val label = if (prefix.isEmpty()) folder.name else "$prefix / ${folder.name}"
                result.add(label to folder)
                visit(folder.id, label)
            }
        }
        visit(null, "")
        val visitedIds = result.mapTo(HashSet(result.size)) { it.second.id }
        for (folder in lib.folders) {
            if (folder.id !in visitedIds) {
                result.add(folder.name to folder)
            }
        }
        return result
    }

    private fun addFilterPill(label: String, filter: LibraryFilter, folder: Folder? = null) {
        val selected = filter == currentFilter
        val pill = TextView(this).apply {
            text = label
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(if (selected) Palette.TEXT else Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
            background = interactiveDrawable(
                if (selected) Palette.SELECTED else Palette.SURFACE,
                Radii.CONTROL,
            )
            setPadding(dp(12), dp(7), dp(12), dp(7))
            minHeight = dp(32)
        }
        val touchWrap = FrameLayout(this).apply {
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            addView(
                pill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                },
            )
            setOnClickListener {
                currentFilter = filter
                applyLibrary(library)
            }
            if (folder != null) {
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    openFolderActions(folder)
                    true
                }
            }
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginEnd = dp(8)
        }
        chipContainer.addView(touchWrap, lp)
    }

    private fun rebuildExploreTopics() {
        exploreTopicContainer.removeAllViews()
        for (topic in EXPLORE_TOPICS) {
            val selected = topic == exploreTopic
            val pill = TextView(this).apply {
                text = topic.label
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextColor(if (selected) Palette.TEXT else Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                background = interactiveDrawable(
                    if (selected) Palette.SELECTED else Palette.SURFACE,
                    Radii.CONTROL,
                )
                setPadding(dp(12), dp(7), dp(12), dp(7))
                minHeight = dp(32)
            }
            val touchWrap = FrameLayout(this).apply {
                minimumHeight = dp(48)
                isClickable = true
                isFocusable = true
                addView(
                    pill,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        gravity = Gravity.CENTER_VERTICAL
                    },
                )
                setOnClickListener {
                    if (exploreTopic != topic) {
                        exploreTopic = topic
                        rebuildExploreTopics()
                        loadExplore(reset = true)
                    }
                }
            }
            exploreTopicContainer.addView(
                touchWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = dp(8)
                },
            )
        }
    }

    private fun loadExplore(reset: Boolean) {
        if (exploreLoading && !reset) return
        exploreLoading = true
        if (reset) {
            exploreBookmark = null
            exploreRefresh.isRefreshing = true
            exploreAdapter.setLoadingMore(false)
        } else {
            exploreAdapter.setLoadingMore(true)
        }
        val targetMode = exploreMode
        val targetTopic = exploreTopic
        scope.launch {
            val result = when (targetMode) {
                ExploreMode.IDEAS -> client.fetchIdeas(exploreBookmark).recoverCatching {
                    client.fetchExplore(null, exploreBookmark).getOrThrow()
                }
                ExploreMode.EXPLORE -> client.fetchExplore(targetTopic.category, exploreBookmark)
            }
            if (targetMode != exploreMode || targetTopic != exploreTopic) return@launch
            exploreLoading = false
            exploreRefresh.isRefreshing = false
            exploreAdapter.setLoadingMore(false)
            result.onSuccess { page ->
                markReachable(true)
                exploreLoaded = true
                exploreBookmark = page.bookmark
                if (reset) {
                    exploreAdapter.submitList(page.pins)
                } else {
                    exploreAdapter.appendList(page.pins)
                }
                val suffix = if (targetMode == ExploreMode.IDEAS) "ideas" else targetTopic.label
                exploreCountMeta.text = "${exploreAdapter.currentPins().size} · $suffix"
                exploreEmpty.visibility = if (exploreAdapter.currentPins().isEmpty()) View.VISIBLE else View.GONE
                if (exploreAdapter.currentPins().isEmpty()) {
                    exploreEmpty.text = "No pins available right now."
                }
                logStats("explore")
            }.onFailure { err ->
                markReachable(false)
                if (exploreAdapter.currentPins().isEmpty()) {
                    exploreEmpty.visibility = View.VISIBLE
                    exploreEmpty.text = err.message ?: "Could not load explore feed"
                }
            }
        }
    }

    private fun onSearchTextChanged(raw: String) {
        val trimmed = raw.trim()
        searchClearBtn.visibility = if (raw.isEmpty()) View.GONE else View.VISIBLE
        searchDebounceJob?.cancel()
        if (trimmed.isEmpty()) {
            client.cancelSearch()
            searchQuery = ""
            searchBookmark = null
            searchLoading = false
            searchAdapter.setLoadingMore(false)
            searchAdapter.submitList(emptyList())
            updateSearchIdleState()
            return
        }
        searchRecentSection.visibility = View.GONE
        if (searchScope == SearchScope.LIBRARY) {
            runLocalLibrarySearch(trimmed)
            return
        }
        searchDebounceJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            runSearch(trimmed, reset = true)
        }
    }

    private fun clearSearchState() {
        searchDebounceJob?.cancel()
        client.cancelSearch()
        searchQuery = ""
        searchBookmark = null
        searchLoading = false
        searchAdapter.setLoadingMore(false)
        searchInput.setText("")
        searchAdapter.submitList(emptyList())
        updateSearchIdleState()
    }

    private fun updateSearchIdleState() {
        searchStatus.text = if (searchScope == SearchScope.PINTEREST) {
            "Search Pinterest for new pins."
        } else {
            "Filter your ${library.pins.size} saved pins."
        }
        rebuildRecentSearches()
    }

    private fun rebuildRecentSearches() {
        searchRecentChips.removeAllViews()
        val recents = settings.recentSearches
        val shouldShow = recents.isNotEmpty() && searchInput.text.isBlank()
        searchRecentSection.visibility = if (shouldShow) View.VISIBLE else View.GONE
        if (!shouldShow) return

        for (query in recents) {
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = surfaceDrawable(Palette.SURFACE, Radii.CONTROL, Palette.HAIRLINE)
                minimumHeight = dp(34)
                setPadding(dp(10), 0, dp(2), 0)
            }
            val label = TextView(this).apply {
                text = query
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, dp(6), dp(6), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    searchInput.setText(query)
                    searchInput.setSelection(query.length)
                    settings.addRecentSearch(query)
                    runSearch(query, reset = true)
                    hideKeyboard(searchInput)
                }
            }
            val removeBtn = ImageView(this).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(Palette.MUTED)
                contentDescription = "Remove $query"
                background = interactiveDrawable(Color.TRANSPARENT, Radii.INNER)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    settings.removeRecentSearch(query)
                    rebuildRecentSearches()
                }
            }
            chip.addView(label)
            chip.addView(removeBtn)

            val wrap = FrameLayout(this).apply {
                minimumHeight = dp(48)
                addView(
                    chip,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        gravity = Gravity.CENTER_VERTICAL
                    },
                )
            }
            searchRecentChips.addView(
                wrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = dp(8)
                },
            )
        }
    }

    private fun runLocalLibrarySearch(query: String) {
        searchQuery = query
        searchBookmark = null
        searchLoading = false
        searchAdapter.setLoadingMore(false)
        val needle = query.lowercase()
        val folderNames = library.folders.associate { it.id to it.name.lowercase() }
        val matches = library.pins.values
            .filterNot { it.id in hiddenPinIds }
            .filter { pin ->
                pin.title.lowercase().contains(needle) ||
                    (pin.link?.lowercase()?.contains(needle) == true) ||
                    pin.folderIds.any { fid -> folderNames[fid]?.contains(needle) == true }
            }
            .sortedByDescending { it.savedAt }
        searchAdapter.submitList(matches)
        searchStatus.text = "${matches.size} saved pin(s) for \"$query\""
    }

    private fun runSearch(rawQuery: String, reset: Boolean) {
        val q = rawQuery.trim()
        if (q.isEmpty()) return
        searchRecentSection.visibility = View.GONE
        if (searchScope == SearchScope.LIBRARY) {
            runLocalLibrarySearch(q)
            return
        }
        if (searchLoading && !reset) return
        searchLoading = true
        if (reset) {
            client.cancelSearch()
            searchQuery = q
            searchBookmark = null
            searchAdapter.setLoadingMore(false)
            searchStatus.text = "Searching \"$q\"..."
        } else {
            searchAdapter.setLoadingMore(true)
        }
        scope.launch {
            client.search(q, searchBookmark).onSuccess { page ->
                if (searchQuery != q || searchScope != SearchScope.PINTEREST) return@onSuccess
                markReachable(true)
                searchLoading = false
                searchAdapter.setLoadingMore(false)
                searchBookmark = page.bookmark
                if (reset) {
                    searchAdapter.submitList(page.pins)
                } else {
                    searchAdapter.appendList(page.pins)
                }
                searchStatus.text = "${searchAdapter.currentPins().size} results for \"$q\""
                logStats("search")
            }.onFailure { err ->
                if (searchQuery != q || searchScope != SearchScope.PINTEREST) return@onFailure
                searchLoading = false
                searchAdapter.setLoadingMore(false)
                if (err.message?.contains("cancelled", ignoreCase = true) == true) return@onFailure
                searchStatus.text = err.message ?: "Search failed"
            }
        }
    }

    private fun buildUpdatesPanel(): LinearLayout {
        val panel = panelContainer(paddingDp = 0)

        val channelWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val channelLabel = TextView(this).apply {
            text = "Channel"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(8))
        }
        val initialChannelIndex = if (settings.updateChannel == "nightly") 1 else 0
        val (channelSegment, _) = segmentedControl(listOf("Stable", "Nightly"), initialChannelIndex) { index ->
            val next = if (index == 1) "nightly" else "stable"
            if (settings.updateChannel != next) {
                settings.updateChannel = next
                updateBannerDismissed = false
                checkForUpdates(force = true, showToast = false)
            }
        }
        channelWrap.addView(channelLabel)
        channelWrap.addView(
            channelSegment,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        panel.addView(channelWrap)
        panel.addView(hairlineDivider(insetDp = 14))

        panel.addView(
            toggleRow(
                "Auto-check on startup",
                "Check for new releases when Pinit opens",
                settings.autoCheckUpdates,
            ) { enabled ->
                settings.autoCheckUpdates = enabled
            },
        )
        panel.addView(hairlineDivider(insetDp = 14))

        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        updateStatusText = TextView(this).apply {
            text = "Up to date"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        updateNotesText = TextView(this).apply {
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 3
            visibility = View.GONE
            setPadding(0, dp(4), 0, 0)
        }
        updateProgressTrack = FrameLayout(this).apply {
            background = surfaceDrawable(Palette.RAISED, 999)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(4),
            ).apply {
                topMargin = dp(10)
            }
        }
        updateProgressFill = View(this).apply {
            background = surfaceDrawable(Palette.INK, 999)
            layoutParams = FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        updateProgressTrack.addView(updateProgressFill)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        updateCheckBtn = secondaryButton("Check for updates") {
            checkForUpdates(force = true, showToast = true)
        }
        updateInstallBtn = primaryButton("Download & Install") {
            startApkUpdateDownload()
        }.apply {
            visibility = View.GONE
        }
        actionRow.addView(
            updateCheckBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        actionRow.addView(
            updateInstallBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            },
        )

        githubTokenBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (settings.githubToken.isNotBlank()) View.VISIBLE else View.GONE
            setPadding(0, dp(10), 0, 0)
        }
        val tokenLabel = TextView(this).apply {
            text = "GitHub token (optional, private repo)"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        val tokenRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        githubTokenInput = EditText(this).apply {
            hint = "github_pat_..."
            styleField(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(settings.githubToken)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        val saveTokenBtn = secondaryButton("Save") {
            settings.githubToken = githubTokenInput.text.toString()
            hideKeyboard(githubTokenInput)
            checkForUpdates(force = true, showToast = true)
        }
        tokenRow.addView(githubTokenInput)
        tokenRow.addView(saveTokenBtn)
        githubTokenBox.addView(tokenLabel)
        githubTokenBox.addView(tokenRow)

        statusBox.addView(updateStatusText)
        statusBox.addView(updateNotesText)
        statusBox.addView(updateProgressTrack)
        statusBox.addView(actionRow)
        statusBox.addView(githubTokenBox)
        panel.addView(statusBox)
        return panel
    }

    private fun checkForUpdates(force: Boolean, showToast: Boolean) {
        if (updateCheckRunning) return
        if (!client.isStandalone && settings.serverUrl.isBlank()) return
        updateCheckRunning = true
        updateCheckBtn.isEnabled = false
        updateStatusText.text = "Checking for updates..."
        val channel = settings.updateChannel
        scope.launch {
            updater.check(channel, force).onSuccess { status ->
                updateCheckRunning = false
                updateCheckBtn.isEnabled = true
                latestUpdateStatus = status
                renderUpdateState(status)
                if (showToast) {
                    val msg = when {
                        status.error != null -> status.error
                        status.androidUpdateAvailable && status.latest?.hasApk == true ->
                            "Update ${status.latest.version} available"
                        else -> "Pinit is up to date"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                updateCheckRunning = false
                updateCheckBtn.isEnabled = true
                updateStatusText.text = err.message ?: "Update check failed"
                updateNotesText.visibility = View.GONE
                updateInstallBtn.visibility = View.GONE
                if (showToast) {
                    Toast.makeText(this@MainActivity, err.message ?: "Update check failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderUpdateState(status: UpdateStatus) {
        val latest = status.latest
        val installable = status.androidUpdateAvailable && latest != null && latest.hasApk
        if (status.error != null) {
            updateStatusText.text = status.error
            updateNotesText.visibility = View.GONE
            val maybePrivate = client.isStandalone && (
                status.error.contains("404", ignoreCase = true) ||
                    status.error.contains("401", ignoreCase = true) ||
                    status.error.contains("403", ignoreCase = true) ||
                    status.error.contains("private", ignoreCase = true)
                )
            if (maybePrivate) {
                githubTokenBox.visibility = View.VISIBLE
            }
        } else if (installable && latest != null) {
            val sizeLabel = if (latest.apkSize > 0L) " · ${formatBytes(latest.apkSize)}" else ""
            updateStatusText.text = "Update available: ${latest.version}$sizeLabel"
            if (latest.notes.isNotBlank()) {
                updateNotesText.visibility = View.VISIBLE
                updateNotesText.text = latest.notes
            } else {
                updateNotesText.visibility = View.GONE
            }
        } else {
            val label = latest?.version?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            updateStatusText.text = "Up to date$label"
            updateNotesText.visibility = View.GONE
        }

        updateInstallBtn.visibility = if (installable) View.VISIBLE else View.GONE
        val showBanner = installable && !updateBannerDismissed
        updateBanner.visibility = if (showBanner) View.VISIBLE else View.GONE
        if (showBanner && latest != null) {
            updateBannerText.text = "Update ${latest.version} available"
        }
        applyEdgeInsets()
    }

    private fun startApkUpdateDownload() {
        if (updateDownloadRunning) return
        val status = latestUpdateStatus
        val channel = status?.channel ?: settings.updateChannel
        updateDownloadRunning = true
        updateCheckBtn.isEnabled = false
        updateInstallBtn.isEnabled = false
        updateBannerInstallBtn.isEnabled = false
        updateProgressTrack.visibility = View.VISIBLE
        setDownloadProgress(0L, status?.latest?.apkSize ?: 0L)
        updateStatusText.text = "Downloading update..."
        updateBannerText.text = "Downloading update..."

        scope.launch {
            updater.download(channel) { downloaded, total ->
                val resolvedTotal = if (total > 0L) total else (status?.latest?.apkSize ?: 0L)
                runOnUiThread {
                    setDownloadProgress(downloaded, resolvedTotal)
                }
            }.onSuccess { apkFile ->
                updateDownloadRunning = false
                updateCheckBtn.isEnabled = true
                updateInstallBtn.isEnabled = true
                updateBannerInstallBtn.isEnabled = true
                updateProgressTrack.visibility = View.GONE
                updateStatusText.text = "Download complete"
                promptOrLaunchApkInstall(apkFile)
            }.onFailure { err ->
                updateDownloadRunning = false
                updateCheckBtn.isEnabled = true
                updateInstallBtn.isEnabled = true
                updateBannerInstallBtn.isEnabled = true
                updateProgressTrack.visibility = View.GONE
                val msg = err.message ?: "Download failed"
                updateStatusText.text = msg
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                latestUpdateStatus?.let { renderUpdateState(it) }
            }
        }
    }

    private fun setDownloadProgress(downloaded: Long, total: Long) {
        val fraction = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.15f
        val percent = (fraction * 100f).toInt()
        val label = if (total > 0L) "Downloading... $percent%" else "Downloading ${formatBytes(downloaded)}..."
        updateStatusText.text = label
        updateBannerText.text = label
        updateProgressTrack.post {
            val trackWidth = updateProgressTrack.width
            if (trackWidth > 0) {
                val lp = updateProgressFill.layoutParams
                lp.width = (trackWidth * fraction).toInt().coerceAtLeast(dp(6))
                updateProgressFill.layoutParams = lp
            }
        }
    }

    private fun promptOrLaunchApkInstall(apkFile: File) {
        if (!updater.canInstallPackages()) {
            pendingInstallApk = apkFile
            showConfirmDialog(
                title = "Allow app installs",
                message = "Enable \"Install unknown apps\" for Pinit to install this update.",
                confirmLabel = "Open Settings",
            ) {
                updater.openInstallPermissionSettings()
            }
            return
        }
        launchApkInstall(apkFile)
    }

    private fun launchApkInstall(apkFile: File) {
        updater.launchInstaller(apkFile).onFailure { err ->
            Toast.makeText(this, err.message ?: "Could not open installer", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateStatsView() {
        val snap = stats.snapshot()
        metricHitRate.text = "${snap.hitRatePercent}%"
        metricTransfer.text = formatBytes(snap.networkBytes)
        metricSaved304.text = "${snap.notModifiedCount}"
        metricDiskCache.text = formatBytes(images.diskBytes())
        settingsServerMeta.text = if (client.isStandalone) {
            "On this phone"
        } else {
            hostOf(client.baseUrl()).ifBlank { "Not connected" }
        }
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
