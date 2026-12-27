package com.cutbypham.tinyphotos

import android.app.Activity
import android.content.Context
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

class DrawActivity : Activity() {

    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var canvasView: DrawCanvasView
    private lateinit var sizeBtn: TextView

    private val colors = intArrayOf(
        Color.parseColor("#FF453A"), // Red
        Color.parseColor("#FFD60A"), // Yellow
        Color.parseColor("#38BDF8"), // Sky
        Color.parseColor("#30D158"), // Green
        Color.WHITE
    )
    private val colorSwatches = ArrayList<View>()
    private val strokeSizesDp = floatArrayOf(3f, 6f, 12f)
    private val strokeLabels = arrayOf("S", "M", "L")
    private var sizeIndex = 1
    private var sourceFolder = ""
    private var sourceName = "photo.jpg"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)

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

        // Top bar: Cancel / Undo / Clear / Save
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
            addView(makeChip("Undo", dp) { canvasView.undo() }.apply {
                layoutParams = chipParams(dp)
            })
            addView(makeChip("Clear", dp) { canvasView.clear() }.apply {
                layoutParams = chipParams(dp)
            })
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

        // Bottom color & brush toolbar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 20, 20, 22))
                cornerRadius = 999f
            }
        }

        colors.forEachIndexed { idx, c ->
            val swatchSize = (28 * dp).toInt()
            val swatch = View(this).apply {
                setOnClickListener {
                    canvasView.setColor(c)
                    updateSwatches(idx, dp)
                }
            }
            colorSwatches.add(swatch)
            bottomBar.addView(swatch, LinearLayout.LayoutParams(swatchSize, swatchSize).apply {
                marginEnd = (10 * dp).toInt()
            })
        }
        updateSwatches(0, dp)

        sizeBtn = TextView(this).apply {
            text = strokeLabels[sizeIndex]
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            val s = (30 * dp).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(180, 52, 52, 56))
            }
            setOnClickListener {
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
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

    private class Stroke(val path: Path, val color: Int, val width: Float)

    private class DrawCanvasView(context: Context) : View(context) {
        private var photo: Bitmap? = null
        private val photoRect = RectF()
        private val strokes = ArrayList<Stroke>()
        private var activePath: Path? = null
        private var currentColor = Color.RED
        private var currentWidth = 14f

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

        fun undo() {
            if (strokes.isNotEmpty()) {
                strokes.removeAt(strokes.lastIndex)
                invalidate()
            }
        }

        fun clear() {
            if (strokes.isNotEmpty()) {
                strokes.clear()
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

        override fun onDraw(canvas: Canvas) {
            val bmp = photo ?: return
            canvas.drawBitmap(bmp, null, photoRect, null)
            for (s in strokes) {
                paint.color = s.color
                paint.strokeWidth = s.width
                canvas.drawPath(s.path, paint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (photo == null) return false
            val x = event.x.coerceIn(photoRect.left, photoRect.right)
            val y = event.y.coerceIn(photoRect.top, photoRect.bottom)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val p = Path().apply { moveTo(x, y) }
                    activePath = p
                    strokes.add(Stroke(p, currentColor, currentWidth))
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    activePath?.lineTo(x, y)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePath = null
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
            for (s in strokes) {
                paint.color = s.color
                paint.strokeWidth = s.width
                c.drawPath(s.path, paint)
            }
            c.restore()
            return out
        }
    }
}
