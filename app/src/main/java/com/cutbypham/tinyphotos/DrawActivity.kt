package com.cutbypham.tinyphotos

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class DrawActivity : Activity() {

    private enum class Tool { PEN, ARROW, RECT }

    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var canvasView: DrawCanvasView
    private lateinit var sizeBtn: TextView
    private lateinit var toolBtn: TextView

    private val colors = intArrayOf(
        Color.parseColor("#FF453A"),
        Color.parseColor("#FFD60A"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#30D158"),
        Color.WHITE
    )
    private val colorSwatches = ArrayList<View>()
    private val strokeSizesDp = floatArrayOf(3f, 6f, 12f)
    private val strokeLabels = arrayOf("S", "M", "L")
    private var sizeIndex = 1
    private var currentTool = Tool.PEN
    private var sourceFolder = ""
    private var sourceName = "photo.jpg"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }

        val uriStr = intent.getStringExtra("uri") ?: run { finish(); return }
        val uri = Uri.parse(uriStr)
        sourceFolder = intent.getStringExtra("folder") ?: "DCIM/Screenshots"
        sourceName = intent.getStringExtra("name") ?: "photo.jpg"

        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        canvasView = DrawCanvasView(this).apply {
            setColor(colors[0])
            setStrokeWidthPx(strokeSizesDp[sizeIndex] * dp)
        }
        root.addView(canvasView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Top bar: Cancel / Undo / Clear / Share / Save
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(215, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
            addView(makeChip("×", dp) { finish() })
            addView(View(this@DrawActivity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(makeChip("Undo", dp) { canvasView.undo() }.apply { layoutParams = chipParams(dp) })
            addView(makeChip("Clear", dp) { canvasView.clear() }.apply { layoutParams = chipParams(dp) })
            addView(makeChip("Share", dp) { shareAnnotated() }.apply { layoutParams = chipParams(dp) })
            addView(makeChip("Save", dp) { saveAnnotated() }.apply {
                setTextColor(Color.BLACK)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E5E5E5"))
                    cornerRadius = 999f
                }
                layoutParams = chipParams(dp)
            })
        }
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Bottom color, tool, and brush toolbar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (9 * dp).toInt(), (14 * dp).toInt(), (9 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 20, 20, 22))
                cornerRadius = 999f
            }
        }

        colors.forEachIndexed { idx, c ->
            val swatchSize = (26 * dp).toInt()
            val swatch = View(this).apply {
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    canvasView.setColor(c)
                    updateSwatches(idx, dp)
                }
            }
            colorSwatches.add(swatch)
            bottomBar.addView(swatch, LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                marginEnd = (8 * dp).toInt()
            })
        }
        updateSwatches(0, dp)

        toolBtn = TextView(this).apply {
            text = "✎"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            val s = (30 * dp).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(190, 52, 52, 56))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                currentTool = when (currentTool) {
                    Tool.PEN -> Tool.ARROW
                    Tool.ARROW -> Tool.RECT
                    Tool.RECT -> Tool.PEN
                }
                text = when (currentTool) {
                    Tool.PEN -> "✎"
                    Tool.ARROW -> "↗"
                    Tool.RECT -> "▭"
                }
                canvasView.setTool(currentTool)
            }
            layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = (6 * dp).toInt() }
        }
        bottomBar.addView(toolBtn)

        sizeBtn = TextView(this).apply {
            text = strokeLabels[sizeIndex]
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            val s = (30 * dp).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(190, 52, 52, 56))
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                sizeIndex = (sizeIndex + 1) % strokeSizesDp.size
                text = strokeLabels[sizeIndex]
                canvasView.setStrokeWidthPx(strokeSizesDp[sizeIndex] * dp)
            }
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
        bottomBar.addView(sizeBtn)

        val bottomWrap = FrameLayout(this).apply {
            addView(bottomBar, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL
            ))
        }
        root.addView(bottomWrap, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.statusBars()).top
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetTop
            }
            val bottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            topBar.setPadding((10 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            bottomWrap.setPadding(0, 0, 0, bottom + (20 * dp).toInt())
            insets
        }

        setContentView(root)

        pool.execute {
            val bmp = try {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 2560) {
                        val s = 2560f / longest.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * s).toInt().coerceAtLeast(1),
                            (info.size.height * s).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (bmp == null) {
                    Toast.makeText(this, "Could not load photo", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    canvasView.setPhoto(bmp)
                }
            }
        }
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun updateSwatches(activeIdx: Int, dp: Float) {
        colorSwatches.forEachIndexed { idx, v ->
            val swatchColor = colors[idx]
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(swatchColor)
                if (idx == activeIdx) {
                    setStroke((3 * dp).toInt(), Color.WHITE)
                } else {
                    setStroke((1 * dp).toInt(), Color.argb(90, 255, 255, 255))
                }
            }
        }
    }

    private fun makeChip(label: String, dp: Float, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(150, 32, 32, 32))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

    private fun chipParams(dp: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = (6 * dp).toInt() }

    private fun shareAnnotated() {
        val result = canvasView.exportBitmap() ?: run {
            Toast.makeText(this, "Nothing to share yet", Toast.LENGTH_SHORT).show()
            return
        }
        pool.execute {
            val sharedUri = try {
                val notesDir = File(cacheDir, "notes")
                if (!notesDir.exists()) notesDir.mkdirs()
                // Clean old temp notes so cache stays tiny
                notesDir.listFiles()?.forEach { it.delete() }
                val outName = "note_${System.currentTimeMillis()}.jpg"
                val outFile = File(notesDir, outName)
                FileOutputStream(outFile).use { fos ->
                    result.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                }
                NoteShareProvider.uriFor(outName)
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (sharedUri == null) {
                    Toast.makeText(this, "Share failed", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, sharedUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share note"))
            }
        }
    }

    private fun saveAnnotated() {
        val result = canvasView.exportBitmap() ?: run {
            Toast.makeText(this, "Nothing to save yet", Toast.LENGTH_SHORT).show()
            return
        }
        pool.execute {
            val savedPath = try {
                val baseDir = Environment.getExternalStorageDirectory()
                val targetDir = File(baseDir, sourceFolder.ifEmpty { "DCIM/Screenshots" })
                if (!targetDir.exists()) targetDir.mkdirs()
                val cleanBase = sourceName.substringBeforeLast('.').ifEmpty { "photo" }
                val outFile = File(targetDir, "note_${System.currentTimeMillis()}_$cleanBase.jpg")
                FileOutputStream(outFile).use { fos ->
                    result.compress(Bitmap.CompressFormat.JPEG, 92, fos)
                }
                MediaScannerConnection.scanFile(
                    this,
                    arrayOf(outFile.absolutePath),
                    arrayOf("image/jpeg"),
                    null
                )
                outFile.absolutePath
            } catch (_: Throwable) {
                null
            }
            runOnUiThread {
                if (savedPath != null) {
                    Toast.makeText(this, "Saved note", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private sealed class DrawOp(val color: Int, val width: Float) {
        class Freehand(val path: Path, color: Int, width: Float) : DrawOp(color, width)
        class Arrow(var x1: Float, var y1: Float, var x2: Float, var y2: Float, color: Int, width: Float) : DrawOp(color, width)
        class RectShape(var x1: Float, var y1: Float, var x2: Float, var y2: Float, color: Int, width: Float) : DrawOp(color, width)
    }

    private class DrawCanvasView(context: Context) : View(context) {
        private var photo: Bitmap? = null
        private val photoRect = RectF()
        private val ops = ArrayList<DrawOp>()
        private var activeOp: DrawOp? = null
        private var currentColor = Color.RED
        private var currentWidth = 14f
        private var tool = Tool.PEN

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun setPhoto(bmp: Bitmap) {
            photo = bmp
            computeRect()
            invalidate()
        }

        fun setColor(color: Int) { currentColor = color }
        fun setStrokeWidthPx(px: Float) { currentWidth = px }
        fun setTool(t: Tool) { tool = t }

        fun undo() {
            if (ops.isNotEmpty()) {
                ops.removeAt(ops.lastIndex)
                invalidate()
            }
        }

        fun clear() {
            if (ops.isNotEmpty()) {
                ops.clear()
                invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            computeRect()
        }

        private fun computeRect() {
            val bmp = photo ?: return
            if (width <= 0 || height <= 0) return
            val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = (width - dw) * 0.5f
            val top = (height - dh) * 0.5f
            photoRect.set(left, top, left + dw, top + dh)
        }

        private fun drawOp(canvas: Canvas, op: DrawOp) {
            paint.color = op.color
            paint.strokeWidth = op.width
            when (op) {
                is DrawOp.Freehand -> canvas.drawPath(op.path, paint)
                is DrawOp.RectShape -> {
                    val left = minOf(op.x1, op.x2)
                    val top = minOf(op.y1, op.y2)
                    val right = maxOf(op.x1, op.x2)
                    val bottom = maxOf(op.y1, op.y2)
                    canvas.drawRect(left, top, right, bottom, paint)
                }
                is DrawOp.Arrow -> {
                    canvas.drawLine(op.x1, op.y1, op.x2, op.y2, paint)
                    val angle = atan2((op.y2 - op.y1).toDouble(), (op.x2 - op.x1).toDouble())
                    val headLen = (op.width * 3.8f).coerceAtLeast(24f)
                    val wing = 0.52
                    val lx = op.x2 - headLen * cos(angle - wing).toFloat()
                    val ly = op.y2 - headLen * sin(angle - wing).toFloat()
                    val rx = op.x2 - headLen * cos(angle + wing).toFloat()
                    val ry = op.y2 - headLen * sin(angle + wing).toFloat()
                    canvas.drawLine(op.x2, op.y2, lx, ly, paint)
                    canvas.drawLine(op.x2, op.y2, rx, ry, paint)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = photo ?: return
            canvas.drawBitmap(bmp, null, photoRect, null)
            for (op in ops) drawOp(canvas, op)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (photo == null) return false
            val x = event.x.coerceIn(photoRect.left, photoRect.right)
            val y = event.y.coerceIn(photoRect.top, photoRect.bottom)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val op = when (tool) {
                        Tool.PEN -> DrawOp.Freehand(Path().apply { moveTo(x, y) }, currentColor, currentWidth)
                        Tool.ARROW -> DrawOp.Arrow(x, y, x, y, currentColor, currentWidth)
                        Tool.RECT -> DrawOp.RectShape(x, y, x, y, currentColor, currentWidth)
                    }
                    activeOp = op
                    ops.add(op)
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    when (val op = activeOp) {
                        is DrawOp.Freehand -> op.path.lineTo(x, y)
                        is DrawOp.Arrow -> { op.x2 = x; op.y2 = y }
                        is DrawOp.RectShape -> { op.x2 = x; op.y2 = y }
                        null -> {}
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeOp = null
                }
            }
            return true
        }

        fun exportBitmap(): Bitmap? {
            val bmp = photo ?: return null
            if (photoRect.width() <= 0f || photoRect.height() <= 0f) return null
            val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawBitmap(bmp, 0f, 0f, null)

            val scaleX = bmp.width.toFloat() / photoRect.width()
            val scaleY = bmp.height.toFloat() / photoRect.height()
            c.save()
            c.scale(scaleX, scaleY)
            c.translate(-photoRect.left, -photoRect.top)
            for (op in ops) drawOp(c, op)
            c.restore()
            return out
        }
    }
}
