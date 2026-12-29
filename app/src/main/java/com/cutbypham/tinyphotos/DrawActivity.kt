package com.cutbypham.tinyphotos

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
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
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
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
    private lateinit var undoBtn: TextView
    private lateinit var clearBtn: TextView
    private lateinit var sizeBtn: TextView
    private lateinit var toolBtn: TextView
    private var backCallback: OnBackInvokedCallback? = null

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
    @Volatile
    private var isExporting = false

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
            onOpsChanged = { hasOps ->
                updateActionStates(hasOps)
                if (hasOps) registerBackCallback() else unregisterBackCallback()
            }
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
            addView(makeChip("×", dp) { requestClose() })
            addView(View(this@DrawActivity), LinearLayout.LayoutParams(0, 1, 1f))
            undoBtn = makeChip("Undo", dp) { canvasView.undo() }.apply { layoutParams = chipParams(dp) }
            addView(undoBtn)
            clearBtn = makeChip("Clear", dp) { canvasView.clear() }.apply { layoutParams = chipParams(dp) }
            addView(clearBtn)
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
        updateActionStates(false)
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Bottom color, tool, and brush toolbar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 20, 20, 22))
                cornerRadius = 999f
            }
        }

        colors.forEachIndexed { idx, c ->
            val swatchSize = (24 * dp).toInt()
            val swatch = View(this).apply {
                layoutParams = FrameLayout.LayoutParams(swatchSize, swatchSize, Gravity.CENTER)
            }
            val wrap = FrameLayout(this).apply {
                addView(swatch)
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    canvasView.setColor(c)
                    updateSwatches(idx, dp)
                }
            }
            colorSwatches.add(swatch)
            bottomBar.addView(wrap, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
        }
        updateSwatches(0, dp)

        toolBtn = TextView(this).apply {
            text = "✎"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            val s = (32 * dp).toInt()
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
            layoutParams = LinearLayout.LayoutParams(s, s).apply {
                marginStart = (4 * dp).toInt()
                marginEnd = (6 * dp).toInt()
            }
        }
        bottomBar.addView(toolBtn)

        sizeBtn = TextView(this).apply {
            text = strokeLabels[sizeIndex]
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            val s = (32 * dp).toInt()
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
                if (isFinishing || isDestroyed) return@runOnUiThread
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
        unregisterBackCallback()
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun updateActionStates(hasOps: Boolean) {
        undoBtn.isEnabled = hasOps
        undoBtn.alpha = if (hasOps) 1f else 0.35f
        clearBtn.isEnabled = hasOps
        clearBtn.alpha = if (hasOps) 1f else 0.35f
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback == null) {
            val cb = OnBackInvokedCallback { requestClose() }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        }
    }

    private fun unregisterBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        requestClose()
    }

    private fun requestClose() {
        if (!canvasView.hasOps()) {
            finish()
            return
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Discard drawing?")
            .setMessage("Your unsaved strokes will be lost.")
            .setPositiveButton("Discard") { _, _ -> finish() }
            .setNegativeButton("Keep editing", null)
            .show()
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
        if (isExporting) return
        val snapshot = canvasView.snapshotForExport() ?: run {
            Toast.makeText(this, "Nothing to share yet", Toast.LENGTH_SHORT).show()
            return
        }
        isExporting = true
        pool.execute {
            var bmp: Bitmap? = null
            val sharedUri = try {
                bmp = renderExportBitmap(snapshot)
                val notesDir = File(cacheDir, "notes")
                if (!notesDir.exists()) notesDir.mkdirs()
                val cutoff = System.currentTimeMillis() - 3_600_000L
                val existing = notesDir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
                existing.forEachIndexed { idx, f ->
                    if (idx >= 3 || f.lastModified() < cutoff) {
                        try { f.delete() } catch (_: Throwable) {}
                    }
                }
                val outName = "note_${System.currentTimeMillis()}.jpg"
                val outFile = File(notesDir, outName)
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                }
                NoteShareProvider.uriFor(outName)
            } catch (_: Throwable) {
                null
            } finally {
                isExporting = false
                try { bmp?.recycle() } catch (_: Throwable) {}
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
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
        if (isExporting) return
        val snapshot = canvasView.snapshotForExport() ?: run {
            Toast.makeText(this, "Nothing to save yet", Toast.LENGTH_SHORT).show()
            return
        }
        isExporting = true
        pool.execute {
            var bmp: Bitmap? = null
            var savedUri: Uri? = null
            try {
                bmp = renderExportBitmap(snapshot)
                val cleanBase = sourceName.substringBeforeLast('.').ifEmpty { "photo" }
                val fileName = "note_${System.currentTimeMillis()}_$cleanBase.jpg"
                val relPath = sourceFolder.trim('/').ifEmpty { "DCIM/Screenshots" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val inserted = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (inserted != null) {
                    contentResolver.openOutputStream(inserted)?.use { out ->
                        if (!bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                            throw IllegalStateException("Compress failed")
                        }
                    } ?: throw IllegalStateException("Stream null")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(inserted, values, null, null)
                    MediaStoreRepo.dirty = true
                    savedUri = inserted
                }
            } catch (_: Throwable) {
                savedUri?.let { try { contentResolver.delete(it, null, null) } catch (_: Throwable) {} }
                savedUri = null
            } finally {
                isExporting = false
                try { bmp?.recycle() } catch (_: Throwable) {}
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (savedUri != null) {
                    Toast.makeText(this, "Saved note", Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private class ExportSnapshot(val photo: Bitmap, val ops: List<DrawOp>)

    private sealed class DrawOp(val color: Int, val widthRatio: Float) {
        class Freehand(val points: FloatArray, color: Int, widthRatio: Float) : DrawOp(color, widthRatio)
        class Arrow(val nx1: Float, val ny1: Float, val nx2: Float, val ny2: Float, color: Int, widthRatio: Float) :
            DrawOp(color, widthRatio)
        class RectShape(val nx1: Float, val ny1: Float, val nx2: Float, val ny2: Float, color: Int, widthRatio: Float) :
            DrawOp(color, widthRatio)
    }

    private class MutableFreehand(color: Int, widthRatio: Float) {
        val color = color
        val widthRatio = widthRatio
        val coords = ArrayList<Float>(64)

        fun add(nx: Float, ny: Float) {
            coords.add(nx)
            coords.add(ny)
        }

        fun toImmutable(): DrawOp.Freehand =
            DrawOp.Freehand(coords.toFloatArray(), color, widthRatio)
    }

    private class MutableShape(
        val isArrow: Boolean,
        var nx1: Float,
        var ny1: Float,
        var nx2: Float,
        var ny2: Float,
        val color: Int,
        val widthRatio: Float
    ) {
        fun toImmutable(): DrawOp = if (isArrow) {
            DrawOp.Arrow(nx1, ny1, nx2, ny2, color, widthRatio)
        } else {
            DrawOp.RectShape(nx1, ny1, nx2, ny2, color, widthRatio)
        }
    }

    private class DrawCanvasView(context: Context) : View(context) {
        var onOpsChanged: ((Boolean) -> Unit)? = null

        private var photo: Bitmap? = null
        private val photoRect = RectF()
        private val ops = ArrayList<DrawOp>()
        private var activeFreehand: MutableFreehand? = null
        private var activeShape: MutableShape? = null
        private var currentColor = Color.RED
        private var currentWidthPx = 14f
        private var tool = Tool.PEN

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val tempPath = Path()

        fun setPhoto(bmp: Bitmap) {
            photo = bmp
            computeRect()
            invalidate()
        }

        fun setColor(color: Int) { currentColor = color }
        fun setStrokeWidthPx(px: Float) { currentWidthPx = px }
        fun setTool(t: Tool) { tool = t }
        fun hasOps(): Boolean = ops.isNotEmpty()

        fun undo() {
            if (ops.isNotEmpty()) {
                ops.removeAt(ops.lastIndex)
                onOpsChanged?.invoke(ops.isNotEmpty())
                invalidate()
            }
        }

        fun clear() {
            if (ops.isNotEmpty()) {
                ops.clear()
                onOpsChanged?.invoke(false)
                invalidate()
            }
        }

        fun snapshotForExport(): ExportSnapshot? {
            val bmp = photo ?: return null
            if (bmp.width <= 0 || bmp.height <= 0) return null
            return ExportSnapshot(bmp, ops.toList())
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            computeRect()
            invalidate()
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

        override fun onDraw(canvas: Canvas) {
            val bmp = photo ?: return
            canvas.drawBitmap(bmp, null, photoRect, null)
            for (op in ops) {
                drawOp(canvas, op, photoRect, paint, tempPath)
            }
            activeFreehand?.let { fh ->
                drawFreehand(canvas, fh.coords, fh.color, fh.widthRatio, photoRect, paint, tempPath)
            }
            activeShape?.let { sh ->
                drawOp(canvas, sh.toImmutable(), photoRect, paint, tempPath)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (photo == null || photoRect.width() <= 0f || photoRect.height() <= 0f) return false
            val nx = ((event.x - photoRect.left) / photoRect.width()).coerceIn(0f, 1f)
            val ny = ((event.y - photoRect.top) / photoRect.height()).coerceIn(0f, 1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val widthRatio = (currentWidthPx / photoRect.width()).coerceAtLeast(0.002f)
                    if (tool == Tool.PEN) {
                        activeFreehand = MutableFreehand(currentColor, widthRatio).also { it.add(nx, ny) }
                    } else {
                        activeShape = MutableShape(tool == Tool.ARROW, nx, ny, nx, ny, currentColor, widthRatio)
                    }
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    activeFreehand?.add(nx, ny)
                    activeShape?.let { it.nx2 = nx; it.ny2 = ny }
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeFreehand?.let {
                        ops.add(it.toImmutable())
                        activeFreehand = null
                        onOpsChanged?.invoke(true)
                    }
                    activeShape?.let {
                        ops.add(it.toImmutable())
                        activeShape = null
                        onOpsChanged?.invoke(true)
                    }
                    invalidate()
                }
            }
            return true
        }
    }

    companion object {
        private fun renderExportBitmap(snapshot: ExportSnapshot): Bitmap {
            val bmp = snapshot.photo
            val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawBitmap(bmp, 0f, 0f, null)
            val targetRect = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val path = Path()
            for (op in snapshot.ops) {
                drawOp(c, op, targetRect, p, path)
            }
            return out
        }

        private fun drawFreehand(
            canvas: Canvas,
            coords: List<Float>,
            color: Int,
            widthRatio: Float,
            rect: RectF,
            paint: Paint,
            path: Path
        ) {
            if (coords.size < 2) return
            paint.color = color
            paint.strokeWidth = (widthRatio * rect.width()).coerceAtLeast(2f)
            path.reset()
            val x0 = rect.left + coords[0] * rect.width()
            val y0 = rect.top + coords[1] * rect.height()
            path.moveTo(x0, y0)
            if (coords.size == 2) {
                path.lineTo(x0 + 0.1f, y0 + 0.1f)
            } else {
                var prevX = x0
                var prevY = y0
                var i = 2
                while (i + 1 < coords.size) {
                    val cx = rect.left + coords[i] * rect.width()
                    val cy = rect.top + coords[i + 1] * rect.height()
                    val midX = (prevX + cx) * 0.5f
                    val midY = (prevY + cy) * 0.5f
                    path.quadTo(prevX, prevY, midX, midY)
                    prevX = cx
                    prevY = cy
                    i += 2
                }
                path.lineTo(prevX, prevY)
            }
            canvas.drawPath(path, paint)
        }

        private fun drawOp(
            canvas: Canvas,
            op: DrawOp,
            rect: RectF,
            paint: Paint,
            path: Path
        ) {
            paint.color = op.color
            val strokeW = (op.widthRatio * rect.width()).coerceAtLeast(2f)
            paint.strokeWidth = strokeW
            when (op) {
                is DrawOp.Freehand -> {
                    val pts = op.points
                    if (pts.size < 2) return
                    path.reset()
                    val x0 = rect.left + pts[0] * rect.width()
                    val y0 = rect.top + pts[1] * rect.height()
                    path.moveTo(x0, y0)
                    if (pts.size == 2) {
                        path.lineTo(x0 + 0.1f, y0 + 0.1f)
                    } else {
                        var prevX = x0
                        var prevY = y0
                        var i = 2
                        while (i + 1 < pts.size) {
                            val cx = rect.left + pts[i] * rect.width()
                            val cy = rect.top + pts[i + 1] * rect.height()
                            path.quadTo(prevX, prevY, (prevX + cx) * 0.5f, (prevY + cy) * 0.5f)
                            prevX = cx
                            prevY = cy
                            i += 2
                        }
                        path.lineTo(prevX, prevY)
                    }
                    canvas.drawPath(path, paint)
                }
                is DrawOp.RectShape -> {
                    val x1 = rect.left + op.nx1 * rect.width()
                    val y1 = rect.top + op.ny1 * rect.height()
                    val x2 = rect.left + op.nx2 * rect.width()
                    val y2 = rect.top + op.ny2 * rect.height()
                    canvas.drawRect(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2), paint)
                }
                is DrawOp.Arrow -> {
                    val x1 = rect.left + op.nx1 * rect.width()
                    val y1 = rect.top + op.ny1 * rect.height()
                    val x2 = rect.left + op.nx2 * rect.width()
                    val y2 = rect.top + op.ny2 * rect.height()
                    canvas.drawLine(x1, y1, x2, y2, paint)
                    val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                    val headLen = (strokeW * 3.8f).coerceAtLeast(24f)
                    val wing = 0.52
                    val lx = x2 - headLen * cos(angle - wing).toFloat()
                    val ly = y2 - headLen * sin(angle - wing).toFloat()
                    val rx = x2 - headLen * cos(angle + wing).toFloat()
                    val ry = y2 - headLen * sin(angle + wing).toFloat()
                    canvas.drawLine(x2, y2, lx, ly, paint)
                    canvas.drawLine(x2, y2, rx, ry, paint)
                }
            }
        }
    }
}
