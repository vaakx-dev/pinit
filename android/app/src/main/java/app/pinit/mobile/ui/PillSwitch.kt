package app.pinit.mobile.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

class PillSwitch(context: Context) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()

    private var progress = 0f
    private var animator: ValueAnimator? = null

    var checked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            animateTo(if (value) 1f else 0f)
        }

    var onCheckedChange: ((Boolean) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            checked = !checked
            onCheckedChange?.invoke(checked)
        }
    }

    fun setCheckedImmediate(value: Boolean) {
        animator?.cancel()
        checked = value
        progress = if (value) 1f else 0f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(context.dp(36), context.dp(20))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val trackRadius = h / 2f
        val thumbSize = context.dpF(14f)
        val thumbRadius = thumbSize / 2f
        val inset = (h - thumbSize) / 2f

        trackPaint.color = blendColor(Palette.SWITCH_OFF, Palette.INK, progress)
        trackRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackPaint)

        val thumbCx = inset + thumbRadius + (w - thumbSize - inset * 2f) * progress
        val thumbCy = h / 2f
        thumbPaint.color = blendColor(Palette.SWITCH_THUMB_OFF, Palette.ON_INK, progress)
        canvas.drawCircle(thumbCx, thumbCy, thumbRadius, thumbPaint)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = TRANSITION_MS
            interpolator = MODAL_EASE
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val fr = (from shr 16) and 0xFF
        val fg = (from shr 8) and 0xFF
        val fb = from and 0xFF
        val tr = (to shr 16) and 0xFF
        val tg = (to shr 8) and 0xFF
        val tb = to and 0xFF
        val r = (fr + (tr - fr) * t).toInt()
        val g = (fg + (tg - fg) * t).toInt()
        val b = (fb + (tb - fb) * t).toInt()
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
