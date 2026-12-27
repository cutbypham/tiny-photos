package com.cutbypham.tinyphotos

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var loader: ThumbLoader
    private lateinit var adapter: RiverAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var layoutManager: StaggeredGridLayoutManager
    private lateinit var countLabel: TextView
    private lateinit var trashButton: TextView
    private lateinit var header: LinearLayout
    private lateinit var selBar: LinearLayout
    private lateinit var selCountLabel: TextView
    private lateinit var emptyView: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptyButton: TextView

    private val queryPool = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var spanCount = 3
    private var gapPx = 4
    private var pinchAccum = 1f
    private var lastPinchChangeMs = 0L
    private lateinit var scaleDetector: ScaleGestureDetector

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (hasPermission()) reloadMedia()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)

        val dp = resources.displayMetrics.density
        gapPx = (2f * dp).toInt().coerceAtLeast(2)

        spanCount = getSharedPreferences("tiny_prefs", MODE_PRIVATE).getInt("cols", 3).coerceIn(1, 5)
        loader = ThumbLoader(contentResolver)

        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinchAccum = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val now = System.currentTimeMillis()
                if (now - lastPinchChangeMs < 180L) return true
                pinchAccum *= detector.scaleFactor
                if (pinchAccum >= 1.28f && spanCount > 1) {
                    setColumns(spanCount - 1)
                    pinchAccum = 1f
                    lastPinchChangeMs = now
                } else if (pinchAccum <= 0.78f && spanCount < 5) {
                    setColumns(spanCount + 1)
                    pinchAccum = 1f
                    lastPinchChangeMs = now
                }
                return true
            }
        })

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        // River flow masonry RecyclerView
        layoutManager = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
        }

        adapter = RiverAdapter(
            loader = loader,
            onClick = { pos ->
                if (adapter.selectionMode) {
                    toggleSelection(pos)
                } else {
                    val intent = Intent(this, ViewerActivity::class.java).putExtra("index", pos)
                    startActivity(intent)
                }
            },
            onLongClick = { pos ->
                if (!adapter.selectionMode) {
                    adapter.selectionMode = true
                }
                toggleSelection(pos)
            }
        )

        recycler = RecyclerView(this).apply {
            layoutManager = this@MainActivity.layoutManager
            adapter = this@MainActivity.adapter
            clipToPadding = false
            setHasFixedSize(false)
            itemAnimator = null
            setItemViewCacheSize(24)
            addItemDecoration(object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State
                ) {
                    val h = gapPx / 2
                    outRect.set(h, h, h, h)
                }
            })
            addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    scaleDetector.onTouchEvent(e)
                    return e.pointerCount >= 2 || scaleDetector.isInProgress
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                    scaleDetector.onTouchEvent(e)
                }
            })
        }
        root.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Minimal translucent floating top bar
        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(220, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
        }

        val title = TextView(this).apply {
            text = "tiny-photos"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        header.addView(title)

        countLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((10 * dp).toInt(), 0, 0, 0)
        }
        header.addView(countLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        trashButton = TextView(this).apply {
            text = "Trash"
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((10 * dp).toInt(), (5 * dp).toInt(), (8 * dp).toInt(), (5 * dp).toInt())
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TrashActivity::class.java))
            }
        }
        header.addView(trashButton)

        root.addView(header, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Selection mode action bar (replaces header while multi-selecting)
        selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(235, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
            addView(makeChip("×", dp) { exitSelection() })
            selCountLabel = TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((12 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            }
            addView(selCountLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeChip("All", dp) { toggleSelectAll() })
            addView(makeChip("Share", dp) { shareSelected() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * dp).toInt() }
            })
            addView(makeChip("Delete", dp) { deleteSelected() }.apply {
                setTextColor(Color.parseColor("#FF6B6B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * dp).toInt() }
            })
        }
        root.addView(selBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Empty / Permission state
        emptyView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((32 * dp).toInt(), 0, (32 * dp).toInt(), 0)
        }
        emptyTitle = TextView(this).apply {
            setTextColor(Color.parseColor("#BDBDBD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        emptyView.addView(emptyTitle)

        emptyButton = TextView(this).apply {
            text = "Allow access"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E5E5E5"))
                cornerRadius = 999f
            }
            setOnClickListener { requestMediaPermission() }
        }
        emptyView.addView(emptyButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (18 * dp).toInt() })

        root.addView(emptyView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Respect system bars edge-to-edge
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
            header.setPadding((16 * dp).toInt(), top + (10 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
            selBar.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            recycler.setPadding(gapPx / 2, top + (52 * dp).toInt(), gapPx / 2, bottom + (16 * dp).toInt())
            insets
        }

        setContentView(root)
        updateColumnWidth()

        if (hasPermission()) {
            reloadMedia()
        } else {
            showPermissionState()
            requestMediaPermission()
        }

        contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        cleanupOldTrash()
    }

    private fun cleanupOldTrash() {
        queryPool.execute {
            try {
                TrashStore.cleanupOld(this)
            } catch (_: Throwable) {}
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasPermission()) reloadMedia()
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(observer)
        queryPool.shutdownNow()
        loader.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (adapter.selectionMode) {
            exitSelection()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun makeChip(label: String, dp: Float, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(170, 32, 32, 32))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

    private fun toggleSelection(pos: Int) {
        val item = adapter.items.getOrNull(pos) ?: return
        if (!adapter.selectedIds.add(item.id)) {
            adapter.selectedIds.remove(item.id)
        }
        if (adapter.selectedIds.isEmpty()) {
            exitSelection()
        } else {
            updateSelectionBar()
            adapter.notifyItemChanged(pos)
        }
    }

    private fun toggleSelectAll() {
        if (adapter.selectedIds.size == adapter.items.size) {
            adapter.selectedIds.clear()
            exitSelection()
        } else {
            adapter.selectedIds.clear()
            adapter.items.forEach { adapter.selectedIds.add(it.id) }
            updateSelectionBar()
            adapter.notifyDataSetChanged()
        }
    }

    private fun exitSelection() {
        adapter.selectionMode = false
        adapter.selectedIds.clear()
        selBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        header.visibility = View.GONE
        selBar.visibility = View.VISIBLE
        selCountLabel.text = "${adapter.selectedIds.size} selected"
    }

    private fun selectedItems(): List<MediaItem> =
        adapter.items.filter { adapter.selectedIds.contains(it.id) }

    private fun shareSelected() {
        val chosen = selectedItems()
        if (chosen.isEmpty()) return
        val uris = ArrayList(chosen.map { it.uri })
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = if (chosen.all { !it.isVideo }) "image/*"
            else if (chosen.all { it.isVideo }) "video/*"
            else "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share ${chosen.size}"))
    }

    private fun deleteSelected() {
        val chosen = selectedItems()
        if (chosen.isEmpty()) return
        exitSelection()
        queryPool.execute {
            var count = 0
            chosen.forEach { item ->
                if (TrashStore.moveToTrash(this, item)) count++
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                Toast.makeText(this, "Moved $count to trash", Toast.LENGTH_SHORT).show()
                reloadMedia()
            }
        }
    }

    private fun setColumns(newCount: Int) {
        val clamped = newCount.coerceIn(1, 5)
        if (clamped == spanCount) return
        spanCount = clamped
        getSharedPreferences("tiny_prefs", MODE_PRIVATE).edit().putInt("cols", spanCount).apply()
        layoutManager.spanCount = spanCount
        updateColumnWidth()
        adapter.notifyDataSetChanged()
    }

    private fun updateColumnWidth() {
        val totalWidth = resources.displayMetrics.widthPixels - gapPx * (spanCount + 1)
        adapter.columnWidthPx = (totalWidth / spanCount).coerceAtLeast(120)
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasPermission(): Boolean =
        requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun requestMediaPermission() {
        requestPermissions(requiredPermissions(), REQ_PERM)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        if (requestCode == REQ_PERM) {
            if (hasPermission()) {
                reloadMedia()
            } else {
                showPermissionState()
            }
        }
    }

    private fun showPermissionState() {
        emptyView.visibility = View.VISIBLE
        emptyTitle.text = "Need photo access to show your river."
        emptyButton.visibility = View.VISIBLE
        recycler.visibility = View.GONE
        countLabel.text = ""
    }

    private fun reloadMedia() {
        queryPool.execute {
            val data = MediaStoreRepo.queryAll(contentResolver)
            val trashCount = try { TrashStore.count() } catch (_: Throwable) { 0 }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                trashButton.text = if (trashCount > 0) "Trash · $trashCount" else "Trash"
                adapter.items = data
                adapter.notifyDataSetChanged()
                countLabel.text = if (data.isEmpty()) "" else "${data.size}"
                if (data.isEmpty()) {
                    recycler.visibility = View.GONE
                    emptyView.visibility = View.VISIBLE
                    emptyTitle.text = "No photos yet.\nTake a shot or sync with Syncthing."
                    emptyButton.visibility = View.GONE
                } else {
                    emptyView.visibility = View.GONE
                    recycler.visibility = View.VISIBLE
                }
            }
        }
    }

    companion object {
        private const val REQ_PERM = 101
    }
}
