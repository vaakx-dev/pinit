package app.pinit.mobile.settings

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import app.pinit.mobile.BuildConfig
import app.pinit.mobile.R
import app.pinit.mobile.net.formatBytes
import app.pinit.mobile.ui.MODAL_EASE
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.TRANSITION_MS
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.headerIconButton
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.panelContainer
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.sectionHeader
import app.pinit.mobile.ui.segmentedControl
import app.pinit.mobile.ui.showConfirmDialog
import app.pinit.mobile.ui.styleField
import app.pinit.mobile.ui.surfaceDrawable
import app.pinit.mobile.ui.toggleRow
import app.pinit.mobile.update.UpdateStatus

enum class SettingsSection(val title: String) {
    STORAGE_SYNC("Storage & Sync"),
    APPEARANCE_MEDIA("Appearance & Media"),
    STORAGE_DATA("Storage & Data"),
    PERMISSIONS("Permissions"),
    FEEDBACK("Feedback & Diagnostics"),
    ABOUT_UPDATES("About & Updates"),
}

data class SettingsSnapshot(
    val isStandalone: Boolean,
    val serverReachable: Boolean,
    val dataSaver: Boolean,
    val showTitles: Boolean,
    val shakeToReport: Boolean,
    val cacheBytes: Long,
    val savedPinCount: Int,
    val folderCount: Int,
    val canInstallUpdates: Boolean,
    val updateChannel: String,
    val autoCheckUpdates: Boolean,
    val updateStatus: UpdateStatus?,
    val updateChecking: Boolean,
    val updateDownloading: Boolean,
    val updateDownloadedBytes: Long,
    val updateTotalBytes: Long,
    val hasDownloadedApk: Boolean,
    val showGithubTokenField: Boolean,
    val statusLine: String,
)

interface SettingsCallbacks {
    fun onStorageModeChanged(useRemote: Boolean)
    fun onSaveRemoteUrls(primary: String, secondary: String)
    fun onSyncPinterest()
    fun onDataSaverChanged(enabled: Boolean)
    fun onShowTitlesChanged(enabled: Boolean)
    fun onClearCache()
    fun onExportBackup()
    fun onImportBackup()
    fun onResetToDefaults()
    fun onOpenInstallPermission()
    fun onOpenAppPermissions()
    fun onShakeToReportChanged(enabled: Boolean)
    fun onReportProblem()
    fun onCopyDiagnostics()
    fun onExportDiagnostics()
    fun onUpdateChannelChanged(channel: String)
    fun onAutoCheckUpdatesChanged(enabled: Boolean)
    fun onUpdateAction()
    fun onSaveGithubToken(token: String)
}

