package com.cutbypham.tinyphotos

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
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
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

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
    private lateinit var videoControlsWrap: FrameLayout
    private lateinit var videoControlsBar: LinearLayout
    private lateinit var playPauseBtn: TextView
    private lateinit var posTimeText: TextView
    private lateinit var durTimeText: TextView
    private lateinit var videoSeekBar: SeekBar
    private lateinit var muteBtn: TextView
    private lateinit var speedPill: TextView
    private lateinit var undoPill: LinearLayout
    private lateinit var undoLabel: TextView

    private val ioPool = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activePlayer: MediaPlayer? = null
    private var activeSurface: Surface? = null
    private var activeHolder: PagerAdapter.PageHolder? = null
    private var activeVideoItem: MediaItem? = null
    private var activeVideoW = 0
    private var activeVideoH = 0
    private var isFastForwarding = false
    private var isUserSeeking = false
    private var lastSeekDispatchMs = 0L
    private var isMuted = false
    private var sheetVisible = false
    private var backCallback: OnBackInvokedCallback? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var lastTrashedItem: TrashedItem? = null
    private var lastTrashedMedia: MediaItem? = null
    private var lastTrashedIndex: Int = -1

    private val progressRunnable = object : Runnable {
        override fun run() {
            val mp = activePlayer
            if (mp != null && !isUserSeeking) {
                try {
                    val pos = mp.currentPosition.coerceAtLeast(0)
                    videoSeekBar.progress = pos
                    posTimeText.text = formatDurationMs(pos.toLong())
                } catch (_: Throwable) {}
            }
            if (activePlayer != null) {
                mainHandler.postDelayed(this, 200L)
            }
        }
    }

    private val autoHideControlsRunnable = Runnable {
        val mp = activePlayer
        val playing = try { mp?.isPlaying == true } catch (_: Throwable) { false }
        if (playing && chromeVisible && !sheetVisible && !isUserSeeking) {
            chromeVisible = false
            topBar.visibility = View.GONE
            videoControlsWrap.visibility = View.GONE
            setSystemBarsVisible(false)
        }
    }

    private val hideUndoRunnable = Runnable {
        undoPill.animate().alpha(0f).setDuration(220).withEndAction {
            undoPill.visibility = View.GONE
            lastTrashedItem = null
            lastTrashedMedia = null
            lastTrashedIndex = -1
        }.start()
    }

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
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        loader = ThumbLoader.get(this)

        val externalUri = if (
            intent.action == Intent.ACTION_VIEW ||
            intent.action == "com.android.camera.action.REVIEW" ||
            intent.action == "android.provider.action.REVIEW"
        ) intent.data else null

        if (externalUri != null) {
            val initial = MediaStoreRepo.querySingle(contentResolver, externalUri) ?: run {
                val mime = intent.type ?: contentResolver.getType(externalUri) ?: "image/*"
                val isVideo = mime.startsWith("video/")
                MediaItem(
                    id = System.currentTimeMillis(),
                    uri = externalUri,
                    mimeType = mime,
                    isVideo = isVideo,
                    dateTakenMs = System.currentTimeMillis(),
                    width = 0,
                    height = 0,
                    durationMs = 0L,
                    folderPath = "",
                    filePath = ""
                )
            }
            items = mutableListOf(initial)
            currentIndex = 0

            ioPool.execute {
                val all = try { MediaStoreRepo.queryAll(contentResolver) } catch (_: Throwable) { emptyList() }
                val matchIdx = all.indexOfFirst {
                    it.uri == externalUri ||
                        (externalUri.authority == MediaStore.AUTHORITY &&
                            it.id.toString() == externalUri.lastPathSegment) ||
                        (initial.filePath.isNotEmpty() && it.filePath == initial.filePath)
                }
                if (matchIdx >= 0 && all.size > 1) {
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        val before = all.subList(0, matchIdx)
                        val after = all.subList(matchIdx + 1, all.size)
                        val oldPos = currentIndex
                        items[oldPos] = all[matchIdx]
                        if (after.isNotEmpty()) {
                            items.addAll(oldPos + 1, after)
                            pagerAdapter.notifyItemRangeInserted(oldPos + 1, after.size)
                        }
                        if (before.isNotEmpty()) {
                            items.addAll(0, before)
                            currentIndex = matchIdx
                            pagerAdapter.notifyItemRangeInserted(0, before.size)
                        }
                        updateHeader()
                        if (sheetVisible) updateDetailSheet()
                        preloadNeighbors(currentIndex)
                    }
                }
            }
        } else {
            items = MediaStoreRepo.items.toMutableList()
            if (items.isEmpty()) {
                finish()
                return
            }
            currentIndex = intent.getIntExtra("index", 0).coerceIn(0, items.lastIndex)
        }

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
                        if (pos != currentIndex) {
                            stopActiveVideo()
                            pauseGifAt(currentIndex)
                        }
                        currentIndex = pos
                        resumeGifAt(currentIndex)
                        updateHeader()
                        if (sheetVisible) updateDetailSheet()
                        preloadNeighbors(currentIndex)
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
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            setOnClickListener { showSheet() }
        })

        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // 2x fast-forward pill
        speedPill = TextView(this).apply {
            text = "2×"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(230, 229, 229, 229))
                cornerRadius = 999f
            }
            visibility = View.GONE
        }
        root.addView(speedPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { topMargin = (64 * dp).toInt() })

        // Floating OLED video playback controls bar
        videoControlsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 18, 18, 20))
                cornerRadius = 999f
            }

            playPauseBtn = TextView(this@ViewerActivity).apply {
                text = "⏸"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                gravity = Gravity.CENTER
                val s = (36 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
                setOnClickListener {
                    val mp = activePlayer ?: return@setOnClickListener
                    try {
                        if (mp.isPlaying) {
                            mp.pause()
                            text = "▶"
                            setKeepScreenOn(false)
                            abandonAudioFocus()
                            cancelAutoHide()
                        } else {
                            activeHolder?.playBadge?.visibility = View.GONE
                            requestAudioFocus()
                            mp.start()
                            text = "⏸"
                            setKeepScreenOn(true)
                            scheduleAutoHide()
                        }
                    } catch (_: Throwable) {}
                }
            }
            addView(playPauseBtn)

            posTimeText = TextView(this@ViewerActivity).apply {
                text = "0:00"
                setTextColor(Color.parseColor("#E5E5E5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            }
            addView(posTimeText)

            videoSeekBar = SeekBar(this@ViewerActivity).apply {
                progressTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
                thumbTintList = ColorStateList.valueOf(Color.parseColor("#38BDF8"))
                progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#3F3F46"))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(sb: SeekBar) {
                        isUserSeeking = true
                        cancelAutoHide()
                    }
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            posTimeText.text = formatDurationMs(progress.toLong())
                            val now = System.currentTimeMillis()
                            if (now - lastSeekDispatchMs >= 100L) {
                                lastSeekDispatchMs = now
                                try { activePlayer?.seekTo(progress) } catch (_: Throwable) {}
                            }
                        }
                    }
                    override fun onStopTrackingTouch(sb: SeekBar) {
                        isUserSeeking = false
                        try {
                            activePlayer?.seekTo(sb.progress.toLong(), MediaPlayer.SEEK_CLOSEST)
                        } catch (_: Throwable) {
                            try { activePlayer?.seekTo(sb.progress) } catch (_: Throwable) {}
                        }
                        scheduleAutoHide()
                    }
                })
            }
            addView(videoSeekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            durTimeText = TextView(this@ViewerActivity).apply {
                text = "0:00"
                setTextColor(Color.parseColor("#9CA3AF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding((4 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            }
            addView(durTimeText)

            muteBtn = TextView(this@ViewerActivity).apply {
                text = "🔊"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                val s = (34 * dp).toInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
                setOnClickListener {
                    isMuted = !isMuted
                    val v = if (isMuted) 0f else 1f
                    try { activePlayer?.setVolume(v, v) } catch (_: Throwable) {}
                    text = if (isMuted) "🔇" else "🔊"
                    scheduleAutoHide()
                }
            }
            addView(muteBtn)
        }
        videoControlsWrap = FrameLayout(this).apply {
            visibility = View.GONE
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), (16 * dp).toInt())
            addView(videoControlsBar, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        root.addView(videoControlsWrap, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        // Undo trash pill
        undoPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            alpha = 0f
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 24, 24, 27))
                setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#3F3F46"))
                cornerRadius = 999f
            }
            undoLabel = TextView(this@ViewerActivity).apply {
                text = "Moved to trash"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            addView(undoLabel)
            addView(TextView(this@ViewerActivity).apply {
                text = "Undo"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding((12 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                setOnClickListener { undoLastTrash() }
            })
        }
        root.addView(undoPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = (24 * dp).toInt() })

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
            actionsRow.addView(makeActionChip("Open with", dp) {
                hideSheet()
                openWithExternal()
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
            addView(actionsRow)

            detailText = TextView(this@ViewerActivity).apply {
                setTextColor(Color.parseColor("#D4D4D8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setLineSpacing(4 * dp, 1f)
                setPadding(0, (14 * dp).toInt(), 0, 0)
                setOnClickListener { copyCurrentPath() }
            }
            addView(detailText)
        }
        // Allow swiping down directly on the details sheet to close it
        var sheetDownY = 0f
        detailSheet.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sheetDownY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (ev.rawY - sheetDownY).coerceAtLeast(0f)
                    v.translationY = dy
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = (ev.rawY - sheetDownY).coerceAtLeast(0f)
                    if (dy >= 36f * dp) {
                        v.translationY = 0f
                        hideSheet()
                    } else {
                        v.animate().translationY(0f).setDuration(140L).start()
                    }
                    true
                }
                else -> false
            }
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
            (speedPill.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = top + (56 * dp).toInt()
                speedPill.layoutParams = this
            }
            videoControlsWrap.setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), bottom + (16 * dp).toInt())
            detailSheet.setPadding((18 * dp).toInt(), (16 * dp).toInt(), (18 * dp).toInt(), bottom + (18 * dp).toInt())
            (undoPill.layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = bottom + (18 * dp).toInt()
                undoPill.layoutParams = this
            }
            insets
        }

        setContentView(root)
        recycler.scrollToPosition(currentIndex)
        updateHeader()
        preloadNeighbors(currentIndex)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val holder = activeHolder
        if (holder != null && activeVideoW > 0 && activeVideoH > 0) {
            holder.container.post {
                layoutTextureForVideo(holder, activeVideoW, activeVideoH)
                holder.resetVideoTransform()
            }
        }
        rootView.requestApplyInsets()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        loader.trimMemory(level)
    }

    override fun onPause() {
        cancelAutoHide()
        resetPlaybackSpeed()
        try {
            if (activePlayer?.isPlaying == true) {
                activePlayer?.pause()
                playPauseBtn.text = "▶"
            }
        } catch (_: Throwable) {}
        setKeepScreenOn(false)
        abandonAudioFocus()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(progressRunnable)
        mainHandler.removeCallbacks(autoHideControlsRunnable)
        mainHandler.removeCallbacks(hideUndoRunnable)
        unregisterBackCallback()
        stopActiveVideo()
        pauseGifAt(currentIndex)
        ioPool.shutdownNow()
        super.onDestroy()
    }

    private fun maxDecodeDim(): Int = maxOf(
        resources.displayMetrics.widthPixels,
        resources.displayMetrics.heightPixels
    ).coerceAtMost(2048)

    private fun preloadNeighbors(index: Int) {
        val maxDim = maxDecodeDim()
        items.getOrNull(index - 1)?.let { loader.preloadFull(it, maxDim) }
        items.getOrNull(index + 1)?.let { loader.preloadFull(it, maxDim) }
    }

    private fun pauseGifAt(pos: Int) {
        val h = recycler.findViewHolderForAdapterPosition(pos) as? PagerAdapter.PageHolder ?: return
        h.image.stopAnimationIfAny()
    }

    private fun resumeGifAt(pos: Int) {
        val h = recycler.findViewHolderForAdapterPosition(pos) as? PagerAdapter.PageHolder ?: return
        val d = h.image.drawable
        if (d is AnimatedImageDrawable && !d.isRunning) {
            try { d.start() } catch (_: Throwable) {}
        }
    }

    private fun setKeepScreenOn(on: Boolean) {
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        try {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        } catch (_: Throwable) {}
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        val req = audioFocusRequest ?: return
        try { am.abandonAudioFocusRequest(req) } catch (_: Throwable) {}
    }

    private fun setSystemBarsVisible(visible: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val ctrl = window.insetsController ?: return
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (visible) {
                ctrl.show(WindowInsets.Type.systemBars())
            } else {
                ctrl.hide(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (visible) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
        }
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(autoHideControlsRunnable)
        val playing = try { activePlayer?.isPlaying == true } catch (_: Throwable) { false }
        if (playing && chromeVisible && !sheetVisible) {
            mainHandler.postDelayed(autoHideControlsRunnable, 3000L)
        }
    }

    private fun cancelAutoHide() {
        mainHandler.removeCallbacks(autoHideControlsRunnable)
    }

    private fun setFastForward(active: Boolean) {
        val mp = activePlayer ?: return
        if (isFastForwarding == active) return
        try {
            val params: PlaybackParams = mp.playbackParams ?: PlaybackParams()
            params.speed = if (active) 2.0f else 1.0f
            mp.playbackParams = params
            isFastForwarding = active
            speedPill.visibility = if (active) View.VISIBLE else View.GONE
        } catch (_: Throwable) {
            isFastForwarding = false
            speedPill.visibility = View.GONE
        }
    }

    private fun resetPlaybackSpeed() {
        if (isFastForwarding) setFastForward(false)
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
        mainHandler.removeCallbacks(progressRunnable)
        cancelAutoHide()
        resetPlaybackSpeed()
        setKeepScreenOn(false)
        abandonAudioFocus()
        try { activePlayer?.stop() } catch (_: Throwable) {}
        try { activePlayer?.release() } catch (_: Throwable) {}
        activePlayer = null
        try { activeSurface?.release() } catch (_: Throwable) {}
        activeSurface = null
        activeVideoW = 0
        activeVideoH = 0
        val prevItem = activeVideoItem
        activeVideoItem = null
        activeHolder?.let { h ->
            h.image.visibility = View.VISIBLE
            h.resetVideoTransform()
            h.textureView.visibility = View.GONE
            h.videoTouchLayer.visibility = View.GONE
            if (prevItem != null && prevItem.isVideo) {
                h.playBadge.visibility = View.VISIBLE
                h.playBadge.setOnClickListener { playInlineVideo(h, prevItem) }
            }
        }
        activeHolder = null
        videoControlsWrap.visibility = View.GONE
        videoControlsWrap.alpha = 1f
    }

    private fun layoutTextureForVideo(holder: PagerAdapter.PageHolder, vw: Int, vh: Int) {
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

    private fun formatDurationMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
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
        videoControlsWrap.visibility = if (chromeVisible && activePlayer != null) View.VISIBLE else View.GONE
        setSystemBarsVisible(chromeVisible)
        if (chromeVisible) scheduleAutoHide() else cancelAutoHide()
    }

    private fun showSheet() {
        sheetVisible = true
        registerBackCallback()
        cancelAutoHide()
        videoControlsWrap.visibility = View.GONE
        detailSheet.translationY = 0f
        updateDetailSheet()
        detailSheet.visibility = View.VISIBLE
    }

    private fun updateDetailSheet() {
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
            if (item.filePath.isNotEmpty()) append("\n(Tap to copy path)")
        }
        drawActionBtn.visibility = if (item.isVideo) View.GONE else View.VISIBLE
    }

    private fun copyCurrentPath() {
        val path = items.getOrNull(currentIndex)?.filePath.orEmpty()
        if (path.isEmpty()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("path", path))
        Toast.makeText(this, "Copied path", Toast.LENGTH_SHORT).show()
    }

    private fun hideSheet() {
        sheetVisible = false
        unregisterBackCallback()
        detailSheet.visibility = View.GONE
        if (chromeVisible && activePlayer != null) {
            videoControlsWrap.visibility = View.VISIBLE
            scheduleAutoHide()
        }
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

    private fun openWithExternal() {
        val item = items.getOrNull(currentIndex) ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Throwable) {
            Toast.makeText(this, "No app found", Toast.LENGTH_SHORT).show()
        }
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
        val prefix = if (items.size > 1) "${currentIndex + 1}/${items.size} · " else ""
        infoText.text = "$prefix$dateStr$res"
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
        holder.resetVideoTransform()
        holder.playBadge.visibility = View.GONE
        holder.textureView.visibility = View.VISIBLE
        holder.videoTouchLayer.visibility = View.VISIBLE
        activeHolder = holder
        activeVideoItem = item
        isMuted = false
        muteBtn.text = "🔊"

        fun startWithSurface(st: SurfaceTexture) {
            val mp = MediaPlayer()
            val surface = Surface(st)
            try {
                mp.setSurface(surface)
                mp.setDataSource(this, item.uri)
                mp.setOnVideoSizeChangedListener { player, vw, vh ->
                    if (activePlayer !== player) return@setOnVideoSizeChangedListener
                    activeVideoW = vw
                    activeVideoH = vh
                    layoutTextureForVideo(holder, vw, vh)
                }
                mp.setOnPreparedListener { player ->
                    if (activePlayer !== player || isFinishing || isDestroyed) {
                        try { player.release() } catch (_: Throwable) {}
                        return@setOnPreparedListener
                    }
                    try {
                        holder.image.visibility = View.INVISIBLE
                        val dur = player.duration.coerceAtLeast(0)
                        videoSeekBar.max = dur.coerceAtLeast(1)
                        videoSeekBar.progress = 0
                        posTimeText.text = formatDurationMs(0L)
                        durTimeText.text = formatDurationMs(dur.toLong())
                        playPauseBtn.text = "⏸"
                        videoControlsWrap.alpha = 1f
                        if (chromeVisible && !sheetVisible) {
                            videoControlsWrap.visibility = View.VISIBLE
                        }
                        requestAudioFocus()
                        setKeepScreenOn(true)
                        player.start()
                        mainHandler.removeCallbacks(progressRunnable)
                        mainHandler.post(progressRunnable)
                        scheduleAutoHide()
                    } catch (_: Throwable) {
                        stopActiveVideo()
                    }
                }
                mp.setOnCompletionListener { player ->
                    if (activePlayer !== player) return@setOnCompletionListener
                    cancelAutoHide()
                    resetPlaybackSpeed()
                    setKeepScreenOn(false)
                    abandonAudioFocus()
                    playPauseBtn.text = "▶"
                    videoSeekBar.progress = videoSeekBar.max
                    posTimeText.text = durTimeText.text
                    holder.playBadge.visibility = View.VISIBLE
                    holder.playBadge.setOnClickListener {
                        try {
                            player.seekTo(0)
                            requestAudioFocus()
                            setKeepScreenOn(true)
                            player.start()
                            playPauseBtn.text = "⏸"
                            holder.playBadge.visibility = View.GONE
                            scheduleAutoHide()
                        } catch (_: Throwable) {}
                    }
                }
                mp.setOnErrorListener { player, _, _ ->
                    if (activePlayer === player) {
                        stopActiveVideo()
                        Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                mp.prepareAsync()
                activePlayer = mp
                activeSurface = surface
            } catch (_: Throwable) {
                try { mp.release() } catch (_: Throwable) {}
                try { surface.release() } catch (_: Throwable) {}
                stopActiveVideo()
                Toast.makeText(this, "Cannot play this video format", Toast.LENGTH_SHORT).show()
            }
        }

        if (holder.textureView.isAvailable && holder.textureView.surfaceTexture != null) {
            startWithSurface(holder.textureView.surfaceTexture!!)
        } else {
            holder.textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
                    if (activeHolder === holder && activePlayer == null) {
                        startWithSurface(surface)
                    }
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun showUndoTrashPill(trashed: TrashedItem, originalItem: MediaItem, originalIdx: Int) {
        lastTrashedItem = trashed
        lastTrashedMedia = originalItem
        lastTrashedIndex = originalIdx
        undoLabel.text = "Moved to trash"
        undoPill.animate().cancel()
        undoPill.visibility = View.VISIBLE
        undoPill.alpha = 1f
        mainHandler.removeCallbacks(hideUndoRunnable)
        mainHandler.postDelayed(hideUndoRunnable, 4000L)
    }

    private fun undoLastTrash() {
        val trashed = lastTrashedItem ?: return
        val media = lastTrashedMedia ?: return
        val idx = lastTrashedIndex.coerceIn(0, items.size)
        lastTrashedItem = null
        lastTrashedMedia = null
        lastTrashedIndex = -1
        mainHandler.removeCallbacks(hideUndoRunnable)
        undoPill.visibility = View.GONE
        ioPool.execute {
            val ok = TrashStore.restore(this, trashed)
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                if (ok) {
                    items.add(idx, media)
                    MediaStoreRepo.items = items.toList()
                    pagerAdapter.notifyItemInserted(idx)
                    currentIndex = idx
                    recycler.scrollToPosition(idx)
                    updateHeader()
                    Toast.makeText(this, "Restored", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Could not restore", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun deleteCurrent() {
        val delIdx = currentIndex
        val item = items.getOrNull(delIdx) ?: return

        // Move straight to 7-day auto-cleaning .tiny_trash folder when All Files Access is granted
        if (TrashStore.canDirectTrash() && item.filePath.isNotEmpty()) {
            stopActiveVideo()
            ioPool.execute {
                val trashed = TrashStore.moveToTrash(this, item)
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (trashed == null) {
                        Toast.makeText(this, "Could not move to trash", Toast.LENGTH_SHORT).show()
                    } else {
                        val hasMore = items.size > 1
                        onItemDeleted(delIdx)
                        if (hasMore) {
                            showUndoTrashPill(trashed, item, delIdx)
                        }
                    }
                }
            }
            return
        }

        if (item.uri.authority != MediaStore.AUTHORITY) {
            Toast.makeText(this, "Could not delete", Toast.LENGTH_SHORT).show()
            return
        }

        pendingDeleteIndex = delIdx
        if (Build.VERSION.SDK_INT >= 30) {
            val pi = MediaStore.createDeleteRequest(contentResolver, listOf(item.uri))
            startIntentSenderForResult(pi.intentSender, REQ_DELETE, null, 0, 0, 0)
        } else {
            try {
                if (contentResolver.delete(item.uri, null, null) > 0) {
                    MediaStoreRepo.dirty = true
                    stopActiveVideo()
                    onItemDeleted(pendingDeleteIndex)
                } else {
                    Toast.makeText(this, "Could not delete", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Throwable) {
                Toast.makeText(this, "Could not delete", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_DELETE && resultCode == RESULT_OK) {
            MediaStoreRepo.dirty = true
            stopActiveVideo()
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
        if (sheetVisible) updateDetailSheet()
    }

    private inner class PagerAdapter : RecyclerView.Adapter<PagerAdapter.PageHolder>() {
        inner class PageHolder(
            val container: FrameLayout,
            val image: ZoomableImageView,
            val textureView: TextureView,
            val videoTouchLayer: View,
            val playBadge: TextView
        ) : RecyclerView.ViewHolder(container) {
            var videoScale = 1f
            var videoTx = 0f
            var videoTy = 0f

            fun resetVideoTransform() {
                videoScale = 1f
                videoTx = 0f
                videoTy = 0f
                textureView.scaleX = 1f
                textureView.scaleY = 1f
                textureView.translationX = 0f
                textureView.translationY = 0f
            }
        }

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

            // Visual video surface only — never receives touch directly
            val textureView = TextureView(parent.context).apply {
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                )
            }
            container.addView(textureView)

            // Untransformed full-screen touch layer so pinch-zoom coordinates never oscillate
            val videoTouchLayer = View(parent.context).apply {
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            container.addView(videoTouchLayer)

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

            val holder = PageHolder(container, image, textureView, videoTouchLayer, playBadge)

            val touchSlop = ViewConfiguration.get(parent.context).scaledTouchSlop
            val dismissPx = 52f * dp
            val swipeUpPx = 44f * dp
            val hitRect = Rect()
            var downX = 0f
            var downY = 0f
            var lastX = 0f
            var lastY = 0f
            var swipingDown = false
            var swipingUp = false
            var dismissTicked = false

            fun applyTransform() {
                val tw = if (textureView.width > 0) textureView.width.toFloat() else container.width.toFloat()
                val th = if (textureView.height > 0) textureView.height.toFloat() else container.height.toFloat()
                val maxTx = maxOf(0f, (tw * holder.videoScale - container.width) * 0.5f)
                val maxTy = maxOf(0f, (th * holder.videoScale - container.height) * 0.5f)
                holder.videoTx = holder.videoTx.coerceIn(-maxTx, maxTx)
                holder.videoTy = holder.videoTy.coerceIn(-maxTy, maxTy)
                textureView.scaleX = holder.videoScale
                textureView.scaleY = holder.videoScale
                textureView.translationX = holder.videoTx
                textureView.translationY = holder.videoTy
            }

            val scaleDetector = ScaleGestureDetector(
                parent.context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                        textureView.animate().cancel()
                        return true
                    }

                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        val prev = holder.videoScale
                        val next = (prev * detector.scaleFactor).coerceIn(1f, 4f)
                        val ratio = next / prev
                        val cx = videoTouchLayer.width * 0.5f
                        val cy = videoTouchLayer.height * 0.5f
                        holder.videoTx = (holder.videoTx - (detector.focusX - cx)) * ratio + (detector.focusX - cx)
                        holder.videoTy = (holder.videoTy - (detector.focusY - cy)) * ratio + (detector.focusY - cy)
                        holder.videoScale = next
                        applyTransform()
                        return true
                    }
                }
            )

            val gestureDetector = GestureDetector(
                parent.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        val mp = activePlayer
                        textureView.getHitRect(hitRect)
                        val insideVideo = hitRect.contains(e.x.toInt(), e.y.toInt())
                        if (mp != null && activeHolder === holder && insideVideo) {
                            try {
                                if (mp.isPlaying) {
                                    mp.pause()
                                    playPauseBtn.text = "▶"
                                    setKeepScreenOn(false)
                                    abandonAudioFocus()
                                    cancelAutoHide()
                                    holder.playBadge.visibility = View.VISIBLE
                                    holder.playBadge.setOnClickListener {
                                        try {
                                            requestAudioFocus()
                                            setKeepScreenOn(true)
                                            mp.start()
                                            playPauseBtn.text = "⏸"
                                            holder.playBadge.visibility = View.GONE
                                            scheduleAutoHide()
                                        } catch (_: Throwable) {}
                                    }
                                } else {
                                    requestAudioFocus()
                                    setKeepScreenOn(true)
                                    mp.start()
                                    playPauseBtn.text = "⏸"
                                    holder.playBadge.visibility = View.GONE
                                    scheduleAutoHide()
                                }
                                return true
                            } catch (_: Throwable) {}
                        }
                        toggleChrome()
                        return true
                    }

                    override fun onLongPress(e: MotionEvent) {
                        val mp = activePlayer
                        if (mp != null && activeHolder === holder && !swipingDown && !swipingUp && !scaleDetector.isInProgress) {
                            val playing = try { mp.isPlaying } catch (_: Throwable) { false }
                            if (playing) {
                                videoTouchLayer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                setFastForward(true)
                            }
                        }
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        textureView.animate().cancel()
                        if (holder.videoScale > 1.05f) {
                            holder.videoScale = 1f
                            holder.videoTx = 0f
                            holder.videoTy = 0f
                            textureView.animate()
                                .scaleX(1f).scaleY(1f)
                                .translationX(0f).translationY(0f)
                                .setDuration(160).start()
                        } else {
                            val prev = holder.videoScale
                            val next = 2.5f
                            val ratio = next / prev
                            val cx = videoTouchLayer.width * 0.5f
                            val cy = videoTouchLayer.height * 0.5f
                            holder.videoTx = (holder.videoTx - (e.x - cx)) * ratio + (e.x - cx)
                            holder.videoTy = (holder.videoTy - (e.y - cy)) * ratio + (e.y - cy)
                            holder.videoScale = next
                            applyTransform()
                        }
                        return true
                    }
                }
            )

            videoTouchLayer.setOnTouchListener { v, ev ->
                scaleDetector.onTouchEvent(ev)
                gestureDetector.onTouchEvent(ev)

                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.x
                        downY = ev.y
                        lastX = ev.x
                        lastY = ev.y
                        swipingDown = false
                        swipingUp = false
                        dismissTicked = false
                        v.parent?.requestDisallowInterceptTouchEvent(holder.videoScale > 1.02f)
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        resetPlaybackSpeed()
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (ev.pointerCount == 2) {
                            val newIdx = if (ev.actionIndex == 0) 1 else 0
                            lastX = ev.getX(newIdx)
                            lastY = ev.getY(newIdx)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (isFastForwarding) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (scaleDetector.isInProgress || ev.pointerCount > 1) {
                            if (swipingDown) {
                                swipingDown = false
                                textureView.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140).start()
                                rootView.setBackgroundColor(Color.BLACK)
                                topBar.alpha = 1f
                                videoControlsWrap.alpha = 1f
                            }
                            swipingUp = false
                            lastX = ev.x
                            lastY = ev.y
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (holder.videoScale > 1.02f) {
                            holder.videoTx += ev.x - lastX
                            holder.videoTy += ev.y - lastY
                            lastX = ev.x
                            lastY = ev.y
                            applyTransform()
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else {
                            val totalDx = ev.x - downX
                            val totalDy = ev.y - downY
                            if (!swipingDown && !swipingUp && abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx) * 1.35f) {
                                if (totalDy > 0f) swipingDown = true else swipingUp = true
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                            if (swipingDown) {
                                val drag = totalDy.coerceAtLeast(0f)
                                if (!dismissTicked && drag >= dismissPx) {
                                    dismissTicked = true
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                } else if (dismissTicked && drag < dismissPx) {
                                    dismissTicked = false
                                }
                                val p = (drag / (dismissPx * 2f)).coerceIn(0f, 1f)
                                textureView.translationY = drag
                                textureView.scaleX = 1f - p * 0.12f
                                textureView.scaleY = 1f - p * 0.12f
                                rootView.setBackgroundColor(Color.argb((255 * (1f - p * 0.7f)).toInt().coerceIn(60, 255), 0, 0, 0))
                                topBar.alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                                videoControlsWrap.alpha = (1f - p * 1.5f).coerceIn(0f, 1f)
                            } else if (!swipingUp) {
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isFastForwarding) {
                            resetPlaybackSpeed()
                        } else if (swipingDown) {
                            if (ev.actionMasked == MotionEvent.ACTION_UP && textureView.translationY >= dismissPx) {
                                stopActiveVideo()
                                finish()
                                @Suppress("DEPRECATION")
                                overridePendingTransition(0, android.R.anim.fade_out)
                            } else {
                                holder.videoScale = 1f
                                holder.videoTx = 0f
                                holder.videoTy = 0f
                                textureView.animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140).start()
                                rootView.setBackgroundColor(Color.BLACK)
                                topBar.alpha = 1f
                                videoControlsWrap.alpha = 1f
                            }
                            swipingDown = false
                        } else if (swipingUp && ev.actionMasked == MotionEvent.ACTION_UP && (downY - ev.y) >= swipeUpPx) {
                            showSheet()
                        }
                        swipingUp = false
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                true
            }

            return holder
        }

        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            val item = items[position]
            val maxDim = maxDecodeDim()

            holder.image.visibility = View.VISIBLE
            holder.image.resetZoom()
            holder.resetVideoTransform()
            holder.textureView.visibility = View.GONE
            holder.videoTouchLayer.visibility = View.GONE
            if (activeHolder === holder) stopActiveVideo()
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
            if (activeHolder === holder) stopActiveVideo()
            holder.textureView.visibility = View.GONE
            holder.videoTouchLayer.visibility = View.GONE
            holder.image.visibility = View.VISIBLE
            holder.image.stopAnimationIfAny()
            loader.cancel(holder.image)
            holder.image.setImageBitmap(null)
        }
    }

    companion object {
        private const val REQ_DELETE = 202
    }
}
