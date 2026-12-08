package app.pinit.mobile.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.pinit.mobile.R
import app.pinit.mobile.pin.Pin

private const val SHEET_ANIMATION_MS = 180L
private const val SHEET_SLIDE_DP = 240f
private const val ROW_DIVIDER_INSET_DP = 14

enum class PinQuickAction {
    SAVE_OR_FOLDERS,
    DOWNLOAD,
    SHARE,
    COPY_LINK,
    OPEN_IN_BROWSER,
    REMOVE,
}

private data class SheetActionItem(
    val action: PinQuickAction,
    val label: String,
    @DrawableRes val iconRes: Int,
)

fun Context.showPinQuickSheet(
    pin: Pin,
    saved: Boolean,
    onAction: (PinQuickAction) -> Unit,
): Dialog {
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setCanceledOnTouchOutside(true)

    val sheet = buildSheetContainer(pin, saved) { action ->
        dialog.dismiss()
        onAction(action)
    }
    dialog.setContentView(sheet)
    configureSheetWindow(dialog)
    dialog.show()
    ViewCompat.requestApplyInsets(sheet)
    animateSheetIn(sheet)
    return dialog
}

private fun Context.buildSheetContainer(
    pin: Pin,
    saved: Boolean,
    onPick: (PinQuickAction) -> Unit,
): LinearLayout {
    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = sheetCardDrawable()
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
    }
    sheet.addView(buildHandle())
    sheet.addView(buildHeader(pin))
    sheet.addView(hairlineDivider())

    val actions = buildActionList(saved)
    actions.forEachIndexed { index, item ->
        if (index > 0) sheet.addView(hairlineDivider(insetDp = ROW_DIVIDER_INSET_DP))
        sheet.addView(buildActionRow(item, onPick))
    }

    applySheetBottomInsets(sheet)
    return sheet
}

private fun buildActionList(saved: Boolean): List<SheetActionItem> = buildList {
    add(
        SheetActionItem(
            action = PinQuickAction.SAVE_OR_FOLDERS,
            label = if (saved) "Manage Folders" else "Save to Folders",
            iconRes = R.drawable.ic_folder,
        ),
    )
    add(SheetActionItem(PinQuickAction.DOWNLOAD, "Download to Gallery", R.drawable.ic_download))
    add(SheetActionItem(PinQuickAction.SHARE, "Share", R.drawable.ic_share))
    add(SheetActionItem(PinQuickAction.COPY_LINK, "Copy Link", R.drawable.ic_copy))
    add(SheetActionItem(PinQuickAction.OPEN_IN_BROWSER, "Open in Browser", R.drawable.ic_link))
    if (saved) {
        add(SheetActionItem(PinQuickAction.REMOVE, "Remove", R.drawable.ic_trash))
    }
}

private fun Context.sheetCardDrawable(): Drawable {
    val radius = dpF(Radii.CARD.toFloat())
    val strokePx = dp(1).coerceAtLeast(1)
    val shape = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Palette.SURFACE)
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        setStroke(strokePx, Palette.BORDER)
    }
    return InsetDrawable(shape, 0, 0, 0, -strokePx)
}

private fun Context.buildHandle(): View = View(this).apply {
    background = surfaceDrawable(Palette.BORDER, Radii.INNER)
    layoutParams = LinearLayout.LayoutParams(dp(32), dp(3)).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = dp(8)
        bottomMargin = dp(4)
    }
}

private fun Context.buildHeader(pin: Pin): TextView = TextView(this).apply {
    text = pin.title.ifBlank { "Pin actions" }
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setTextColor(Palette.MUTED)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    setPadding(dp(14), dp(6), dp(14), dp(10))
}

private fun Context.buildActionRow(
    item: SheetActionItem,
    onPick: (PinQuickAction) -> Unit,
): LinearLayout {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = interactiveDrawable(Color.TRANSPARENT, 0)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minimumHeight = dp(48)
        isClickable = true
        isFocusable = true
        setOnClickListener { onPick(item.action) }
    }
    val icon = ImageView(this).apply {
        setImageResource(item.iconRes)
        setColorFilter(Palette.MUTED)
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
            marginEnd = dp(12)
        }
    }
    val label = TextView(this).apply {
        text = item.label
        includeFontPadding = false
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    row.addView(icon)
    row.addView(label)
    return row
}

private fun Context.applySheetBottomInsets(sheet: LinearLayout) {
    val baseBottom = dp(8)
    sheet.setPadding(0, 0, 0, baseBottom)
    ViewCompat.setOnApplyWindowInsetsListener(sheet) { view, insets ->
        val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        view.setPadding(0, 0, 0, baseBottom + navBottom)
        insets
    }
}

private fun configureSheetWindow(dialog: Dialog) {
    val window = dialog.window ?: return
    window.applyEdgeToEdge()
    window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    window.setGravity(Gravity.BOTTOM)
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    window.setDimAmount(0.6f)
}

private fun Context.animateSheetIn(sheet: View) {
    sheet.translationY = dpF(SHEET_SLIDE_DP)
    sheet.animate()
        .translationY(0f)
        .setDuration(SHEET_ANIMATION_MS)
        .setInterpolator(DecelerateInterpolator())
        .start()
}
