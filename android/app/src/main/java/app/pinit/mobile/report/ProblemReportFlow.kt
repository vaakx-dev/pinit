package app.pinit.mobile.report

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.pinit.mobile.BuildConfig
import app.pinit.mobile.ui.Palette
import app.pinit.mobile.ui.Radii
import app.pinit.mobile.ui.applyEdgeToEdge
import app.pinit.mobile.ui.dp
import app.pinit.mobile.ui.dpF
import app.pinit.mobile.ui.hairlineDivider
import app.pinit.mobile.ui.interactiveDrawable
import app.pinit.mobile.ui.primaryButton
import app.pinit.mobile.ui.secondaryButton
import app.pinit.mobile.ui.segmentedControl
import app.pinit.mobile.ui.showConfirmDialog
import app.pinit.mobile.ui.showTextInputDialog
import app.pinit.mobile.ui.styleField
import app.pinit.mobile.ui.surfaceDrawable
import app.pinit.mobile.util.AppLog
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val REPORTS_DIR = "reports"
private const val MAX_REPORT_AGE_MS = 24L * 60L * 60L * 1000L

enum class MarkupTool {
    DRAW,
    TEXT,
    HIDE,
}

class ProblemReportFlow(private val activity: Activity) {
    private var active = false

    fun promptOnShake() {
        if (active || activity.isFinishing || activity.isDestroyed) return
        active = true
        activity.showConfirmDialog(
            title = "Report a problem?",
            message = "Capture a screenshot so you can mark it up and share diagnostic details.",
            confirmLabel = "Capture",
            onCancel = { active = false },
            onConfirm = { captureAndOpenEditor() },
        )
    }

    fun startDirect() {
        if (active || activity.isFinishing || activity.isDestroyed) return
        active = true
        captureAndOpenEditor()
    }

    private fun captureAndOpenEditor() {
        captureWindowBitmap(activity) { bitmap ->
            if (bitmap == null) {
                active = false
                Toast.makeText(activity, "Could not capture screen", Toast.LENGTH_SHORT).show()
                return@captureWindowBitmap
            }
            openMarkupEditor(bitmap)
        }
    }

