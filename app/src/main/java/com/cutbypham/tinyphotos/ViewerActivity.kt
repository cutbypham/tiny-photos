package com.cutbypham.tinyphotos

import android.app.Activity
import android.content.Intent
import android.graphics.Color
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
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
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
    private lateinit var undoBar: LinearLayout
    private lateinit var pagerAdapter: PagerAdapter
    private var activeVideoView: VideoView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var pendingTrashItem: MediaItem? = null
    private var pendingTrashIndex = -1
    private val commitTrashRunnable = Runnable { commitPendingTrash() }

    private var items: MutableList<MediaItem> = mutableListOf()
    private var currentIndex = 0
    private var chromeVisible = true
    private var pendingDeleteIndex = -1

    private val dateFmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)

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

        topBar.addView(makeActionChip("Share", dp) { shareCurrent() })
        topBar.addView(makeActionChip("Delete", dp) { deleteCurrent() }.apply {
            setTextColor(Color.parseColor("#FF6B6B"))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = (6 * dp).toInt()
            layoutParams = lp
        })

        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Floating 4-second Undo pill
        undoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 28, 28, 30))
                cornerRadius = 999f
            }
            addView(TextView(this@ViewerActivity).apply {
                text = "Moved to trash"
                setTextColor(Color.parseColor("#E5E5E5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
            addView(TextView(this@ViewerActivity).apply {
                text = "Undo"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding((14 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
                setOnClickListener { undoPendingTrash() }
            })
        }
        root.addView(undoBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = (42 * dp).toInt() })

        root.setOnApplyWindowInsetsListener { _, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.statusBars()).top
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetTop
            }
            topBar.setPadding((10 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            insets
        }

        setContentView(root)
        recycler.scrollToPosition(currentIndex)
        updateHeader()
    }

    override fun onPause() {
        activeVideoView?.pause()
        commitPendingTrash()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(commitTrashRunnable)
        commitPendingTrash()
        stopActiveVideo()
        loader.shutdown()
        super.onDestroy()
    }

    private fun stopActiveVideo() {
        activeVideoView?.let { v ->
            try {
                v.stopPlayback()
            } catch (_: Throwable) {}
            v.visibility = View.GONE
        }
        activeVideoView = null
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
        chromeVisible = !chromeVisible
        topBar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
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
        holder.videoView.visibility = View.VISIBLE
        val controller = MediaController(this).apply {
            setAnchorView(holder.container)
        }
        holder.videoView.setMediaController(controller)
        holder.videoView.setVideoURI(item.uri)
        holder.videoView.setOnPreparedListener { mp ->
            mp.isLooping = false
            holder.videoView.start()
        }
        holder.videoView.setOnCompletionListener {
            holder.playBadge.visibility = View.VISIBLE
        }
        holder.videoView.setOnErrorListener { _, _, _ ->
            holder.videoView.visibility = View.GONE
            holder.playBadge.visibility = View.VISIBLE
            Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
            true
        }
        activeVideoView = holder.videoView
    }

    private fun deleteCurrent() {
        val item = items.getOrNull(currentIndex) ?: return

        // Fast Undo pill + 7-day .tiny_trash folder when All Files Access is granted
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            commitPendingTrash()
            stopActiveVideo()
            pendingTrashItem = item
            pendingTrashIndex = currentIndex
            items.removeAt(currentIndex)
            MediaStoreRepo.items = items.toList()
            pagerAdapter.notifyItemRemoved(currentIndex)
            if (items.isNotEmpty()) {
                currentIndex = currentIndex.coerceAtMost(items.lastIndex)
                updateHeader()
            } else {
                infoText.text = ""
                pathText.text = ""
            }
            undoBar.visibility = View.VISIBLE
            handler.removeCallbacks(commitTrashRunnable)
            handler.postDelayed(commitTrashRunnable, 4000L)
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

    private fun undoPendingTrash() {
        val item = pendingTrashItem ?: return
        val idx = pendingTrashIndex.coerceIn(0, items.size)
        handler.removeCallbacks(commitTrashRunnable)
        pendingTrashItem = null
        pendingTrashIndex = -1
        undoBar.visibility = View.GONE

        items.add(idx, item)
        MediaStoreRepo.items = items.toList()
        pagerAdapter.notifyItemInserted(idx)
        currentIndex = idx
        recycler.scrollToPosition(idx)
        updateHeader()
    }

    private fun commitPendingTrash() {
        val item = pendingTrashItem ?: return
        handler.removeCallbacks(commitTrashRunnable)
        pendingTrashItem = null
        pendingTrashIndex = -1
        undoBar.visibility = View.GONE

        moveToTinyTrash(item)
        if (items.isEmpty() && !isFinishing && !isDestroyed) {
            finish()
        }
    }

    private fun moveToTinyTrash(item: MediaItem) {
        try {
            val src = if (item.filePath.isNotEmpty()) File(item.filePath) else null
            if (src != null && src.exists()) {
                val trashDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                    ".tiny_trash"
                )
                if (!trashDir.exists()) trashDir.mkdirs()
                val dest = File(trashDir, "${System.currentTimeMillis()}_${src.name}")
                val moved = src.renameTo(dest)
                if (moved) {
                    dest.setLastModified(System.currentTimeMillis())
                } else {
                    src.delete()
                }
            }
            try {
                contentResolver.delete(item.uri, null, null)
            } catch (_: Throwable) {}
        } catch (_: Throwable) {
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
            val videoView: VideoView,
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
            }
            container.addView(image)

            val videoView = VideoView(parent.context).apply {
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            }
            container.addView(videoView)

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

            return PageHolder(container, image, videoView, playBadge)
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val item = items[position]
            val maxDim = maxOf(
                resources.displayMetrics.widthPixels,
                resources.displayMetrics.heightPixels
            ).coerceAtMost(2048)

            holder.image.resetZoom()
            holder.videoView.visibility = View.GONE
            try { holder.videoView.stopPlayback() } catch (_: Throwable) {}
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
            if (activeVideoView === holder.videoView) activeVideoView = null
            try { holder.videoView.stopPlayback() } catch (_: Throwable) {}
            holder.videoView.visibility = View.GONE
            loader.cancel(holder.image)
            holder.image.setImageBitmap(null)
        }
    }

    companion object {
        private const val REQ_DELETE = 202
    }
}
