package app.pinit.mobile.pin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 4.5f

class ZoomImageView(context: Context) : AppCompatImageView(context) {
    private val drawMatrix = Matrix()
    private val matrixValues = FloatArray(9)
    private val lastTouch = PointF()
    private var currentScale = 1f
    private var fitScale = 1f
    private var dragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applyZoom(detector.scaleFactor, detector.focusX, detector.focusY)
                return true
            }
        },
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > 1.5f) MIN_SCALE else 2.5f
                applyZoom(target / currentScale, e.x, e.y)
                return true
            }
        },
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        post { fitToBounds() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToBounds()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouch.set(event.x, event.y)
                dragging = currentScale > 1.02f
                parent?.requestDisallowInterceptTouchEvent(dragging)
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = event.x - lastTouch.x
                    val dy = event.y - lastTouch.y
                    drawMatrix.postTranslate(dx, dy)
                    clampTranslation()
                    imageMatrix = drawMatrix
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

    private fun fitToBounds() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return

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
        parent?.requestDisallowInterceptTouchEvent(currentScale > 1.02f)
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