class SettingsPanel(
    private val context: Context,
    private val settings: SettingsStore,
    private val callbacks: SettingsCallbacks,
) {
    val root: FrameLayout = FrameLayout(context).apply {
        setBackgroundColor(Palette.CANVAS)
    }

    private var activeSection: SettingsSection? = null
    private var topInsetPx: Int = 0
    private var lastSnapshot: SettingsSnapshot? = null
    private var releaseNotesExpanded = false

    private val indexContainer: LinearLayout
    private val indexHeader: LinearLayout
    private val indexScroll: ScrollView

    private val subpageContainer: LinearLayout
    private val subpageHeader: LinearLayout
    private val subpageTitleView: TextView
    private val subpageScroll: ScrollView
    private val subpageBody: LinearLayout

    private lateinit var storageSyncSummary: TextView
    private lateinit var appearanceSummary: TextView
    private lateinit var storageDataSummary: TextView
    private lateinit var permissionsSummary: TextView
    private lateinit var feedbackSummary: TextView
    private lateinit var aboutSummary: TextView

    private var remoteFieldsContainer: LinearLayout? = null
    private var standaloneStatusView: TextView? = null
    private var remoteStatusView: TextView? = null
    private var primaryUrlInput: EditText? = null
    private var secondaryUrlInput: EditText? = null

    private var cacheReadoutView: TextView? = null
    private var installPermValueView: TextView? = null

    private var updateStatusView: TextView? = null
    private var updateProgressBar: ProgressBar? = null
    private var updateActionBtn: TextView? = null
    private var updateNotesToggle: TextView? = null
    private var updateNotesScroll: ScrollView? = null
    private var updateNotesText: TextView? = null
    private var githubTokenContainer: LinearLayout? = null
    private var githubTokenInput: EditText? = null

    val isInSubpage: Boolean
        get() = activeSection != null

    init {
        indexHeader = buildIndexHeader()
        indexScroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(buildIndexContent())
        }
        indexContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
            addView(indexHeader)
            addView(context.hairlineDivider())
            addView(
                indexScroll,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
        }

        val (subHeader, titleView) = buildSubpageHeader()
        subpageHeader = subHeader
        subpageTitleView = titleView
        subpageBody = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(6), context.dp(16), context.dp(36))
        }
        subpageScroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(subpageBody)
        }
        subpageContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.CANVAS)
            visibility = View.GONE
            addView(subpageHeader)
            addView(context.hairlineDivider())
            addView(
                subpageScroll,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
        }

        root.addView(
            indexContainer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        root.addView(
            subpageContainer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
    }

    fun applyTopInset(insetPx: Int) {
        topInsetPx = insetPx
        indexHeader.setPadding(context.dp(16), context.dp(10) + insetPx, context.dp(16), context.dp(10))
        subpageHeader.setPadding(context.dp(8), context.dp(6) + insetPx, context.dp(16), context.dp(6))
    }

    fun scrollToTop() {
        if (isInSubpage) {
            subpageScroll.smoothScrollTo(0, 0)
        } else {
            indexScroll.smoothScrollTo(0, 0)
        }
    }

    fun navigateBack(): Boolean {
        if (activeSection == null) return false
        activeSection = null
        val slidePx = (root.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels) * 0.25f

        indexContainer.visibility = View.VISIBLE
        indexContainer.alpha = 0f
        indexContainer.translationX = -slidePx
        indexContainer.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .start()

        subpageContainer.animate()
            .alpha(0f)
            .translationX(slidePx)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .withEndAction {
                subpageContainer.visibility = View.GONE
                subpageContainer.translationX = 0f
                subpageContainer.alpha = 1f
                clearSubpageRefs()
            }
            .start()
        return true
    }

    fun openSection(section: SettingsSection) {
        activeSection = section
        subpageTitleView.text = section.title
        populateSubpage(section)
        lastSnapshot?.let { bindSubpageState(it) }
        subpageScroll.scrollTo(0, 0)

        val slidePx = (root.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels) * 0.25f
        subpageContainer.visibility = View.VISIBLE
        subpageContainer.alpha = 0f
        subpageContainer.translationX = slidePx
        subpageContainer.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .start()

        indexContainer.animate()
            .alpha(0f)
            .translationX(-slidePx)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .withEndAction {
                if (activeSection != null) {
                    indexContainer.visibility = View.GONE
                }
                indexContainer.translationX = 0f
                indexContainer.alpha = 1f
            }
            .start()
    }

    fun update(snapshot: SettingsSnapshot) {
        lastSnapshot = snapshot

        storageSyncSummary.text = when {
            snapshot.isStandalone -> "On this phone"
            snapshot.serverReachable -> "Remote server · Connected"
            else -> "Remote server · Reconnecting"
        }
        val saverText = if (snapshot.dataSaver) "Data saver on" else "Data saver off"
        val titlesText = if (snapshot.showTitles) "Titles on" else "Titles off"
        appearanceSummary.text = "$saverText · $titlesText"

        val pinLabel = if (snapshot.savedPinCount == 1) "1 saved pin" else "${snapshot.savedPinCount} saved pins"
        storageDataSummary.text = "${formatBytes(snapshot.cacheBytes)} cached · $pinLabel"

        permissionsSummary.text = if (snapshot.canInstallUpdates) "All granted" else "1 needs attention"
        feedbackSummary.text = if (snapshot.shakeToReport) "Shake to report on" else "Shake to report off"

        val channelLabel = if (snapshot.updateChannel == "nightly") "Nightly" else "Stable"
        aboutSummary.text = when {
            snapshot.updateStatus?.androidUpdateAvailable == true -> "Update available"
            else -> "v${BuildConfig.VERSION_NAME} · $channelLabel"
        }

        if (activeSection != null) {
            bindSubpageState(snapshot)
        }
    }

    private fun buildIndexHeader(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Palette.PAGE)
        setPadding(context.dp(16), context.dp(10) + topInsetPx, context.dp(16), context.dp(10))
        addView(
            TextView(context).apply {
                text = "Settings"
                includeFontPadding = false
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = -0.02f
            },
        )
    }

    private fun buildSubpageHeader(): Pair<LinearLayout, TextView> {
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(context.dp(8), context.dp(6) + topInsetPx, context.dp(16), context.dp(6))
        }
        val backBtn = context.headerIconButton(R.drawable.ic_back, "Back", Palette.TEXT) {
            navigateBack()
        }
        val titleView = TextView(context).apply {
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.01f
            setPadding(context.dp(4), 0, 0, 0)
        }
        bar.addView(backBtn)
        bar.addView(titleView)
        return bar to titleView
    }

    private fun buildIndexContent(): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(4), context.dp(16), context.dp(32))
        }

        container.addView(context.sectionHeader("General").first)
        val generalCard = context.panelContainer(paddingDp = 0)
        val (storageRow, storageSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_cloud,
            title = "Storage & Sync",
            initialSummary = "On this phone",
        ) { openSection(SettingsSection.STORAGE_SYNC) }
        storageSyncSummary = storageSummary
        val (appearRow, appearSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_sliders,
            title = "Appearance & Media",
            initialSummary = "Data saver on · Titles on",
        ) { openSection(SettingsSection.APPEARANCE_MEDIA) }
        appearanceSummary = appearSummary
        generalCard.addView(storageRow)
        generalCard.addView(context.hairlineDivider(insetDp = 14))
        generalCard.addView(appearRow)
        container.addView(generalCard)

        container.addView(context.sectionHeader("Data & Privacy").first)
        val dataCard = context.panelContainer(paddingDp = 0)
        val (dataRow, dataSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_database,
            title = "Storage & Data",
            initialSummary = "0 B cached · 0 saved pins",
        ) { openSection(SettingsSection.STORAGE_DATA) }
        storageDataSummary = dataSummary
        val (permRow, permSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_shield,
            title = "Permissions",
            initialSummary = "All granted",
        ) { openSection(SettingsSection.PERMISSIONS) }
        permissionsSummary = permSummary
        dataCard.addView(dataRow)
        dataCard.addView(context.hairlineDivider(insetDp = 14))
        dataCard.addView(permRow)
        container.addView(dataCard)

        container.addView(context.sectionHeader("More").first)
        val moreCard = context.panelContainer(paddingDp = 0)
        val (feedbackRow, fbSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_bug,
            title = "Feedback & Diagnostics",
            initialSummary = "Shake to report on",
        ) { openSection(SettingsSection.FEEDBACK) }
        feedbackSummary = fbSummary
        val (aboutRow, abSummary) = buildCategoryRow(
            iconRes = R.drawable.ic_info,
            title = "About & Updates",
            initialSummary = "v${BuildConfig.VERSION_NAME} · Stable",
        ) { openSection(SettingsSection.ABOUT_UPDATES) }
        aboutSummary = abSummary
        moreCard.addView(feedbackRow)
        moreCard.addView(context.hairlineDivider(insetDp = 14))
        moreCard.addView(aboutRow)
        container.addView(moreCard)

        return container
    }

    private fun buildCategoryRow(
        @DrawableRes iconRes: Int,
        title: String,
        initialSummary: String,
        onClick: () -> Unit,
    ): Pair<LinearLayout, TextView> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.interactiveDrawable(Color.TRANSPARENT, 0)
            setPadding(context.dp(14), context.dp(11), context.dp(12), context.dp(11))
            minimumHeight = context.dp(52)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(Palette.MUTED)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(context.dp(17), context.dp(17)).apply {
                marginEnd = context.dp(12)
            }
        }
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            }
        }
        val titleView = TextView(context).apply {
            text = title
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val summaryView = TextView(context).apply {
            text = initialSummary
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            fontFeatureSettings = "tnum"
            setPadding(0, context.dp(2), 0, 0)
        }
        labels.addView(titleView)
        labels.addView(summaryView)

        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(Palette.MUTED)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(context.dp(16), context.dp(16))
        }

        row.addView(icon)
        row.addView(labels)
        row.addView(chevron)
        return row to summaryView
    }

    private fun clearSubpageRefs() {
        remoteFieldsContainer = null
        standaloneStatusView = null
        remoteStatusView = null
        primaryUrlInput = null
        secondaryUrlInput = null
        cacheReadoutView = null
        installPermValueView = null
        updateStatusView = null
        updateProgressBar = null
        updateActionBtn = null
        updateNotesToggle = null
        updateNotesScroll = null
        updateNotesText = null
        githubTokenContainer = null
        githubTokenInput = null
    }

    private fun populateSubpage(section: SettingsSection) {
        clearSubpageRefs()
        subpageBody.removeAllViews()
        when (section) {
            SettingsSection.STORAGE_SYNC -> buildStorageSyncSubpage()
            SettingsSection.APPEARANCE_MEDIA -> buildAppearanceSubpage()
            SettingsSection.STORAGE_DATA -> buildStorageDataSubpage()
            SettingsSection.PERMISSIONS -> buildPermissionsSubpage()
            SettingsSection.FEEDBACK -> buildFeedbackSubpage()
            SettingsSection.ABOUT_UPDATES -> buildAboutSubpage()
        }
    }

    private fun buildStorageSyncSubpage() {
        subpageBody.addView(context.sectionHeader("Library Mode").first)
        val card = context.panelContainer(paddingDp = 14)

        val (modeSegment, _) = context.segmentedControl(
            labels = listOf("On this phone", "Remote server"),
            initialIndex = if (settings.useRemoteServer) 1 else 0,
        ) { index ->
            callbacks.onStorageModeChanged(index == 1)
        }
        card.addView(
            modeSegment,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val standaloneText = TextView(context).apply {
            text = "On-device library · Pins and folders stay saved on this phone."
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, context.dp(8), 0, 0)
        }
        standaloneStatusView = standaloneText
        card.addView(standaloneText)

        val remoteBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        val primaryLabel = buildFieldLabel("Primary server URL")
        val primaryInput = EditText(context).apply {
            hint = "http://192.168.1.50:4321"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(settings.serverUrl)
            context.styleField(this)
        }
        primaryUrlInput = primaryInput

        val secondaryLabel = buildFieldLabel("Fallback server URL (optional)")
        val secondaryInput = EditText(context).apply {
            hint = "http://my-pc.tailnet:4321"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(settings.secondaryServerUrl)
            context.styleField(this)
        }
        secondaryUrlInput = secondaryInput

        val statusText = TextView(context).apply {
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, context.dp(6), 0, context.dp(6))
        }
        remoteStatusView = statusText

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, context.dp(4), 0, 0)
        }
        val connectBtn = context.primaryButton("Save & Connect") {
            callbacks.onSaveRemoteUrls(
                primaryInput.text.toString().trim(),
                secondaryInput.text.toString().trim(),
            )
        }
        val syncBtn = context.secondaryButton("Sync Pinterest") {
            callbacks.onSyncPinterest()
        }
        actionsRow.addView(
            connectBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            },
        )
        actionsRow.addView(
            syncBtn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )

        remoteBox.addView(primaryLabel)
        remoteBox.addView(primaryInput)
        remoteBox.addView(secondaryLabel)
        remoteBox.addView(secondaryInput)
        remoteBox.addView(statusText)
        remoteBox.addView(actionsRow)
        remoteFieldsContainer = remoteBox
        card.addView(remoteBox)

        subpageBody.addView(card)
    }

    private fun buildAppearanceSubpage() {
        subpageBody.addView(context.sectionHeader("Display & Media").first)
        val card = context.panelContainer(paddingDp = 0)
        card.addView(
            context.toggleRow(
                title = "Data saver",
                subtitle = "Load smaller thumbnails in grids and full quality on tap",
                initial = settings.dataSaver,
                onToggle = callbacks::onDataSaverChanged,
            ),
        )
        card.addView(context.hairlineDivider(insetDp = 14))
        card.addView(
            context.toggleRow(
                title = "Show pin titles",
                subtitle = "Show captions beneath images in grids",
                initial = settings.showTitles,
                onToggle = callbacks::onShowTitlesChanged,
            ),
        )
        subpageBody.addView(card)

        val snap = lastSnapshot
        subpageBody.addView(context.sectionHeader("Library").first)
        val statsCard = context.panelContainer(paddingDp = 0)
        statsCard.addView(
            buildValueRow(
                title = "Saved pins",
                value = (snap?.savedPinCount ?: 0).toString(),
            ).first,
        )
        statsCard.addView(context.hairlineDivider(insetDp = 14))
        statsCard.addView(
            buildValueRow(
                title = "Folders",
                value = (snap?.folderCount ?: 0).toString(),
            ).first,
        )
        subpageBody.addView(statsCard)
    }

    private fun buildStorageDataSubpage() {
        subpageBody.addView(context.sectionHeader("Cache").first)
        val cacheCard = context.panelContainer(paddingDp = 0)
        val (cacheRow, cacheVal) = buildValueRow(
            title = "Cached images & network data",
            value = formatBytes(lastSnapshot?.cacheBytes ?: 0L),
        )
        cacheReadoutView = cacheVal
        cacheCard.addView(cacheRow)
        cacheCard.addView(context.hairlineDivider(insetDp = 14))
        cacheCard.addView(
            buildActionRow(
                title = "Clear cache",
                subtitle = "Remove temporary downloaded images. Your saved pins stay untouched.",
            ) {
                context.showConfirmDialog(
                    title = "Clear cache?",
                    message = "Temporary thumbnails and cached responses will be removed. Saved pins and folders are not affected.",
                    confirmLabel = "Clear cache",
                ) {
                    callbacks.onClearCache()
                }
            },
        )
        subpageBody.addView(cacheCard)

        subpageBody.addView(context.sectionHeader("Backup").first)
        val backupCard = context.panelContainer(paddingDp = 0)
        backupCard.addView(
            buildActionRow(
                title = "Export backup",
                subtitle = "Save your folders, pins, and preferences to a backup file",
            ) {
                callbacks.onExportBackup()
            },
        )
        backupCard.addView(context.hairlineDivider(insetDp = 14))
        backupCard.addView(
            buildActionRow(
                title = "Import backup",
                subtitle = "Restore folders and pins from a Pinit backup file",
            ) {
                callbacks.onImportBackup()
            },
        )
        subpageBody.addView(backupCard)

        subpageBody.addView(context.sectionHeader("Reset").first)
        val resetCard = context.panelContainer(paddingDp = 0)
        resetCard.addView(
            buildActionRow(
                title = "Reset to defaults",
                subtitle = "Restore default display, update, and reporting preferences",
            ) {
                context.showConfirmDialog(
                    title = "Reset preferences?",
                    message = "Display, update, and reporting preferences will return to defaults. Your saved pins and folders will stay intact.",
                    confirmLabel = "Reset",
                ) {
                    callbacks.onResetToDefaults()
                }
            },
        )
        subpageBody.addView(resetCard)
    }

    private fun buildPermissionsSubpage() {
        subpageBody.addView(context.sectionHeader("System Permissions").first)
        val card = context.panelContainer(paddingDp = 0)
        val (installRow, installVal) = buildValueRow(
            title = "Install app updates",
            subtitle = "Required to install downloaded Pinit updates",
            value = if (lastSnapshot?.canInstallUpdates == true) "Allowed" else "Not allowed",
            onClick = { callbacks.onOpenInstallPermission() },
        )
        installPermValueView = installVal
        card.addView(installRow)
        card.addView(context.hairlineDivider(insetDp = 14))
        val mediaSummary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Allowed" else "Manage in system settings"
        val (mediaRow, _) = buildValueRow(
            title = "Photos & media",
            subtitle = "Used when picking photos to upload or saving images to your gallery",
            value = mediaSummary,
            onClick = { callbacks.onOpenAppPermissions() },
        )
        card.addView(mediaRow)
        subpageBody.addView(card)
    }

    private fun buildFeedbackSubpage() {
        subpageBody.addView(context.sectionHeader("Problem Reporting").first)
        val reportCard = context.panelContainer(paddingDp = 0)
        reportCard.addView(
            context.toggleRow(
                title = "Shake to report",
                subtitle = "Shake your phone to capture and mark up a screenshot",
                initial = settings.shakeToReport,
                onToggle = callbacks::onShakeToReportChanged,
            ),
        )
        reportCard.addView(context.hairlineDivider(insetDp = 14))
        reportCard.addView(
            buildActionRow(
                title = "Report a problem",
                subtitle = "Capture the current screen, mark up details, and share a report",
            ) {
                callbacks.onReportProblem()
            },
        )
        subpageBody.addView(reportCard)

        subpageBody.addView(context.sectionHeader("Diagnostics").first)
        val diagCard = context.panelContainer(paddingDp = 0)
        diagCard.addView(
            buildActionRow(
                title = "Copy diagnostics",
                subtitle = "Copy app version, device info, and recent logs to clipboard",
            ) {
                callbacks.onCopyDiagnostics()
            },
        )
        diagCard.addView(context.hairlineDivider(insetDp = 14))
        diagCard.addView(
            buildActionRow(
                title = "Export diagnostics",
                subtitle = "Share a diagnostic summary file with private details removed",
            ) {
                callbacks.onExportDiagnostics()
            },
        )
        subpageBody.addView(diagCard)
    }

    private fun buildAboutSubpage() {
        val card = context.panelContainer(paddingDp = 0)
        card.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = context.dp(10)
        }

        val heroRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
        }
        val logoView = ImageView(context).apply {
            setImageResource(R.drawable.ic_pinit_logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, context.dpF(Radii.CARD.toFloat()))
                }
            }
            layoutParams = LinearLayout.LayoutParams(context.dp(48), context.dp(48)).apply {
                marginEnd = context.dp(14)
            }
        }
        val heroLabels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val appTitle = TextView(context).apply {
            text = "Pinit"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = -0.02f
        }
        val channelLabel = if (settings.updateChannel == "nightly") "Nightly" else "Stable"
        val versionSubtitle = TextView(context).apply {
            text = "Version ${BuildConfig.VERSION_NAME} · $channelLabel"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            fontFeatureSettings = "tnum"
            setPadding(0, context.dp(3), 0, 0)
        }
        heroLabels.addView(appTitle)
        heroLabels.addView(versionSubtitle)
        heroRow.addView(logoView)
        heroRow.addView(heroLabels)

        card.addView(heroRow)
        card.addView(context.hairlineDivider(insetDp = 14))

        val updaterSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
        }
        val channelCaption = buildFieldLabel("Update channel").apply {
            setPadding(0, 0, 0, context.dp(4))
        }
        val (channelSegment, _) = context.segmentedControl(
            labels = listOf("Stable", "Nightly"),
            initialIndex = if (settings.updateChannel == "nightly") 1 else 0,
        ) { idx ->
            val next = if (idx == 1) "nightly" else "stable"
            versionSubtitle.text = "Version ${BuildConfig.VERSION_NAME} · ${if (next == "nightly") "Nightly" else "Stable"}"
            callbacks.onUpdateChannelChanged(next)
        }
        updaterSection.addView(channelCaption)
        updaterSection.addView(
            channelSegment,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val statusText = TextView(context).apply {
            text = "Up to date"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            fontFeatureSettings = "tnum"
            setPadding(0, context.dp(8), 0, context.dp(6))
        }
        updateStatusView = statusText
        updaterSection.addView(statusText)

        val notesToggle = TextView(context).apply {
            text = "Show release notes"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, context.dp(4), 0, context.dp(6))
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setOnClickListener {
                releaseNotesExpanded = !releaseNotesExpanded
                updateNotesScroll?.visibility = if (releaseNotesExpanded) View.VISIBLE else View.GONE
                text = if (releaseNotesExpanded) "Hide release notes" else "Show release notes"
            }
        }
        updateNotesToggle = notesToggle
        updaterSection.addView(notesToggle)

        val notesText = TextView(context).apply {
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(context.dpF(2f), 1f)
            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
        }
        updateNotesText = notesText
        val notesScroll = ScrollView(context).apply {
            background = context.surfaceDrawable(Palette.CANVAS, Radii.CONTROL, Palette.HAIRLINE)
            visibility = View.GONE
            addView(notesText)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(160),
            ).apply {
                bottomMargin = context.dp(8)
            }
        }
        updateNotesScroll = notesScroll
        updaterSection.addView(notesScroll)

        val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            progressDrawable = context.surfaceDrawable(Palette.RAISED, 999)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dp(4),
            ).apply {
                bottomMargin = context.dp(10)
            }
        }
        updateProgressBar = progressBar
        updaterSection.addView(progressBar)

        val actionBtn = context.secondaryButton("Check for updates") {
            callbacks.onUpdateAction()
        }
        updateActionBtn = actionBtn
        updaterSection.addView(
            actionBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val tokenContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, context.dp(10), 0, 0)
        }
        val tokenLabel = buildFieldLabel("GitHub access token (optional)")
        val tokenInput = EditText(context).apply {
            hint = "ghp_... or github_pat_..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(settings.githubToken)
            context.styleField(this)
        }
        githubTokenInput = tokenInput
        val saveTokenBtn = context.secondaryButton("Save token & retry") {
            callbacks.onSaveGithubToken(tokenInput.text.toString().trim())
        }
        tokenContainer.addView(tokenLabel)
        tokenContainer.addView(tokenInput)
        tokenContainer.addView(
            saveTokenBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(6)
            },
        )
        githubTokenContainer = tokenContainer
        updaterSection.addView(tokenContainer)

        card.addView(updaterSection)
        card.addView(context.hairlineDivider(insetDp = 14))
        card.addView(
            context.toggleRow(
                title = "Check automatically",
                subtitle = "Check for new releases when opening Pinit",
                initial = settings.autoCheckUpdates,
                onToggle = callbacks::onAutoCheckUpdatesChanged,
            ),
        )

        subpageBody.addView(card)
    }

    private fun bindSubpageState(snapshot: SettingsSnapshot) {
        when (activeSection) {
            SettingsSection.STORAGE_SYNC -> {
                standaloneStatusView?.visibility = if (snapshot.isStandalone) View.VISIBLE else View.GONE
                remoteFieldsContainer?.visibility = if (snapshot.isStandalone) View.GONE else View.VISIBLE
                remoteStatusView?.text = snapshot.statusLine
            }
            SettingsSection.STORAGE_DATA -> {
                cacheReadoutView?.text = formatBytes(snapshot.cacheBytes)
            }
            SettingsSection.PERMISSIONS -> {
                installPermValueView?.text = if (snapshot.canInstallUpdates) "Allowed" else "Not allowed"
            }
            SettingsSection.ABOUT_UPDATES -> {
                bindUpdaterState(snapshot)
            }
            else -> Unit
        }
    }

    private fun bindUpdaterState(snapshot: SettingsSnapshot) {
        val statusText = updateStatusView ?: return
        val progressBar = updateProgressBar ?: return
        val actionBtn = updateActionBtn ?: return
        val notesToggle = updateNotesToggle ?: return
        val notesScroll = updateNotesScroll ?: return
        val notesText = updateNotesText ?: return

        val latest = snapshot.updateStatus?.latest
        val notes = latest?.notes.orEmpty()
        if (notes.isNotBlank()) {
            notesToggle.visibility = View.VISIBLE
            notesText.text = notes
            notesScroll.visibility = if (releaseNotesExpanded) View.VISIBLE else View.GONE
        } else {
            notesToggle.visibility = View.GONE
            notesScroll.visibility = View.GONE
        }

        githubTokenContainer?.visibility = if (snapshot.showGithubTokenField) View.VISIBLE else View.GONE

        when {
            snapshot.updateDownloading -> {
                val pct = if (snapshot.updateTotalBytes > 0L) {
                    ((snapshot.updateDownloadedBytes * 100L) / snapshot.updateTotalBytes).toInt().coerceIn(0, 100)
                } else {
                    0
                }
                progressBar.visibility = View.VISIBLE
                progressBar.isIndeterminate = snapshot.updateTotalBytes <= 0L
                progressBar.progress = pct
                statusText.text = if (snapshot.updateTotalBytes > 0L) {
                    "Downloading update… ${formatBytes(snapshot.updateDownloadedBytes)} / ${formatBytes(snapshot.updateTotalBytes)}"
                } else {
                    "Downloading update…"
                }
                actionBtn.text = "Downloading…"
                actionBtn.isEnabled = false
            }
            snapshot.hasDownloadedApk -> {
                progressBar.visibility = View.GONE
                statusText.text = "Update ready to install"
                actionBtn.text = "Install update"
                actionBtn.isEnabled = true
            }
            snapshot.updateChecking -> {
                progressBar.visibility = View.GONE
                statusText.text = "Checking for updates…"
                actionBtn.text = "Checking…"
                actionBtn.isEnabled = false
            }
            snapshot.updateStatus?.error != null -> {
                progressBar.visibility = View.GONE
                statusText.text = snapshot.updateStatus.error
                actionBtn.text = "Check again"
                actionBtn.isEnabled = true
            }
            snapshot.updateStatus?.androidUpdateAvailable == true && latest != null -> {
                progressBar.visibility = View.GONE
                val sizePart = if (latest.apkSize > 0L) " · ${formatBytes(latest.apkSize)}" else ""
                statusText.text = "Version ${latest.version} available$sizePart"
                actionBtn.text = "Download & install"
                actionBtn.isEnabled = true
            }
            snapshot.updateStatus != null -> {
                progressBar.visibility = View.GONE
                statusText.text = "You're on the latest version"
                actionBtn.text = "Check for updates"
                actionBtn.isEnabled = true
            }
            else -> {
                progressBar.visibility = View.GONE
                statusText.text = "Up to date"
                actionBtn.text = "Check for updates"
                actionBtn.isEnabled = true
            }
        }
    }

    private fun buildFieldLabel(label: String): TextView = TextView(context).apply {
        text = label
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(0, context.dp(6), 0, context.dp(2))
    }

    private fun buildActionRow(
        title: String,
        subtitle: String,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = context.interactiveDrawable(Color.TRANSPARENT, 0)
        setPadding(context.dp(14), context.dp(11), context.dp(12), context.dp(11))
        minimumHeight = context.dp(50)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }

        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            }
        }
        labels.addView(
            TextView(context).apply {
                text = title
                includeFontPadding = false
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            },
        )
        labels.addView(
            TextView(context).apply {
                text = subtitle
                includeFontPadding = false
                setTextColor(Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, context.dp(2), 0, 0)
            },
        )
        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(Palette.MUTED)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(context.dp(16), context.dp(16))
        }
        addView(labels)
        addView(chevron)
    }

    private fun buildValueRow(
        title: String,
        subtitle: String = "",
        value: String,
        onClick: (() -> Unit)? = null,
    ): Pair<LinearLayout, TextView> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = if (onClick != null) context.interactiveDrawable(Color.TRANSPARENT, 0) else null
            setPadding(context.dp(14), context.dp(11), context.dp(14), context.dp(11))
            minimumHeight = context.dp(48)
            isClickable = onClick != null
            isFocusable = onClick != null
            if (onClick != null) setOnClickListener { onClick() }
        }
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(12)
            }
        }
        labels.addView(
            TextView(context).apply {
                text = title
                includeFontPadding = false
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            },
        )
        if (subtitle.isNotBlank()) {
            labels.addView(
                TextView(context).apply {
                    text = subtitle
                    includeFontPadding = false
                    setTextColor(Palette.MUTED)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(0, context.dp(2), 0, 0)
                },
            )
        }
        val valueView = TextView(context).apply {
            text = value
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            fontFeatureSettings = "tnum"
        }
        row.addView(labels)
        row.addView(valueView)
        return row to valueView
    }
}
