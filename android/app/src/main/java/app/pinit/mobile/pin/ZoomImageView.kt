package app.pinit.mobile.pin

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 4.5f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val DOUBLE_TAP_RESET_THRESHOLD = 1.5f
private const val ZOOM_THRESHOLD = 1.01f
private const val ZOOM_ANIMATION_MS = 220L

class ZoomImageView(context: Context) : AppCompatImageView(context) {
    private val drawMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private val downPoint = PointF()
    private val lastTouch = PointF()
    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var currentScale = MIN_SCALE
    private var fitScale = MIN_SCALE
    private var dragging = false
    private var lastFlingX = 0
    private var lastFlingY = 0
    private var zoomAnimator: ValueAnimator? = null

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (!scroller.computeScrollOffset()) return
            val dx = (scroller.currX - lastFlingX).toFloat()
            val dy = (scroller.currY - lastFlingY).toFloat()
            lastFlingX = scroller.currX
            lastFlingY = scroller.currY
            drawMatrix.postTranslate(dx, dy)
            clampTranslation()
            imageMatrix = drawMatrix
            postOnAnimation(this)
        }
    }

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelAnimations()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applyZoom(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > DOUBLE_TAP_RESET_THRESHOLD) MIN_SCALE else DOUBLE_TAP_SCALE
                animateZoom(target, e.x, e.y)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (!isZoomed()) return false
                startFling(velocityX, velocityY)
                return true
            }
        },
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    fun isZoomed(): Boolean = currentScale > ZOOM_THRESHOLD

    fun resetZoom(animated: Boolean = false) {
        if (animated && isZoomed()) {
            animateZoom(MIN_SCALE, width / 2f, height / 2f)
            return
        }
        cancelAnimations()
        fitToBounds()
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        post { fitToBounds() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToBounds()
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimations()
                downPoint.set(event.x, event.y)
                lastTouch.set(event.x, event.y)
                dragging = isZoomed()
                parent?.requestDisallowInterceptTouchEvent(dragging)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress || event.pointerCount > 1) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                if (!isZoomed()) {
                    if (isVerticalScrollDrag(event)) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return false
                    }
                    return true
                }
                if (dragging) {
                    panBy(event.x - lastTouch.x, event.y - lastTouch.y)
                    lastTouch.set(event.x, event.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun isVerticalScrollDrag(event: MotionEvent): Boolean {
        val totalDx = abs(event.x - downPoint.x)
        val totalDy = abs(event.y - downPoint.y)
        return totalDy > touchSlop && totalDy > totalDx
    }

    private fun panBy(dx: Float, dy: Float) {
        drawMatrix.postTranslate(dx, dy)
        clampTranslation()
        imageMatrix = drawMatrix
    }

    private fun animateZoom(targetScale: Float, focusX: Float, focusY: Float) {
        cancelAnimations()
        val startScale = currentScale
        if (abs(targetScale - startScale) < 0.001f) return

        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ZOOM_ANIMATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                val desiredScale = startScale + (targetScale - startScale) * fraction
                applyZoom(desiredScale / currentScale, focusX, focusY)
            }
            start()
        }
    }

    private fun startFling(velocityX: Float, velocityY: Float) {
        val d = drawable ?: return
        cancelFling()
        drawMatrix.getValues(matrixValues)
        val totalScale = matrixValues[Matrix.MSCALE_X]
        val contentW = d.intrinsicWidth * totalScale
        val contentH = d.intrinsicHeight * totalScale
        val tx = matrixValues[Matrix.MTRANS_X].roundToInt()
        val ty = matrixValues[Matrix.MTRANS_Y].roundToInt()

        val (minX, maxX) = translationBounds(width.toFloat(), contentW)
        val (minY, maxY) = translationBounds(height.toFloat(), contentH)

        lastFlingX = tx
        lastFlingY = ty
        scroller.fling(
            tx,
            ty,
            velocityX.roundToInt(),
            velocityY.roundToInt(),
            minX,
            maxX,
            minY,
            maxY,
        )
        postOnAnimation(flingRunnable)
    }

    private fun translationBounds(viewSize: Float, contentSize: Float): Pair<Int, Int> {
        if (contentSize <= viewSize) {
            val centered = ((viewSize - contentSize) / 2f).roundToInt()
            return centered to centered
        }
        return (viewSize - contentSize).roundToInt() to 0
    }

    private fun cancelAnimations() {
        cancelFling()
        cancelZoomAnimation()
    }

    private fun cancelFling() {
        removeCallbacks(flingRunnable)
        if (!scroller.isFinished) {
            scroller.forceFinished(true)
        }
    }

    private fun cancelZoomAnimation() {
        zoomAnimator?.cancel()
        zoomAnimator = null
    }

    private fun fitToBounds() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return

        cancelAnimations()
        val sx = width.toFloat() / d.intrinsicWidth.toFloat()
        val sy = height.toFloat() / d.intrinsicHeight.toFloat()
        fitScale = minOf(sx, sy)
        currentScale = MIN_SCALE

        val tx = (width - d.intrinsicWidth * fitScale) / 2f
        val ty = (height - d.intrinsicHeight * fitScale) / 2f
        drawMatrix.reset()
        drawMatrix.postScale(fitScale, fitScale)
        drawMatrix.postTranslate(tx, ty)
        imageMatrix = drawMatrix
    }

    private fun applyZoom(factor: Float, focusX: Float, focusY: Float) {
        val nextScale = (currentScale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        val delta = nextScale / currentScale
        currentScale = nextScale
        drawMatrix.postScale(delta, delta, focusX, focusY)
        clampTranslation()
        imageMatrix = drawMatrix
        parent?.requestDisallowInterceptTouchEvent(isZoomed())
    }

    private fun clampTranslation() {
        val d = drawable ?: return
        drawMatrix.getValues(matrixValues)
        val totalScale = matrixValues[Matrix.MSCALE_X]
        val contentW = d.intrinsicWidth * totalScale
        val contentH = d.intrinsicHeight * totalScale

        val tx = matrixValues[Matrix.MTRANS_X]
        val ty = matrixValues[Matrix.MTRANS_Y]

        val fixX = computeClamp(tx, width.toFloat(), contentW)
        val fixY = computeClamp(ty, height.toFloat(), contentH)
        if (fixX != 0f || fixY != 0f) {
            drawMatrix.postTranslate(fixX, fixY)
        }
    }

    private fun computeClamp(trans: Float, viewSize: Float, contentSize: Float): Float {
        if (contentSize <= viewSize) {
            return (viewSize - contentSize) / 2f - trans
        }
        val minTrans = viewSize - contentSize
        return when {
            trans > 0f -> -trans
            trans < minTrans -> minTrans - trans
            else -> 0f
        }
    }
}