    private fun openMarkupEditor(sourceBitmap: Bitmap) {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOnCancelListener { active = false }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.PAGE)
        }

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8))
        }
        val cancelBtn = activity.secondaryButton("Cancel", textColor = Palette.MUTED) {
            active = false
            dialog.dismiss()
        }
        val titleView = TextView(activity).apply {
            text = "Mark up screenshot"
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val canvasView = MarkupCanvasView(activity, sourceBitmap)
        val nextBtn = activity.primaryButton("Next") {
            val rendered = canvasView.renderBitmap()
            dialog.dismiss()
            openDetailsDialog(rendered)
        }
        topBar.addView(cancelBtn)
        topBar.addView(titleView)
        topBar.addView(nextBtn)

        val canvasWrap = FrameLayout(activity).apply {
            setBackgroundColor(Palette.CANVAS)
            setPadding(activity.dp(12), activity.dp(12), activity.dp(12), activity.dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(
                canvasView,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        }

        val toolBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.PAGE)
            setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8))
        }
        val (toolSegment, _) = activity.segmentedControl(listOf("Draw", "Text", "Hide"), 0) { idx ->
            canvasView.activeTool = when (idx) {
                1 -> MarkupTool.TEXT
                2 -> MarkupTool.HIDE
                else -> MarkupTool.DRAW
            }
        }
        val undoBtn = activity.secondaryButton("Undo") {
            canvasView.undo()
        }
        toolBar.addView(
            toolSegment,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = activity.dp(8)
            },
        )
        toolBar.addView(undoBtn)

        root.addView(topBar)
        root.addView(activity.hairlineDivider())
        root.addView(canvasWrap)
        root.addView(activity.hairlineDivider())
        root.addView(toolBar)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            topBar.setPadding(activity.dp(12), activity.dp(8) + top, activity.dp(12), activity.dp(8))
            toolBar.setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8) + bottom)
            insets
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            applyEdgeToEdge()
            setBackgroundDrawable(ColorDrawable(Palette.PAGE))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
        ViewCompat.requestApplyInsets(root)
    }

    private fun openDetailsDialog(annotatedBitmap: Bitmap) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setOnCancelListener { active = false }

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.surfaceDrawable(Palette.SURFACE, Radii.CARD, Palette.BORDER)
            elevation = activity.dpF(8f)
            setPadding(activity.dp(16), activity.dp(16), activity.dp(16), activity.dp(16))
            layoutParams = ViewGroup.LayoutParams(activity.dp(340), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val heading = TextView(activity).apply {
            text = "Add details"
            includeFontPadding = false
            setTextColor(Palette.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val subtitle = TextView(activity).apply {
            text = "Choose which device details to include with your screenshot."
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, activity.dp(6), 0, activity.dp(12))
        }
        val noteInput = EditText(activity).apply {
            hint = "What happened?"
            activity.styleField(this)
            minLines = 3
            maxLines = 5
            isSingleLine = false
            gravity = Gravity.TOP or Gravity.START
        }

        val chipStates = linkedMapOf(
            "App version" to true,
            "Android version" to true,
            "Device model" to true,
            "Screen size" to true,
            "Recent logs" to true,
        )
        val chipsHeader = TextView(activity).apply {
            text = "INCLUDED DETAILS"
            includeFontPadding = false
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.06f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, activity.dp(14), 0, activity.dp(6))
        }
        val chipList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        chipStates.keys.forEach { label ->
            chipList.addView(buildDiagnosticChip(label, true) { enabled ->
                chipStates[label] = enabled
            })
        }

        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, activity.dp(16), 0, 0)
        }
        val cancelBtn = activity.secondaryButton("Cancel", textColor = Palette.MUTED) {
            active = false
            dialog.dismiss()
        }
        val shareBtn = activity.primaryButton("Share report") {
            val note = noteInput.text.toString().trim()
            dialog.dismiss()
            packageAndShareReport(annotatedBitmap, note, chipStates)
            active = false
        }
        actions.addView(
            cancelBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = activity.dp(8)
            },
        )
        actions.addView(shareBtn)

        panel.addView(heading)
        panel.addView(subtitle)
        panel.addView(noteInput)
        panel.addView(chipsHeader)
        panel.addView(chipList)
        panel.addView(actions)

        val scroll = ScrollView(activity).apply { addView(panel) }
        dialog.setContentView(scroll)
        dialog.window?.apply {
            applyEdgeToEdge()
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0.4f)
        }
        dialog.show()
    }

    private fun buildDiagnosticChip(label: String, initial: Boolean, onToggle: (Boolean) -> Unit): TextView {
        var enabled = initial
        return TextView(activity).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(activity.dp(10), activity.dp(8), activity.dp(10), activity.dp(8))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = activity.dp(6)
            }
            fun render() {
                text = if (enabled) "✓  $label" else "○  $label"
                setTextColor(if (enabled) Palette.TEXT else Palette.MUTED)
                background = activity.interactiveDrawable(
                    fill = if (enabled) Palette.RAISED else Palette.CANVAS,
                    radiusDp = Radii.CONTROL,
                    borderColor = if (enabled) Palette.BORDER else Palette.HAIRLINE,
                )
            }
            render()
            setOnClickListener {
                enabled = !enabled
                render()
                onToggle(enabled)
            }
        }
    }

    private fun packageAndShareReport(
        screenshot: Bitmap,
        note: String,
        included: Map<String, Boolean>,
    ) {
        val reportsDir = File(activity.cacheDir, REPORTS_DIR).apply { mkdirs() }
        pruneOldReports(reportsDir)

        val zipFile = File(reportsDir, "pinit-report-${System.currentTimeMillis()}.zip")
        val result = runCatching {
            val metrics = activity.resources.displayMetrics
            val meta = JSONObject().apply {
                put("note", AppLog.redact(note))
                put("createdAt", System.currentTimeMillis())
                if (included["App version"] == true) {
                    put("appVersion", BuildConfig.VERSION_NAME)
                    put("versionCode", BuildConfig.VERSION_CODE)
                    put("channel", BuildConfig.UPDATE_CHANNEL)
                }
                if (included["Android version"] == true) {
                    put("androidRelease", Build.VERSION.RELEASE)
                    put("apiLevel", Build.VERSION.SDK_INT)
                }
                if (included["Device model"] == true) {
                    put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                }
                if (included["Screen size"] == true) {
                    put("screen", "${metrics.widthPixels}x${metrics.heightPixels} (${metrics.densityDpi} dpi)")
                }
            }

            ZipOutputStream(FileOutputStream(zipFile)).use { zip ->
                zip.putNextEntry(ZipEntry("screenshot.png"))
                screenshot.compress(Bitmap.CompressFormat.PNG, 95, zip)
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("report.json"))
                zip.write(meta.toString(2).toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                if (included["Recent logs"] == true) {
                    zip.putNextEntry(ZipEntry("diagnostics.log"))
                    val tail = AppLog.readTail(24_000).ifBlank { "(no log entries)" }
                    zip.write(tail.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            zipFile
        }

        result.onSuccess { file ->
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Pinit problem report")
                if (note.isNotBlank()) putExtra(Intent.EXTRA_TEXT, note)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activity.startActivity(Intent.createChooser(shareIntent, "Share problem report"))
        }.onFailure { err ->
            AppLog.error("ProblemReport", "Could not create report archive", err)
            Toast.makeText(activity, err.message ?: "Could not package report", Toast.LENGTH_LONG).show()
        }
    }

    private fun pruneOldReports(dir: File) {
        val cutoff = System.currentTimeMillis() - MAX_REPORT_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.lastModified() < cutoff) file.delete()
        }
    }
}

