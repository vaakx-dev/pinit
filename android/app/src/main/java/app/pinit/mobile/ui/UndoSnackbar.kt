package app.pinit.mobile.ui

import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

private const val DEFAULT_DURATION_MS = 4000L
private const val SLIDE_OFFSET_DP = 24f
private const val HORIZONTAL_MARGIN_DP = 16

class UndoSnackbar(
    private val host: ViewGroup,
    private val message: String,
    private val actionLabel: String = "Undo",
    private val durationMs: Long = DEFAULT_DURATION_MS,
    private val bottomMarginDp: Int = 16,
    private val onUndo: () -> Unit,
    private val onCommit: () -> Unit = {},
) {
    private val context = host.context
    private val bar = buildBar()
    private var settled = false
    private var dismissing = false

    private val autoDismiss = Runnable { dismiss() }

    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            bar.removeCallbacks(autoDismiss)
            settleCommit()
        }
    }

    fun show() {
        dismissExisting(host)
        bar.tag = this
        bar.addOnAttachStateChangeListener(detachListener)
        applyLayoutParams()
        applyBottomInsets()
        host.addView(bar)
        ViewCompat.requestApplyInsets(bar)
        animateIn()
        bar.postDelayed(autoDismiss, durationMs)
    }

    fun dismiss() {
        settleCommit()
        animateOut()
    }

    fun cancel() {
        settled = true
        animateOut()
    }

    private fun buildBar(): LinearLayout {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.surfaceDrawable(Palette.SURFACE, Radii.CARD, Palette.BORDER)
            elevation = context.dpF(8f)
            setPadding(context.dp(14), context.dp(6), context.dp(6), context.dp(6))
        }
        val messageView = TextView(context).apply {
            text = message
            includeFontPadding = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(10)
            }
        }
        val undoButton = TextView(context).apply {
            val vInset = context.dp(4)
            text = actionLabel
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Palette.ON_INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = InsetDrawable(
                context.interactiveDrawable(Palette.INK, Radii.CONTROL, Palette.INK_RIPPLE),
                0,
                vInset,
                0,
                vInset,
            )
            setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
            minHeight = context.dp(44)
            minWidth = context.dp(44)
            isClickable = true
            isFocusable = true
            setOnClickListener { triggerUndo() }
        }
        container.addView(messageView)
        container.addView(undoButton)
        return container
    }

    private fun applyLayoutParams() {
        val side = context.dp(HORIZONTAL_MARGIN_DP)
        val bottom = context.dp(bottomMarginDp)
        bar.layoutParams = if (host is FrameLayout) {
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ).apply {
                setMargins(side, 0, side, bottom)
            }
        } else {
            ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(side, 0, side, bottom)
            }
        }
    }

    private fun applyBottomInsets() {
        val baseBottom = context.dp(bottomMarginDp)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { view, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.bottomMargin = baseBottom + navBottom
                view.layoutParams = lp
            }
            insets
        }
    }

    private fun triggerUndo() {
        if (settled) return
        settled = true
        bar.removeCallbacks(autoDismiss)
        onUndo()
        animateOut()
    }

    private fun settleCommit() {
        if (settled) return
        settled = true
        bar.removeCallbacks(autoDismiss)
        onCommit()
    }

    private fun animateIn() {
        bar.alpha = 0f
        bar.translationY = context.dpF(SLIDE_OFFSET_DP)
        bar.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .start()
    }

    private fun animateOut() {
        if (dismissing) return
        dismissing = true
        bar.removeCallbacks(autoDismiss)
        bar.removeOnAttachStateChangeListener(detachListener)
        bar.animate()
            .alpha(0f)
            .translationY(context.dpF(SLIDE_OFFSET_DP))
            .setDuration(TRANSITION_MS)
            .setInterpolator(MODAL_EASE)
            .withEndAction { host.removeView(bar) }
            .start()
    }

    private fun dismissExisting(container: ViewGroup) {
        for (i in container.childCount - 1 downTo 0) {
            val existing = container.getChildAt(i).tag as? UndoSnackbar ?: continue
            existing.dismiss()
        }
    }
}

fun showUndoSnackbar(
    host: ViewGroup,
    message: String,
    actionLabel: String = "Undo",
    durationMs: Long = DEFAULT_DURATION_MS,
    bottomMarginDp: Int = 16,
    onUndo: () -> Unit,
    onCommit: () -> Unit = {},
): UndoSnackbar = UndoSnackbar(
    host = host,
    message = message,
    actionLabel = actionLabel,
    durationMs = durationMs,
    bottomMarginDp = bottomMarginDp,
    onUndo = onUndo,
    onCommit = onCommit,
).apply { show() }
