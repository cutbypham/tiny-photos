package com.cutbypham.tinyphotos

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class TrashActivity : Activity() {

    private lateinit var loader: ThumbLoader
    private val ioPool = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val items = ArrayList<TrashedItem>()
    private val selected = HashSet<String>()
    private var selectionMode = false
    private var previewIndex = -1
    private var previewChromeVisible = true
    private var backCallback: OnBackInvokedCallback? = null

    private lateinit var rootView: FrameLayout
    private lateinit var recycler: RecyclerView
    private lateinit var adapter: TrashAdapter
    private lateinit var header: LinearLayout
    private lateinit var accessBanner: TextView
    private lateinit var selBar: LinearLayout
    private lateinit var selLabel: TextView
    private lateinit var countLabel: TextView
    private lateinit var emptyBtn: TextView
    private lateinit var emptyMsg: TextView
    private lateinit var previewOverlay: FrameLayout
    private lateinit var previewImage: ZoomableImageView
    private lateinit var prevTop: LinearLayout
    private lateinit var prevBottom: LinearLayout
    private lateinit var previewTitle: TextView
    private lateinit var previewMeta: TextView

    private var gapPx = 4
    private var tileSizePx = 320
    private var statusTopInset = 0
    private var navBottomInset = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }

        loader = ThumbLoader.get(this)
        val dp = resources.displayMetrics.density
        gapPx = (2f * dp).toInt().coerceAtLeast(2)
        updateTileSize()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        rootView = root

        adapter = TrashAdapter()
        recycler = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@TrashActivity, 3)
            adapter = this@TrashActivity.adapter
            clipToPadding = false
            itemAnimator = null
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
        }
        root.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        emptyMsg = TextView(this).apply {
            text = "Trash is empty."
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        root.addView(emptyMsg, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val topStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(235, 0, 0, 0), Color.argb(200, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
        }

        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        header.addView(makeChip("←", dp) { finish() })
        header.addView(TextView(this).apply {
            text = "Trash"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((12 * dp).toInt(), 0, 0, 0)
        })
        countLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((8 * dp).toInt(), 0, 0, 0)
        }
        header.addView(countLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        emptyBtn = makeChip("Empty", dp) { confirmEmpty() }.apply {
            setTextColor(Color.parseColor("#FF6B6B"))
            visibility = View.GONE
        }
        header.addView(emptyBtn)
        topStack.addView(header)

        accessBanner = TextView(this).apply {
            text = "Enable All Files Access for instant Trash →"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
            visibility = View.GONE
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } catch (_: Throwable) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
            }
        }
        topStack.addView(accessBanner)
        root.addView(topStack, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Selection bar for multi-select restore/delete
        selBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(240, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
            addView(makeChip("×", dp) { exitSelection() })
            selLabel = TextView(this@TrashActivity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((12 * dp).toInt(), 0, 0, 0)
            }
            addView(selLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(makeChip("Restore", dp) { restoreSelected() }.apply {
                setTextColor(Color.parseColor("#38BDF8"))
            })
            addView(makeChip("Delete", dp) { confirmDeleteSelected() }.apply {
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

        // Full-screen zoomable preview overlay for inspecting trashed photos before restoring
        previewOverlay = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        previewImage = ZoomableImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            onSingleTap = {
                previewChromeVisible = !previewChromeVisible
                val vis = if (previewChromeVisible) View.VISIBLE else View.GONE
                prevTop.visibility = vis
                prevBottom.visibility = vis
            }
            onSwipeDownProgress = { progress ->
                val alpha = (255 * (1f - progress * 0.7f)).toInt().coerceIn(60, 255)
                previewOverlay.setBackgroundColor(Color.argb(alpha, 0, 0, 0))
            }
            onSwipeDownDismiss = { hidePreview() }
        }
        previewOverlay.addView(previewImage)

        prevTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(220, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
            addView(makeChip("←", dp) { hidePreview() })
            val col = LinearLayout(this@TrashActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            }
            previewTitle = TextView(this@TrashActivity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 1
            }
            previewMeta = TextView(this@TrashActivity).apply {
                setTextColor(Color.parseColor("#9CA3AF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
            }
            col.addView(previewTitle)
            col.addView(previewMeta)
            addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        previewOverlay.addView(prevTop, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        prevBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(230, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
            addView(makeChip("Restore", dp) {
                val idx = previewIndex
                val item = items.getOrNull(idx) ?: return@makeChip
                hidePreview()
                ioPool.execute {
                    val ok = TrashStore.restore(this@TrashActivity, item)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        Toast.makeText(
                            this@TrashActivity,
                            if (ok) "Restored" else "Could not restore",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (ok) reload()
                    }
                }
            }.apply {
                setTextColor(Color.BLACK)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E5E5E5"))
                    cornerRadius = 999f
                }
            })
            addView(makeChip("Delete forever", dp) {
                val idx = previewIndex
                val item = items.getOrNull(idx) ?: return@makeChip
                hidePreview()
                ioPool.execute {
                    TrashStore.deleteForever(this@TrashActivity, item)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        reload()
                    }
                }
            }.apply {
                setTextColor(Color.parseColor("#FF6B6B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (10 * dp).toInt() }
            })
        }
        previewOverlay.addView(prevBottom, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))
        root.addView(previewOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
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
            statusTopInset = top
            navBottomInset = bottom
            header.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            selBar.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            prevTop.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt())
            prevBottom.setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), bottom + (20 * dp).toInt())
            applyRecyclerPadding()
            insets
        }

        setContentView(root)
        updateAccessBanner()
        reload()
    }

    override fun onResume() {
        super.onResume()
        updateAccessBanner()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateTileSize()
        adapter.notifyDataSetChanged()
        rootView.requestApplyInsets()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        loader.trimMemory(level)
    }

    override fun onDestroy() {
        unregisterBackCallback()
        ioPool.shutdownNow()
        super.onDestroy()
    }

    private fun updateTileSize() {
        tileSizePx = ((resources.displayMetrics.widthPixels - gapPx * 4) / 3).coerceAtLeast(120)
    }

    private fun updateAccessBanner() {
        val show = Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()
        accessBanner.visibility = if (show) View.VISIBLE else View.GONE
        applyRecyclerPadding()
    }

    private fun applyRecyclerPadding() {
        val dp = resources.displayMetrics.density
        val bannerExtra = if (accessBanner.visibility == View.VISIBLE) (30 * dp).toInt() else 0
        recycler.setPadding(
            gapPx / 2,
            statusTopInset + (54 * dp).toInt() + bannerExtra,
            gapPx / 2,
            navBottomInset + (16 * dp).toInt()
        )
    }

    private fun updateBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return
        val need = selectionMode || previewOverlay.visibility == View.VISIBLE
        if (need && backCallback == null) {
            val cb = OnBackInvokedCallback {
                when {
                    previewOverlay.visibility == View.VISIBLE -> hidePreview()
                    selectionMode -> exitSelection()
                }
            }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        } else if (!need) {
            unregisterBackCallback()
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
        when {
            previewOverlay.visibility == View.VISIBLE -> hidePreview()
            selectionMode -> exitSelection()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    private fun makeChip(label: String, dp: Float, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding((11 * dp).toInt(), (6 * dp).toInt(), (11 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(150, 32, 32, 32))
                cornerRadius = 999f
            }
            setOnClickListener { onClick() }
        }

    private fun reload() {
        ioPool.execute {
            val data = TrashStore.listTrashed(this)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                items.clear()
                items.addAll(data)
                adapter.notifyDataSetChanged()
                updateEmptyState()
            }
        }
    }

    private fun updateEmptyState() {
        countLabel.text = if (items.isEmpty()) "" else "${items.size}"
        emptyBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        emptyMsg.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        recycler.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showPreview(pos: Int) {
        val item = items.getOrNull(pos) ?: return
        previewIndex = pos
        previewChromeVisible = true
        prevTop.visibility = View.VISIBLE
        prevBottom.visibility = View.VISIBLE
        previewOverlay.setBackgroundColor(Color.BLACK)
        val name = TrashStore.originalFileName(item)
        val where = if (item.originalPath.isNotEmpty()) {
            item.originalPath.substringAfter("/storage/emulated/0/").substringBeforeLast('/')
        } else "DCIM/Restored"
        val days = TrashStore.daysLeft(item)
        val daysText = if (days <= 0) "<1d left" else "${days}d left"
        previewTitle.text = name
        previewMeta.text = "From $where · $daysText"
        previewImage.resetZoom()
        previewImage.setImageBitmap(null)
        previewOverlay.visibility = View.VISIBLE
        updateBackCallback()
        val maxDim = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels).coerceAtMost(2048)
        ioPool.execute {
            val bmp = TrashStore.decodeThumb(item, maxDim) ?: return@execute
            mainHandler.post {
                if (previewIndex == pos && previewOverlay.visibility == View.VISIBLE) {
                    previewImage.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun hidePreview() {
        previewIndex = -1
        previewImage.resetZoom()
        previewImage.setImageBitmap(null)
        previewOverlay.visibility = View.GONE
        updateBackCallback()
    }

    private fun toggleSelect(pos: Int) {
        val item = items.getOrNull(pos) ?: return
        val key = item.file.name
        if (!selected.add(key)) selected.remove(key)
        if (selected.isEmpty()) {
            exitSelection()
        } else {
            header.visibility = View.GONE
            selBar.visibility = View.VISIBLE
            selLabel.text = "${selected.size} selected"
            adapter.notifyItemChanged(pos)
            updateBackCallback()
        }
    }

    private fun exitSelection() {
        selectionMode = false
        selected.clear()
        selBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        adapter.notifyDataSetChanged()
        updateBackCallback()
    }

    private fun restoreSelected() {
        val chosen = items.filter { selected.contains(it.file.name) }
        if (chosen.isEmpty()) return
        exitSelection()
        ioPool.execute {
            var okCount = 0
            chosen.forEach { if (TrashStore.restore(this, it)) okCount++ }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                Toast.makeText(this, "Restored $okCount", Toast.LENGTH_SHORT).show()
                reload()
            }
        }
    }

    private fun confirmDeleteSelected() {
        val chosen = items.filter { selected.contains(it.file.name) }
        if (chosen.isEmpty()) return
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Delete permanently?")
            .setMessage("Permanently delete ${chosen.size} item(s)? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                exitSelection()
                ioPool.execute {
                    chosen.forEach { TrashStore.deleteForever(this, it) }
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        reload()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmEmpty() {
        if (items.isEmpty()) return
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Empty trash?")
            .setMessage("Permanently delete ${items.size} item(s)?")
            .setPositiveButton("Empty") { _, _ ->
                ioPool.execute {
                    TrashStore.emptyAll(this)
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        reload()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class TrashAdapter : RecyclerView.Adapter<TrashAdapter.Holder>() {
        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int): Long = items[position].file.name.hashCode().toLong()

        inner class Holder(
            val root: FrameLayout,
            val image: ImageView,
            val daysBadge: TextView,
            val badge: TextView,
            val scrim: View,
            val check: TextView
        ) : RecyclerView.ViewHolder(root)

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val dp = parent.context.resources.displayMetrics.density
            val root = FrameLayout(parent.context).apply {
                setBackgroundColor(Color.parseColor("#0D0D0D"))
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    tileSizePx
                )
            }
            val image = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            root.addView(image)

            val daysBadge = TextView(parent.context).apply {
                setTextColor(Color.parseColor("#E4E4E7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (5 * dp).toInt(), (2 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(160, 0, 0, 0))
                    cornerRadius = 5 * dp
                }
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.START
                ).apply {
                    val m = (5 * dp).toInt()
                    setMargins(m, m, m, m)
                }
            }
            root.addView(daysBadge)

            val badge = TextView(parent.context).apply {
                text = "VIDEO"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                setPadding((5 * dp).toInt(), (2 * dp).toInt(), (5 * dp).toInt(), (2 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(Color.argb(160, 0, 0, 0))
                    cornerRadius = 5 * dp
                }
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    val m = (5 * dp).toInt()
                    setMargins(m, m, m, m)
                }
            }
            root.addView(badge)

            val scrim = View(parent.context).apply {
                setBackgroundColor(Color.argb(95, 0, 0, 0))
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            root.addView(scrim)

            val check = TextView(parent.context).apply {
                text = "✓"
                setTextColor(Color.BLACK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                visibility = View.GONE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#38BDF8"))
                }
                val s = (22 * dp).toInt()
                layoutParams = FrameLayout.LayoutParams(s, s, Gravity.TOP or Gravity.END).apply {
                    val m = (6 * dp).toInt()
                    setMargins(m, m, m, m)
                }
            }
            root.addView(check)

            return Holder(root, image, daysBadge, badge, scrim, check).also { holder ->
                root.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    if (selectionMode) toggleSelect(pos) else showPreview(pos)
                }
                root.setOnLongClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                    root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (!selectionMode) selectionMode = true
                    toggleSelect(pos)
                    true
                }
            }
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val lp = holder.root.layoutParams
            if (lp != null && lp.height != tileSizePx) {
                lp.height = tileSizePx
                holder.root.layoutParams = lp
            }
            val days = TrashStore.daysLeft(item)
            holder.daysBadge.text = if (days <= 0) "<1d" else "${days}d"
            holder.badge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            val isSel = selectionMode && selected.contains(item.file.name)
            holder.scrim.visibility = if (isSel) View.VISIBLE else View.GONE
            holder.check.visibility = if (isSel) View.VISIBLE else View.GONE

            loader.loadFileThumb(holder.image, item.file, item.isVideo, tileSizePx)
        }

        override fun onViewRecycled(holder: Holder) {
            loader.cancel(holder.image)
            holder.image.setImageBitmap(null)
        }
    }
}