private fun captureWindowBitmap(activity: Activity, onReady: (Bitmap?) -> Unit) {
    val decor = activity.window?.decorView
    if (decor == null || decor.width <= 0 || decor.height <= 0) {
        onReady(null)
        return
    }
    val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching {
            PixelCopy.request(
                activity.window,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        onReady(bitmap)
                    } else {
                        drawDecorFallback(decor, bitmap)
                        onReady(bitmap)
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }.onFailure {
            drawDecorFallback(decor, bitmap)
            onReady(bitmap)
        }
    } else {
        drawDecorFallback(decor, bitmap)
        onReady(bitmap)
    }
}

private fun drawDecorFallback(decor: View, bitmap: Bitmap) {
    runCatching { decor.draw(Canvas(bitmap)) }
}

private sealed class MarkupItem {
    data class Stroke(val points: List<Pair<Float, Float>>) : MarkupItem()
    data class RedactBox(val rect: RectF) : MarkupItem()
    data class Label(val x: Float, val y: Float, val text: String, val darkBg: Boolean) : MarkupItem()
}

private class MarkupCanvasView(
    context: Context,
    private val source: Bitmap,
) : View(context) {
    var activeTool: MarkupTool = MarkupTool.DRAW

    private val items = mutableListOf<MarkupItem>()
    private val activePoints = mutableListOf<Pair<Float, Float>>()
    private var activeRect: RectF? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private val imageBounds = RectF()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.INK
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(3.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val redactPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.PAGE
        style = Paint.Style.FILL
    }
    private val textBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dpF(14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun undo() {
        if (items.isNotEmpty()) {
            items.removeAt(items.lastIndex)
            invalidate()
        }
    }

    fun renderBitmap(): Bitmap {
        val output = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(output)
        val sx = if (imageBounds.width() > 0f) output.width / imageBounds.width() else 1f
        val sy = if (imageBounds.height() > 0f) output.height / imageBounds.height() else 1f
        canvas.save()
        canvas.scale(sx, sy)
        canvas.translate(-imageBounds.left, -imageBounds.top)
        drawItems(canvas)
        canvas.restore()
        return output
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val scale = min(w.toFloat() / source.width, h.toFloat() / source.height)
        val drawW = source.width * scale
        val drawH = source.height * scale
        val left = (w - drawW) / 2f
        val top = (h - drawH) / 2f
        imageBounds.set(left, top, left + drawW, top + drawH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawBitmap(source, null, imageBounds, null)
        drawItems(canvas)
        if (activePoints.size > 1) {
            drawStroke(canvas, activePoints)
        }
        activeRect?.let { canvas.drawRect(it, redactPaint) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(imageBounds.left, imageBounds.right)
        val y = event.y.coerceIn(imageBounds.top, imageBounds.bottom)
        when (activeTool) {
            MarkupTool.DRAW -> handleDrawTouch(event.actionMasked, x, y)
            MarkupTool.HIDE -> handleHideTouch(event.actionMasked, x, y)
            MarkupTool.TEXT -> if (event.actionMasked == MotionEvent.ACTION_UP) promptTextLabel(x, y)
        }
        return true
    }

    private fun handleDrawTouch(action: Int, x: Float, y: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                activePoints.clear()
                activePoints.add(x to y)
            }
            MotionEvent.ACTION_MOVE -> {
                activePoints.add(x to y)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                activePoints.add(x to y)
                if (activePoints.size > 1) {
                    items.add(MarkupItem.Stroke(activePoints.toList()))
                }
                activePoints.clear()
                invalidate()
            }
        }
    }

    private fun handleHideTouch(action: Int, x: Float, y: Float) {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                dragStartX = x
                dragStartY = y
                activeRect = RectF(x, y, x, y)
            }
            MotionEvent.ACTION_MOVE -> {
                activeRect = RectF(min(dragStartX, x), min(dragStartY, y), max(dragStartX, x), max(dragStartY, y))
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val rect = activeRect
                if (rect != null && abs(rect.width()) > context.dpF(6f) && abs(rect.height()) > context.dpF(6f)) {
                    items.add(MarkupItem.RedactBox(RectF(rect)))
                }
                activeRect = null
                invalidate()
            }
        }
    }

    private fun promptTextLabel(x: Float, y: Float) {
        val darkBg = isRegionDark(x, y)
        context.showTextInputDialog("Add label", "Note text", confirmLabel = "Add") { text ->
            items.add(MarkupItem.Label(x, y, text, darkBg))
            invalidate()
        }
    }

    private fun isRegionDark(viewX: Float, viewY: Float): Boolean {
        if (imageBounds.width() <= 0f || imageBounds.height() <= 0f) return true
        val bx = (((viewX - imageBounds.left) / imageBounds.width()) * source.width)
            .toInt()
            .coerceIn(0, source.width - 1)
        val by = (((viewY - imageBounds.top) / imageBounds.height()) * source.height)
            .toInt()
            .coerceIn(0, source.height - 1)
        val pixel = source.getPixel(bx, by)
        val luma = 0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)
        return luma < 128.0
    }

    private fun drawItems(canvas: Canvas) {
        for (item in items) {
            when (item) {
                is MarkupItem.Stroke -> drawStroke(canvas, item.points)
                is MarkupItem.RedactBox -> canvas.drawRect(item.rect, redactPaint)
                is MarkupItem.Label -> drawLabel(canvas, item)
            }
        }
    }

    private fun drawStroke(canvas: Canvas, points: List<Pair<Float, Float>>) {
        val path = Path()
        path.moveTo(points[0].first, points[0].second)
        for (i in 1 until points.size) {
            path.lineTo(points[i].first, points[i].second)
        }
        canvas.drawPath(path, strokePaint)
    }

    private fun drawLabel(canvas: Canvas, label: MarkupItem.Label) {
        val padH = context.dpF(8f)
        val padV = context.dpF(5f)
        val textWidth = textPaint.measureText(label.text)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val bgRect = RectF(
            label.x - padH,
            label.y - textHeight / 2f - padV,
            label.x + textWidth + padH,
            label.y + textHeight / 2f + padV,
        )
        textBgPaint.color = if (label.darkBg) Palette.INK else Palette.PAGE
        textPaint.color = if (label.darkBg) Palette.ON_INK else Palette.TEXT
        canvas.drawRoundRect(bgRect, context.dpF(4f), context.dpF(4f), textBgPaint)
        canvas.drawText(label.text, label.x, label.y - (fm.ascent + fm.descent) / 2f, textPaint)
    }
}
