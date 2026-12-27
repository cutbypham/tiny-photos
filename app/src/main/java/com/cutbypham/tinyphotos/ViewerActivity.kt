package com.cutbypham.tinyphotos

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ViewerActivity : Activity() {

    private lateinit var loader: ThumbLoader
    private lateinit var rootView: FrameLayout
    private lateinit var recycler: RecyclerView
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var topBar: LinearLayout
    private lateinit var infoText: TextView
    private lateinit var pathText: TextView
    private lateinit var detailSheet: LinearLayout
    private lateinit var detailText: TextView
    private lateinit var drawActionBtn: TextView
    private lateinit var pagerAdapter: PagerAdapter
    private var activePlayer: MediaPlayer? = null
    private var activeTexture: TextureView? = null
    private var sheetVisible = false
    private var backCallback: OnBackInvokedCallback? = null

    private var items: MutableList<MediaItem> = mutableListOf()
    private var currentIndex = 0
    private var chromeVisible = true
    private var pendingDeleteIndex = -1

    private val dateFmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }

        items = MediaStoreRepo.items.toMutableList()
        if (items.isEmpty()) {
            finish()
            return
        }
        currentIndex = intent.getIntExtra("index", 0).coerceIn(0, items.lastIndex)
        loader = ThumbLoader(contentResolver)

        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        rootView = root

        layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        pagerAdapter = PagerAdapter()

        recycler = RecyclerView(this).apply {
            layoutManager = this@ViewerActivity.layoutManager
            adapter = pagerAdapter
            setHasFixedSize(true)
            itemAnimator = null
            setItemViewCacheSize(2)
        }
        PagerSnapHelper().attachToRecyclerView(recycler)
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    val pos = layoutManager.findFirstCompletelyVisibleItemPosition()
                    if (pos != RecyclerView.NO_POSITION) {
                        if (pos != currentIndex) stopActiveVideo()
                        currentIndex = pos
                        updateHeader()
                    }
                }
            }
        })
        root.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Minimal floating top bar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(200, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
        }

        topBar.addView(makeActionChip("←", dp) { finish() })

        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
        }
        infoText = TextView(this).apply {
            setTextColor(Color.parseColor("#E5E5E5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
        }
        pathText = TextView(this).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            maxLines = 1
        }
        metaCol.addView(infoText)
        metaCol.addView(pathText)
        topBar.addView(metaCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        topBar.addView(TextView(this).apply {
            text = "↑"
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { showSheet() }
        })

        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Swipe-up file details & quick actions sheet
        detailSheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), (24 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 16, 16, 18))
                cornerRadii = floatArrayOf(20 * dp, 20 * dp, 20 * dp, 20 * dp, 0f, 0f, 0f, 0f)
            }
            // Grab handle
            addView(View(this@ViewerActivity).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#3F3F46"))
                    cornerRadius = 999f
                }
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (4 * dp).toInt()).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = (14 * dp).toInt()
                }
            })
            val actionsRow = LinearLayout(this@ViewerActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            drawActionBtn = makeActionChip("Draw", dp) {
                hideSheet()
                openDraw()
            }
            actionsRow.addView(drawActionBtn)
            actionsRow.addView(makeActionChip("Share", dp) {
                hideSheet()
                shareCurrent()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * dp).toInt() }
            })
            actionsRow.addView(makeActionChip("Delete", dp) {
                hideSheet()
                deleteCurrent()
            }.apply {
                setTextColor(Color.parseColor("#FF6B6B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * dp).toInt() }
            })
            actionsRow.addView(View(this@ViewerActivity), LinearLayout.LayoutParams(0, 1, 1f))
            actionsRow.addView(makeActionChip("Close", dp) { hideSheet() })
            addView(actionsRow)

            detailText = TextView(this@ViewerActivity).apply {
                setTextColor(Color.parseColor("#D4D4D8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(4 * dp, 1f)
                setPadding(0, (14 * dp).toInt(), 0, 0)
            }
            addView(detailText)
        }
        root.addView(detailSheet, FrameLayout.LayoutParams(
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
            detailSheet.setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), bottom + (18 * dp).toInt())
            insets
        }

        setContentView(root)
        recycler.scrollToPosition(currentIndex)
        updateHeader()
    }

    override fun onPause() {
        try { activePlayer?.pause() } catch (_: Throwable) {}
        super.onPause()
    }

    override fun onDestroy() {
        unregisterBackCallback()
        stopActiveVideo()
        loader.shutdown()
        super.onDestroy()
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback == null) {
            val cb = OnBackInvokedCallback {
                if (sheetVisible) hideSheet()
            }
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

    private fun stopActiveVideo() {
        try {
            activePlayer?.stop()
        } catch (_: Throwable) {}
        try {
            activePlayer?.release()
        } catch (_: Throwable) {}
        activePlayer = null
        activeTexture?.let { t ->
            t.scaleX = 1f
            t.scaleY = 1f
            t.translationX = 0f
            t.translationY = 0f
            t.visibility = View.GONE
        }
        activeTexture = null
    }

    private fun makeActionChip(label: String, dp: Float, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(140, 32, 32, 32))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

    private fun toggleChrome() {
        if (sheetVisible) {
            hideSheet()
            return
        }
        chromeVisible = !chromeVisible
        topBar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
    }

    private fun showSheet() {
        val item = items.getOrNull(currentIndex) ?: return
        val fileName = item.filePath.substringAfterLast('/', "—")
        val sizeStr = if (item.filePath.isNotEmpty()) {
            val bytes = try { File(item.filePath).length() } catch (_: Throwable) { 0L }
            formatSize(bytes)
        } else "—"
        val res = if (item.width > 0 && item.height > 0) "${item.width} × ${item.height}" else "—"
        val dateStr = dateFmt.format(Date(item.dateTakenMs))
        val folder = item.folderPath.ifEmpty { "—" }
        detailText.text = buildString {
            append("File: $fileName\n")
            append("Folder: $folder\n")
            append("Date: $dateStr\n")
            append("Size: $sizeStr · $res\n")
            append("Type: ${item.mimeType}")
        }
        drawActionBtn.visibility = if (item.isVideo) View.GONE else View.VISIBLE
        sheetVisible = true
        registerBackCallback()
        detailSheet.visibility = View.VISIBLE
    }

    private fun hideSheet() {
        sheetVisible = false
        unregisterBackCallback()
        detailSheet.visibility = View.GONE
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "—"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    private fun openDraw() {
        val item = items.getOrNull(currentIndex) ?: return
        if (item.isVideo) return
        val name = item.filePath.substringAfterLast('/', "photo.jpg")
        val intent = Intent(this, DrawActivity::class.java)
            .putExtra("uri", item.uri.toString())
            .putExtra("folder", item.folderPath)
            .putExtra("name", name)
        startActivity(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (sheetVisible) {
            hideSheet()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun updateHeader() {
        val item = items.getOrNull(currentIndex) ?: return
        val dateStr = dateFmt.format(Date(item.dateTakenMs))
        val res = if (item.width > 0 && item.height > 0) " · ${item.width}×${item.height}" else ""
        infoText.text = "$dateStr$res"
        if (item.folderPath.isNotEmpty()) {
            pathText.text = item.folderPath
            pathText.visibility = View.VISIBLE
        } else {
            pathText.visibility = View.GONE
        }
    }

    private fun shareCurrent() {
        val item = items.getOrNull(currentIndex) ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share"))
    }

    private fun playInlineVideo(holder: PagerAdapter.PageHolder, item: MediaItem) {
        stopActiveVideo()
        holder.playBadge.visibility = View.GONE
        holder.textureView.visibility = View.VISIBLE
        holder.textureView.scaleX = 1f
        holder.textureView.scaleY = 1f
        holder.textureView.translationX = 0f
        holder.textureView.translationY = 0f
        activeTexture = holder.textureView

        fun startWithSurface(st: SurfaceTexture) {
            val mp = MediaPlayer()
            try {
                mp.setSurface(Surface(st))
                mp.setDataSource(this, item.uri)
                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                    if (vw > 0 && vh > 0 && holder.container.width > 0 && holder.container.height > 0) {
                        val cw = holder.container.width.toFloat()
                        val ch = holder.container.height.toFloat()
                        val scale = minOf(cw / vw, ch / vh)
                        val lp = holder.textureView.layoutParams as FrameLayout.LayoutParams
                        lp.width = (vw * scale).toInt()
                        lp.height = (vh * scale).toInt()
                        lp.gravity = Gravity.CENTER
                        holder.textureView.layoutParams = lp
                    }
                }
                mp.setOnPreparedListener { it.start() }
                mp.setOnCompletionListener {
                    holder.playBadge.visibility = View.VISIBLE
                }
                mp.setOnErrorListener { _, _, _ ->
                    stopActiveVideo()
                    holder.playBadge.visibility = View.VISIBLE
                    Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
                    true
                }
                mp.prepareAsync()
                activePlayer = mp
            } catch (_: Throwable) {
                try { mp.release() } catch (_: Throwable) {}
                stopActiveVideo()
                holder.playBadge.visibility = View.VISIBLE
                Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
            }
        }

        if (holder.textureView.isAvailable && holder.textureView.surfaceTexture != null) {
            startWithSurface(holder.textureView.surfaceTexture!!)
        } else {
            holder.textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                    if (activeTexture === holder.textureView && activePlayer == null) {
                        startWithSurface(surface)
                    }
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun deleteCurrent() {
        val item = items.getOrNull(currentIndex) ?: return

        // Move straight to 7-day auto-cleaning .tiny_trash folder when All Files Access is granted
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            stopActiveVideo()
            moveToTinyTrash(item)
            onItemDeleted(currentIndex)
            return
        }

        pendingDeleteIndex = currentIndex
        if (Build.VERSION.SDK_INT >= 30) {
            val pi = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
            startIntentSenderForResult(pi.intentSender, REQ_DELETE, null, 0, 0, 0)
        } else {
            try {
                contentResolver.delete(item.uri, null, null)
                stopActiveVideo()
                onItemDeleted(pendingDeleteIndex)
            } catch (_: Throwable) {
                Toast.makeText(this, "Could not delete", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun moveToTinyTrash(item: MediaItem) {
        if (!TrashStore.moveToTrash(this, item)) {
            Toast.makeText(this, "Could not move to trash", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_DELETE && resultCode == RESULT_OK) {
            onItemDeleted(pendingDeleteIndex)
        }
    }

    private fun onItemDeleted(index: Int) {
        if (index !in items.indices) return
        items.removeAt(index)
        MediaStoreRepo.items = items.toList()
        if (items.isEmpty()) {
            finish()
            return
        }
        pagerAdapter.notifyItemRemoved(index)
        currentIndex = index.coerceAtMost(items.lastIndex)
        updateHeader()
    }

    private inner class PagerAdapter : RecyclerView.Adapter<PagerAdapter.PageHolder>() {
        inner class PageHolder(
            val container: FrameLayout,
            val image: ZoomableImageView,
            val textureView: TextureView,
            val playBadge: TextView
        ) : RecyclerView.ViewHolder(container)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val dp = parent.context.resources.displayMetrics.density
            val container = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val image = ZoomableImageView(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                onSingleTap = { toggleChrome() }
                onSwipeDownProgress = { progress ->
                    val alpha = (255 * (1f - progress * 0.7f)).toInt().coerceIn(60, 255)
                    rootView.setBackgroundColor(Color.argb(alpha, 0, 0, 0))
                    topBar.alpha = (1f - progress * 1.5f).coerceIn(0f, 1f)
                }
                onSwipeDownDismiss = {
                    finish()
                    @Suppress("DEPRECATION")
                    overridePendingTransition(0, android.R.anim.fade_out)
                }
                onSwipeUp = { showSheet() }
            }
            container.addView(image)

            val touchSlop = ViewConfiguration.get(parent.context).scaledTouchSlop
            val dismissPx = 52f * dp
            val textureView = TextureView(parent.context).apply {
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
                var curScale = 1f
                var tx = 0f
                var ty = 0f
                var downY = 0f
                var lastX = 0f
                var lastY = 0f
                var swiping = false

                fun applyTransform() {
                    val maxTx = (width * (curScale - 1f)) * 0.5f
                    val maxTy = (height * (curScale - 1f)) * 0.5f
                    tx = tx.coerceIn(-maxTx, maxTx)
                    ty = ty.coerceIn(-maxTy, maxTy)
                    scaleX = curScale
                    scaleY = curScale
                    translationX = tx
                    translationY = ty
                }

                val scaleDetector = ScaleGestureDetector(
                    parent.context,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            curScale = (curScale * detector.scaleFactor).coerceIn(1f, 4f)
                            applyTransform()
                            return true
                        }
                    }
                )

                val doubleTapDetector = GestureDetector(
                    parent.context,
                    object : GestureDetector.SimpleOnGestureListener() {
                        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                            val mp = activePlayer
                            if (mp != null && activeTexture === this@apply) {
                                try {
                                    if (mp.isPlaying) mp.pause() else mp.start()
                                } catch (_: Throwable) {}
                            } else {
                                toggleChrome()
                            }
                            return true
                        }

                        override fun onDoubleTap(e: MotionEvent): Boolean {
                            if (curScale > 1.05f) {
                                curScale = 1f
                                tx = 0f
                                ty = 0f
                                animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(160).start()
                            } else {
                                curScale = 2.5f
                                applyTransform()
                            }
                            return true
                        }
                    }
                )

                setOnTouchListener { v, ev ->
                    scaleDetector.onTouchEvent(ev)
                    doubleTapDetector.onTouchEvent(ev)

                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downY = ev.rawY
                            lastX = ev.rawX
                            lastY = ev.rawY
                            swiping = false
                            v.parent?.requestDisallowInterceptTouchEvent(curScale > 1.02f)
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (scaleDetector.isInProgress || ev.pointerCount > 1) {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                swiping = false
                                return@setOnTouchListener true
                            }
                            if (curScale > 1.02f) {
                                tx += ev.rawX - lastX
                                ty += ev.rawY - lastY
                                lastX = ev.rawX
                                lastY = ev.rawY
                                applyTransform()
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                return@setOnTouchListener true
                            }
                            val dy = ev.rawY - downY
                            if (!swiping && dy > touchSlop) {
                                swiping = true
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            if (swiping) {
                                val drag = dy.coerceAtLeast(0f)
                                val p = (drag / (dismissPx * 2f)).coerceIn(0f, 1f)
                                v.translationY = drag
                                v.scaleX = 1f - p * 0.12f
                                v.scaleY = 1f - p * 0.12f
                                rootView.setBackgroundColor(Color.argb((255 * (1f - p * 0.7f)).toInt().coerceIn(60, 255), 0, 0, 0))
                                topBar.alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                                return@setOnTouchListener true
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            if (swiping) {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                if (ev.actionMasked == MotionEvent.ACTION_UP && v.translationY >= dismissPx) {
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    stopActiveVideo()
                                    finish()
                                    @Suppress("DEPRECATION")
                                    overridePendingTransition(0, android.R.anim.fade_out)
                                } else {
                                    curScale = 1f
                                    tx = 0f
                                    ty = 0f
                                    v.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140).start()
                                    rootView.setBackgroundColor(Color.BLACK)
                                    topBar.alpha = 1f
                                }
                                swiping = false
                                return@setOnTouchListener true
                            }
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                    }
                    true
                }
            }
            container.addView(textureView)

            val playBadge = TextView(parent.context).apply {
                text = "▶"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                gravity = Gravity.CENTER
                val size = (68 * dp).toInt()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(160, 0, 0, 0))
                }
                layoutParams = FrameLayout.LayoutParams(size, size, Gravity.CENTER)
            }
            container.addView(playBadge)

            return PageHolder(container, image, textureView, playBadge)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val item = items[position]
            val maxDim = maxOf(
                resources.displayMetrics.widthPixels,
                resources.displayMetrics.heightPixels
            ).coerceAtMost(2048)

            holder.image.resetZoom()
            holder.textureView.scaleX = 1f
            holder.textureView.scaleY = 1f
            holder.textureView.translationX = 0f
            holder.textureView.translationY = 0f
            holder.textureView.visibility = View.GONE
            if (activeTexture === holder.textureView) stopActiveVideo()
            loader.loadFull(holder.image, item, maxDim)

            if (item.isVideo) {
                holder.playBadge.visibility = View.VISIBLE
                holder.playBadge.setOnClickListener { playInlineVideo(holder, item) }
            } else {
                holder.playBadge.visibility = View.GONE
                holder.playBadge.setOnClickListener(null)
            }
        }

        override fun onViewRecycled(holder: PageHolder) {
            if (activeTexture === holder.textureView) stopActiveVideo()
            holder.textureView.visibility = View.GONE
            loader.cancel(holder.image)
            holder.image.setImageBitmap(null)
        }
    }

    companion object {
        private const val REQ_DELETE = 202
    }
}
