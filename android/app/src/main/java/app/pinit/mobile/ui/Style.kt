package app.pinit.mobile.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.pinit.mobile.R
import app.pinit.mobile.pin.Folder

object Palette {
    const val PAGE = 0xFF141414.toInt()
    const val CANVAS = 0xFF1A1A1A.toInt()
    const val SURFACE = 0xFF1F1F1F.toInt()
    const val RAISED = 0xFF2A2A2A.toInt()
    const val RAISED_HOVER = 0xFF363636.toInt()
    const val SELECTED = 0xFF4A4A4A.toInt()

    const val TEXT = 0xFFF2F2F2.toInt()
    const val INK = 0xFFF2F2F2.toInt()
    const val MUTED = 0xFF969696.toInt()
    const val ON_INK = 0xFF141414.toInt()

    const val BORDER = 0xFF343434.toInt()
    const val HAIRLINE = 0xFF303030.toInt()
    const val INDICATOR = 0x8CF2F2F2.toInt()

    const val SWITCH_OFF = 0xFF5A5A5A.toInt()
    const val SWITCH_THUMB_OFF = 0xFFFFFFFF.toInt()

    const val MONO_RIPPLE = 0x1AF2F2F2
    const val INK_RIPPLE = 0x28141414
}

object Radii {
    const val INNER = 4
    const val CONTROL = 6
    const val CARD = 8
}

const val TRANSITION_MS = 150L
val MODAL_EASE: Interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

fun Window.applyEdgeToEdge() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    @Suppress("DEPRECATION")
    clearFlags(
        WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
    )
    @Suppress("DEPRECATION")
    statusBarColor = Color.TRANSPARENT
    @Suppress("DEPRECATION")
    navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        attributes = attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isStatusBarContrastEnforced = false
        isNavigationBarContrastEnforced = false
    }
    WindowInsetsControllerCompat(this, decorView).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
    }
}

fun Context.surfaceDrawable(
    fill: Int,
    radiusDp: Int,
    borderColor: Int? = null,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(fill)
    cornerRadius = dpF(radiusDp.toFloat())
    if (borderColor != null) {
        setStroke(dp(1).coerceAtLeast(1), borderColor)
    }
}

fun Context.interactiveDrawable(
    fill: Int,
    radiusDp: Int,
    rippleColor: Int = Palette.MONO_RIPPLE,
    borderColor: Int? = null,
): Drawable {
    val content = surfaceDrawable(fill, radiusDp, borderColor)
    val mask = surfaceDrawable(0xFFFFFFFF.toInt(), radiusDp)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
}

fun Context.hairlineDivider(insetDp: Int = 0): View = View(this).apply {
    setBackgroundColor(Palette.HAIRLINE)
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(1).coerceAtLeast(1),
    ).apply {
        if (insetDp > 0) {
            marginStart = dp(insetDp)
            marginEnd = dp(insetDp)
        }
    }
}

fun Context.styleField(input: EditText) {
    styleInputWith(input, Palette.RAISED, Palette.HAIRLINE)
}

fun Context.styleSearchInput(input: EditText) {
    styleInputWith(input, Palette.SURFACE, Palette.HAIRLINE)
}

private fun Context.styleInputWith(input: EditText, fill: Int, idleBorder: Int) {
    val vInset = dp(4)
    input.setTextColor(Palette.TEXT)
    input.setHintTextColor(Palette.MUTED)
    input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
    input.includeFontPadding = false
    input.gravity = Gravity.CENTER_VERTICAL
    input.background = InsetDrawable(surfaceDrawable(fill, Radii.CONTROL, idleBorder), 0, vInset, 0, vInset)
    input.setPadding(dp(12), dp(10), dp(12), dp(10))
    input.minHeight = dp(44)
    input.setOnFocusChangeListener { _, hasFocus ->
        val border = if (hasFocus) Palette.INDICATOR else idleBorder
        input.background = InsetDrawable(surfaceDrawable(fill, Radii.CONTROL, border), 0, vInset, 0, vInset)
    }
}

