package app.pinit.mobile.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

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

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpF(value: Float): Float = value * resources.displayMetrics.density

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
    input.setTextColor(Palette.TEXT)
    input.setHintTextColor(Palette.MUTED)
    input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    input.includeFontPadding = false
    input.gravity = Gravity.CENTER_VERTICAL
    input.background = surfaceDrawable(fill, Radii.CONTROL, idleBorder)
    input.setPadding(dp(12), dp(8), dp(12), dp(8))
    input.minHeight = dp(36)
    input.setOnFocusChangeListener { _, hasFocus ->
        val border = if (hasFocus) Palette.INDICATOR else idleBorder
        input.background = surfaceDrawable(fill, Radii.CONTROL, border)
    }
}

fun Context.primaryButton(label: String, radiusDp: Int = Radii.CONTROL, onClick: () -> Unit): TextView =
    TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Palette.ON_INK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = interactiveDrawable(Palette.INK, radiusDp, Palette.INK_RIPPLE)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        minHeight = dp(36)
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
    text = label
    gravity = Gravity.CENTER
    includeFontPadding = false
    setTextColor(textColor)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    background = interactiveDrawable(Palette.RAISED, radiusDp, Palette.MONO_RIPPLE, Palette.HAIRLINE)
    setPadding(dp(12), dp(8), dp(12), dp(8))
    minHeight = dp(36)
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
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minHeight = dp(40)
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
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
}