fun Context.primaryButton(label: String, radiusDp: Int = Radii.CONTROL, onClick: () -> Unit): TextView =
    TextView(this).apply {
        val vInset = dp(4)
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Palette.ON_INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = InsetDrawable(interactiveDrawable(Palette.INK, radiusDp, Palette.INK_RIPPLE), 0, vInset, 0, vInset)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        minHeight = dp(44)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

fun Context.secondaryButton(
    label: String,
    radiusDp: Int = Radii.CONTROL,
    textColor: Int = Palette.TEXT,
    onClick: () -> Unit,
): TextView = TextView(this).apply {
    val vInset = dp(4)
    text = label
    gravity = Gravity.CENTER
    includeFontPadding = false
    setTextColor(textColor)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    background = InsetDrawable(
        interactiveDrawable(Palette.RAISED, radiusDp, Palette.MONO_RIPPLE, Palette.HAIRLINE),
        0,
        vInset,
        0,
        vInset,
    )
    setPadding(dp(14), dp(10), dp(14), dp(10))
    minHeight = dp(44)
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

fun Context.panelContainer(paddingDp: Int = 12): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = surfaceDrawable(Palette.SURFACE, Radii.CARD, Palette.BORDER)
    setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
}

fun Context.sectionHeader(title: String, meta: String = ""): Pair<LinearLayout, TextView> {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(2), dp(14), dp(2), dp(6))
    }
    val titleView = TextView(this).apply {
        text = title.uppercase()
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.06f
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    }
    val metaView = TextView(this).apply {
        text = meta
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        fontFeatureSettings = "tnum"
    }
    row.addView(titleView)
    row.addView(metaView)
    return row to metaView
}

fun Context.metricTile(label: String): Pair<LinearLayout, TextView> {
    val tile = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = surfaceDrawable(Palette.SURFACE, Radii.CARD, Palette.BORDER)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }
    val labelView = TextView(this).apply {
        text = label
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    }
    val valueView = TextView(this).apply {
        text = "0"
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        letterSpacing = -0.02f
        setPadding(0, dp(4), 0, 0)
    }
    tile.addView(labelView)
    tile.addView(valueView)
    return tile to valueView
}

fun Context.toggleRow(
    title: String,
    subtitle: String,
    initial: Boolean,
    onToggle: (Boolean) -> Unit,
): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        minimumHeight = dp(48)
        isClickable = true
        isFocusable = true
    }
    val labels = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(12)
        }
    }
    val titleView = TextView(this).apply {
        text = title
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    val subtitleView = TextView(this).apply {
        text = subtitle
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(0, dp(3), 0, 0)
    }
    labels.addView(titleView)
    labels.addView(subtitleView)

    val toggle = PillSwitch(this).apply {
        setCheckedImmediate(initial)
        onCheckedChange = onToggle
    }
    row.setOnClickListener {
        toggle.checked = !toggle.checked
        onToggle(toggle.checked)
    }
    row.addView(labels)
    row.addView(toggle)
    return row
}

fun Context.showChoiceDialog(
    title: String,
    items: List<String>,
    onPicked: (Int) -> Unit,
) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val panel = panelContainer(paddingDp = 0).apply {
        layoutParams = ViewGroup.LayoutParams(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val header = TextView(this).apply {
        text = title
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    panel.addView(header)
    panel.addView(hairlineDivider())

    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    items.forEachIndexed { index, label ->
        if (index > 0) list.addView(hairlineDivider(insetDp = 14))
        val row = TextView(this).apply {
            text = label
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onPicked(index)
            }
        }
        list.addView(row)
    }
    val scroll = ScrollView(this).apply {
        addView(list)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    panel.addView(scroll)

    val cancelWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    val cancel = secondaryButton("Cancel", textColor = Palette.MUTED) {
        dialog.dismiss()
    }
    cancelWrap.addView(
        cancel,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )
    panel.addView(hairlineDivider())
    panel.addView(cancelWrap)

    dialog.setContentView(panel)
    dialog.window?.let { win ->
        win.applyEdgeToEdge()
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }
    dialog.show()
}

fun Context.headerIconButton(
    @DrawableRes iconRes: Int,
    contentDesc: String,
    tint: Int = Palette.TEXT,
    onClick: () -> Unit,
): ImageView = ImageView(this).apply {
    val inset = dp(4)
    setImageResource(iconRes)
    setColorFilter(tint)
    contentDescription = contentDesc
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    background = InsetDrawable(interactiveDrawable(Color.TRANSPARENT, Radii.INNER), inset, inset, inset, inset)
    setPadding(dp(13), dp(13), dp(13), dp(13))
    minimumWidth = dp(44)
    minimumHeight = dp(44)
    isClickable = true
    isFocusable = true
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    setOnClickListener { onClick() }
}

fun Context.segmentedControl(
    labels: List<String>,
    initialIndex: Int = 0,
    onSelected: (Int) -> Unit,
): Pair<LinearLayout, (Int) -> Unit> {
    val trackVInset = dp(5)
    val segVInset = dp(7)
    val track = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = InsetDrawable(
            surfaceDrawable(Palette.RAISED, Radii.CONTROL, Palette.HAIRLINE),
            0,
            trackVInset,
            0,
            trackVInset,
        )
        setPadding(dp(2), 0, dp(2), 0)
        minimumHeight = dp(44)
    }
    val buttons = mutableListOf<TextView>()
    var active = initialIndex

    fun applySelection(index: Int) {
        active = index
        buttons.forEachIndexed { i, btn ->
            val selected = i == active
            btn.setTextColor(if (selected) Palette.TEXT else Palette.MUTED)
            btn.typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
            val inner = if (selected) {
                surfaceDrawable(Palette.SELECTED, Radii.INNER)
            } else {
                interactiveDrawable(Color.TRANSPARENT, Radii.INNER)
            }
            btn.background = InsetDrawable(inner, 0, segVInset, 0, segVInset)
        }
    }

    labels.forEachIndexed { index, label ->
        val btn = TextView(this).apply {
            text = label
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            minHeight = dp(44)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (active != index) {
                    applySelection(index)
                    onSelected(index)
                }
            }
        }
        buttons.add(btn)
        track.addView(
            btn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f),
        )
    }
    applySelection(initialIndex)
    return track to ::applySelection
}

fun Context.showActionSheet(
    title: String,
    items: List<Pair<Int, String>>,
    onPicked: (Int) -> Unit,
) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCanceledOnTouchOutside(true)

    val radius = dpF(Radii.CARD.toFloat())
    val strokePx = dp(1).coerceAtLeast(1)
    val shape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Palette.SURFACE)
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        setStroke(strokePx, Palette.BORDER)
    }
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = InsetDrawable(shape, 0, 0, 0, -strokePx)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    val handle = View(this).apply {
        background = surfaceDrawable(Palette.BORDER, Radii.INNER)
        layoutParams = LinearLayout.LayoutParams(dp(32), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
            bottomMargin = dp(4)
        }
    }
    val header = TextView(this).apply {
        text = title
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(6), dp(14), dp(10))
    }
    sheet.addView(handle)
    sheet.addView(header)
    sheet.addView(hairlineDivider())

    items.forEachIndexed { index, (iconRes, label) ->
        if (index > 0) sheet.addView(hairlineDivider(insetDp = 14))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = interactiveDrawable(Color.TRANSPARENT, 0)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onPicked(index)
            }
        }
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(Palette.MUTED)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(12)
            }
        }
        val textView = TextView(this).apply {
            text = label
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        row.addView(icon)
        row.addView(textView)
        sheet.addView(row)
    }

    val baseBottom = dp(8)
    sheet.setPadding(0, 0, 0, baseBottom)
    ViewCompat.setOnApplyWindowInsetsListener(sheet) { view, insets ->
        val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        view.setPadding(0, 0, 0, baseBottom + navBottom)
        insets
    }

    sheet.elevation = dpF(8f)
    dialog.setContentView(sheet)
    dialog.window?.let { win ->
        win.applyEdgeToEdge()
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.setGravity(Gravity.BOTTOM)
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        win.setDimAmount(0.4f)
    }
    dialog.show()
    ViewCompat.requestApplyInsets(sheet)
    sheet.translationY = dpF(160f)
    sheet.animate().translationY(0f).setDuration(TRANSITION_MS).setInterpolator(MODAL_EASE).start()
}

fun Context.showTextInputDialog(
    title: String,
    hint: String,
    initialValue: String = "",
    confirmLabel: String = "Save",
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    onSubmit: (String) -> Unit,
) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

    val panel = panelContainer(paddingDp = 0).apply {
        layoutParams = ViewGroup.LayoutParams(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val header = TextView(this).apply {
        text = title
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    panel.addView(header)
    panel.addView(hairlineDivider())

    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }
    val input = EditText(this).apply {
        this.hint = hint
        this.inputType = inputType
        setSingleLine(true)
        styleField(this)
        if (initialValue.isNotEmpty()) {
            setText(initialValue)
            setSelection(initialValue.length)
        }
    }
    body.addView(
        input,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(12), 0, 0)
    }
    val cancelBtn = secondaryButton("Cancel", textColor = Palette.MUTED) { dialog.dismiss() }
    val okBtn = primaryButton(confirmLabel) {
        val value = input.text.toString().trim()
        if (value.isNotEmpty()) {
            dialog.dismiss()
            onSubmit(value)
        }
    }
    buttons.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(8)
    })
    buttons.addView(okBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    body.addView(buttons)
    panel.addView(body)

    dialog.setContentView(panel)
    dialog.window?.let { win ->
        win.applyEdgeToEdge()
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }
    dialog.show()
}

fun Context.showConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onCancel: () -> Unit = {},
    onConfirm: () -> Unit,
) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setOnCancelListener { onCancel() }

    val widthPx = (resources.displayMetrics.widthPixels - dp(40)).coerceAtMost(dp(360))
    val panel = panelContainer(paddingDp = 16).apply {
        elevation = dpF(8f)
        layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val heading = TextView(this).apply {
        text = title
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    val msg = TextView(this).apply {
        text = message
        includeFontPadding = false
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setLineSpacing(dpF(2f), 1f)
        setPadding(0, dp(6), 0, 0)
    }

    val buttons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        setPadding(0, dp(16), 0, 0)
    }
    val cancelBtn = secondaryButton("Cancel", textColor = Palette.MUTED) {
        dialog.dismiss()
        onCancel()
    }
    val okBtn = primaryButton(confirmLabel) {
        dialog.dismiss()
        onConfirm()
    }
    buttons.addView(
        cancelBtn,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        },
    )
    buttons.addView(
        okBtn,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
    )

    panel.addView(heading)
    panel.addView(msg)
    panel.addView(buttons)

    dialog.setContentView(panel)
    dialog.window?.let { win ->
        win.applyEdgeToEdge()
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        win.setDimAmount(0.4f)
    }
    dialog.show()
}

fun Context.showMultiFolderDialog(
    title: String,
    folders: List<Folder>,
    initialSelected: Set<String>,
    onCreateFolder: (() -> Unit)? = null,
    onApply: (Set<String>) -> Unit,
) {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val selected = initialSelected.toMutableSet()

    val panel = panelContainer(paddingDp = 0).apply {
        layoutParams = ViewGroup.LayoutParams(dp(320), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val header = TextView(this).apply {
        text = title
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    panel.addView(header)
    panel.addView(hairlineDivider())

    val list = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    folders.forEachIndexed { index, folder ->
        if (index > 0) list.addView(hairlineDivider(insetDp = 14))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
        }
        val checkBox = TextView(this).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                marginEnd = dp(12)
            }
        }
        val nameView = TextView(this).apply {
            text = folder.name
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun renderCheck() {
            val isChecked = folder.id in selected
            checkBox.text = if (isChecked) "✓" else ""
            checkBox.setTextColor(Palette.ON_INK)
            checkBox.background = if (isChecked) {
                surfaceDrawable(Palette.INK, Radii.INNER)
            } else {
                surfaceDrawable(Palette.RAISED, Radii.INNER, Palette.BORDER)
            }
        }
        renderCheck()
        row.setOnClickListener {
            if (folder.id in selected) selected.remove(folder.id) else selected.add(folder.id)
            renderCheck()
        }
        row.addView(checkBox)
        row.addView(nameView)
        list.addView(row)
    }

    if (onCreateFolder != null) {
        if (folders.isNotEmpty()) list.addView(hairlineDivider(insetDp = 14))
        val newRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = interactiveDrawable(Color.TRANSPARENT, Radii.CONTROL)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dialog.dismiss()
                onCreateFolder()
            }
        }
        val plusIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_plus)
            setColorFilter(Palette.MUTED)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginEnd = dp(12)
            }
        }
        val label = TextView(this).apply {
            text = "New folder"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        newRow.addView(plusIcon)
        newRow.addView(label)
        list.addView(newRow)
    }

    val scroll = ScrollView(this).apply {
        addView(list)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }
    panel.addView(scroll)
    panel.addView(hairlineDivider())

    val footer = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
    }
    val cancelBtn = secondaryButton("Cancel", textColor = Palette.MUTED) { dialog.dismiss() }
    val applyBtn = primaryButton("Done") {
        dialog.dismiss()
        onApply(selected)
    }
    footer.addView(cancelBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        marginEnd = dp(8)
    })
    footer.addView(applyBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    panel.addView(footer)

    dialog.setContentView(panel)
    dialog.window?.let { win ->
        win.applyEdgeToEdge()
        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }
    dialog.show()
}
