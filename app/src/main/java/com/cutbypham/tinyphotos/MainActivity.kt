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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONObject

class MainActivity : Activity() {

    private lateinit var loader: ThumbLoader
    private lateinit var adapter: RiverAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var layoutManager: StaggeredGridLayoutManager
    private lateinit var rootView: FrameLayout
    private lateinit var topContainer: LinearLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var clearSearchBtn: TextView
    private lateinit var trashButton: TextView
    private lateinit var header: LinearLayout
    private lateinit var folderScroll: HorizontalScrollView
    private lateinit var folderRow: LinearLayout
    private lateinit var selBar: LinearLayout
    private lateinit var selCountLabel: TextView
    private lateinit var pinchPill: TextView
    private lateinit var dateBubble: TextView
    private lateinit var scrollThumb: View
    private lateinit var emptyView: LinearLayout
    private lateinit var emptyTitle: TextView
    private lateinit var emptyButton: TextView
    private lateinit var updatePill: LinearLayout
    private lateinit var updateLabel: TextView

    private val queryPool = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val monthFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
    private val weekdayFmt = SimpleDateFormat("EEEE", Locale.getDefault())
    private val shortDateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
    private val fullDateFmt = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())
    private var visibleMedia: List<MediaItem> = emptyList()
    private val hidePinchRunnable = Runnable {
        pinchPill.animate().alpha(0f).setDuration(220).withEndAction {
            pinchPill.visibility = View.GONE
        }.start()
    }
    private val hideScrubRunnable = Runnable {
        dateBubble.animate().alpha(0f).setDuration(240).withEndAction {
            dateBubble.visibility = View.GONE
        }.start()
        scrollThumb.animate().alpha(0f).setDuration(240).start()
    }
    private val reloadDebouncedRunnable = Runnable {
        if (hasPermission()) reloadMedia()
    }
    private var lastFilterSignature: Int = 0

    private var allItems: List<MediaItem> = emptyList()
    private var activeFolder: String = FOLDER_ALL
    private var searchQuery: String = ""
    private var searchMode: Boolean = false
    private var spanCount = 3
    private var gapPx = 4
    private var pinchAccum = 1f
    private var lastPinchChangeMs = 0L
    private var isScrubbing = false
    private var lastScrubDate = ""
    private var isDragSelecting = false
    private var dragStartPos = -1
    private var dragLastPos = -1
    private var dragAutoScrollVel = 0
    private val dragPreSelected = HashSet<Long>()
    private val dragScrollRunnable = object : Runnable {
        override fun run() {
            if (!isDragSelecting || dragAutoScrollVel == 0) return
            recycler.scrollBy(0, dragAutoScrollVel)
            mainHandler.postDelayed(this, 16L)
        }
    }
    private lateinit var scaleDetector: ScaleGestureDetector
    private var backCallback: OnBackInvokedCallback? = null
    private var lastTrashCount = 0
    private var wasImeVisible = false
    private val searchBarLoc = IntArray(2)
    private val searchBarRect = Rect()

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            mainHandler.removeCallbacks(reloadDebouncedRunnable)
            mainHandler.postDelayed(reloadDebouncedRunnable, 500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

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
            isFocusable = true
            isFocusableInTouchMode = true
        }
        rootView = root

        layoutManager = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE
        }

        adapter = RiverAdapter(
            loader = loader,
            onClickMedia = { mediaIdx, _ ->
                if (adapter.selectionMode) {
                    toggleMediaSelection(mediaIdx)
                } else {
                    MediaStoreRepo.items = visibleMedia
                    val intent = Intent(this, ViewerActivity::class.java).putExtra("index", mediaIdx)
                    startActivity(intent)
                }
            },
            onLongClickMedia = { mediaIdx, adapterPos ->
                recycler.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (!adapter.selectionMode) {
                    adapter.selectionMode = true
                    registerBackCallback()
                }
                isDragSelecting = true
                dragStartPos = adapterPos
                dragLastPos = adapterPos
                dragPreSelected.clear()
                dragPreSelected.addAll(adapter.selectedIds)
                visibleMedia.getOrNull(mediaIdx)?.let { adapter.selectedIds.add(it.id) }
                updateSelectionBar()
                adapter.notifyDataSetChanged()
                recycler.parent?.requestDisallowInterceptTouchEvent(true)
            },
            onToggleDay = { mediaIds ->
                recycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val allSelected = mediaIds.isNotEmpty() && mediaIds.all { adapter.selectedIds.contains(it) }
                if (allSelected) {
                    adapter.selectedIds.removeAll(mediaIds.toSet())
                    if (adapter.selectedIds.isEmpty()) {
                        exitSelection()
                        return@RiverAdapter
                    }
                } else {
                    if (!adapter.selectionMode) {
                        adapter.selectionMode = true
                        registerBackCallback()
                    }
                    adapter.selectedIds.addAll(mediaIds)
                }
                updateSelectionBar()
                adapter.notifyDataSetChanged()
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
                    if (isDragSelecting) {
                        handleDragSelect(rv, e)
                        return true
                    }
                    scaleDetector.onTouchEvent(e)
                    return e.pointerCount >= 2 || scaleDetector.isInProgress
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                    if (isDragSelecting) {
                        handleDragSelect(rv, e)
                        return
                    }
                    scaleDetector.onTouchEvent(e)
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (!isScrubbing && kotlin.math.abs(dy) > 2) {
                        updateScrollThumbAndBubble(showBubble = false)
                    }
                }
            })
        }
        root.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Top container: always-ready search bar + Trash + folder filter pills
        topContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.BLACK, Color.BLACK, Color.argb(225, 0, 0, 0), Color.argb(0, 0, 0, 0))
            )
        }

        header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }

        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(225, 22, 22, 24))
                cornerRadius = 999f
            }
            addView(TextView(this@MainActivity).apply {
                text = "⌕"
                setTextColor(Color.parseColor("#8A8A8A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setPadding(0, 0, (7 * dp).toInt(), 0)
            })
            searchInput = EditText(this@MainActivity).apply {
                hint = "Search .mp4, gif, folder..."
                setHintTextColor(Color.parseColor("#6B7280"))
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setSingleLine(true)
                background = null
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setPadding(0, (5 * dp).toInt(), 0, (5 * dp).toInt())
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                        clearSearchFocus(hideKeyboard = true)
                        true
                    } else {
                        false
                    }
                }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        searchQuery = s?.toString()?.trim() ?: ""
                        searchMode = searchQuery.isNotEmpty()
                        clearSearchBtn.visibility = if (searchMode) View.VISIBLE else View.GONE
                        if (searchMode) registerBackCallback() else unregisterBackCallback()
                        applyFilter()
                    }
                })
            }
            addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            clearSearchBtn = TextView(this@MainActivity).apply {
                text = "×"
                setTextColor(Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                visibility = View.GONE
                setOnClickListener { closeSearch() }
            }
            addView(clearSearchBtn)
        }
        header.addView(searchBar, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        trashButton = TextView(this).apply {
            text = "Trash"
            setTextColor(Color.parseColor("#8A8A8A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
            setOnClickListener {
                startActivity(Intent(this@MainActivity, TrashActivity::class.java))
            }
        }
        header.addView(trashButton)
        topContainer.addView(header)

        // Subtle horizontal folder filter row
        folderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((12 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        folderScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            addView(folderRow)
        }
        topContainer.addView(folderScroll)

        root.addView(topContainer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // Selection mode action bar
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

        // Transient pinch column count pill
        pinchPill = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 24, 24, 27))
                cornerRadius = 999f
            }
            visibility = View.GONE
            alpha = 0f
        }
        root.addView(pinchPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))

        // Fast-scroll date bubble + right-edge thumb
        dateBubble = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(225, 24, 24, 27))
                cornerRadius = 999f
            }
            visibility = View.GONE
            alpha = 0f
        }
        root.addView(dateBubble, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply { marginEnd = (26 * dp).toInt() })

        val thumbW = (26 * dp).toInt()
        val thumbH = (44 * dp).toInt()
        scrollThumb = FrameLayout(this).apply {
            alpha = 0f
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(Color.argb(200, 228, 228, 231))
                    cornerRadius = 999f
                }
                layoutParams = FrameLayout.LayoutParams((4 * dp).toInt(), (32 * dp).toInt(), Gravity.END or Gravity.CENTER_VERTICAL).apply {
                    marginEnd = (4 * dp).toInt()
                }
            })
            setOnTouchListener { _, ev ->
                if (adapter.rows.isEmpty()) return@setOnTouchListener false
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                            lastScrubDate = ""
                            buzz(30L)
                        }
                        isScrubbing = true
                        scrollThumb.animate().cancel()
                        scrollThumb.alpha = 1f
                        val topBound = recycler.paddingTop.toFloat()
                        val botBound = (root.height - recycler.paddingBottom - thumbH).toFloat().coerceAtLeast(topBound + 1f)
                        val frac = ((ev.rawY - topBound) / (botBound - topBound)).coerceIn(0f, 1f)
                        val targetPos = (frac * (adapter.rows.size - 1)).toInt().coerceIn(0, adapter.rows.lastIndex)
                        layoutManager.scrollToPositionWithOffset(targetPos, 0)
                        updateScrollThumbAndBubble(showBubble = true, forcedPos = targetPos, forcedFrac = frac)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isScrubbing = false
                        lastScrubDate = ""
                        scheduleHideScrub()
                        true
                    }
                    else -> false
                }
            }
        }
        root.addView(scrollThumb, FrameLayout.LayoutParams(
            thumbW,
            thumbH,
            Gravity.TOP or Gravity.END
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

        // Subtle non-intrusive GitHub release update pill
        updatePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(240, 24, 24, 27))
                setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#38BDF8"))
                cornerRadius = 999f
            }
            updateLabel = TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)))
                    visibility = View.GONE
                    updatePill.visibility = View.GONE
                }
            }
            addView(updateLabel)
            addView(TextView(this@MainActivity).apply {
                text = "View"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((10 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)))
                    updatePill.visibility = View.GONE
                }
            })
            addView(TextView(this@MainActivity).apply {
                text = "×"
                setTextColor(Color.parseColor("#8A8A8A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding((6 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
                setOnClickListener { updatePill.visibility = View.GONE }
            })
        }
        root.addView(updatePill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = (24 * dp).toInt() })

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
            val imeVisible = if (Build.VERSION.SDK_INT >= 30) {
                insets.isVisible(WindowInsets.Type.ime())
            } else {
                @Suppress("DEPRECATION")
                (insets.systemWindowInsetBottom - insets.stableInsetBottom) > (100 * dp).toInt()
            }
            if (wasImeVisible && !imeVisible) {
                clearSearchFocus(hideKeyboard = false)
            }
            wasImeVisible = imeVisible
            topContainer.setPadding(0, top, 0, 0)
            header.setPadding((12 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            selBar.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            recycler.setPadding(gapPx / 2, top + (88 * dp).toInt(), gapPx / 2, bottom + (16 * dp).toInt())
            (updatePill.layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = bottom + (18 * dp).toInt()
                updatePill.layoutParams = this
            }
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
        checkForUpdate()
    }

    private fun checkForUpdate() {
        queryPool.execute {
            try {
                val url = URL("https://api.github.com/repos/cutbypham/tiny-photos/releases/latest")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "tiny-photos")
                }
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    return@execute
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val latestTag = JSONObject(body).optString("tag_name", "").trim()
                val currentVer = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
                if (latestTag.isNotEmpty() && isNewerVersion(latestTag, currentVer)) {
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        updateLabel.text = "Update $latestTag"
                        updatePill.visibility = View.VISIBLE
                    }
                }
            } catch (_: Throwable) {
                // Silently ignore when offline
            }
        }
    }

    private fun isNewerVersion(latestTag: String, currentVer: String): Boolean {
        val a = latestTag.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val b = currentVer.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    private fun enableEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        }
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback == null) {
            val cb = OnBackInvokedCallback {
                when {
                    adapter.selectionMode -> exitSelection()
                    searchMode -> closeSearch()
                }
            }
            backCallback = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                cb
            )
        }
    }

    private fun unregisterBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && !adapter.selectionMode && !searchMode) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasPermission()) reloadMedia()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(hidePinchRunnable)
        mainHandler.removeCallbacks(hideScrubRunnable)
        mainHandler.removeCallbacks(dragScrollRunnable)
        mainHandler.removeCallbacks(reloadDebouncedRunnable)
        unregisterBackCallback()
        contentResolver.unregisterContentObserver(observer)
        queryPool.shutdownNow()
        loader.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            adapter.selectionMode -> exitSelection()
            searchMode -> closeSearch()
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && searchInput.hasFocus()) {
            searchBar.getLocationOnScreen(searchBarLoc)
            searchBarRect.set(
                searchBarLoc[0],
                searchBarLoc[1],
                searchBarLoc[0] + searchBar.width,
                searchBarLoc[1] + searchBar.height
            )
            if (!searchBarRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                clearSearchFocus(hideKeyboard = true)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun clearSearchFocus(hideKeyboard: Boolean) {
        if (searchInput.hasFocus()) {
            searchInput.clearFocus()
            rootView.requestFocus()
        }
        if (hideKeyboard) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        }
    }

    private fun closeSearch() {
        searchMode = false
        searchQuery = ""
        searchInput.setText("")
        clearSearchFocus(hideKeyboard = true)
        clearSearchBtn.visibility = View.GONE
        unregisterBackCallback()
        applyFilter()
    }

    /** Returns true if query matches target via substring or ordered fuzzy subsequence. */
    private fun fuzzyMatchScore(target: String, query: String): Int {
        if (query.isEmpty()) return 1
        val t = target.lowercase(Locale.ROOT)
        val q = query.lowercase(Locale.ROOT)
        val subIdx = t.indexOf(q)
        if (subIdx >= 0) {
            return 1000 - subIdx.coerceAtMost(500)
        }
        var qi = 0
        var lastMatch = -2
        var score = 0
        for (ti in t.indices) {
            if (t[ti] == q[qi]) {
                score += if (ti == lastMatch + 1) 12 else 4
                lastMatch = ti
                qi++
                if (qi == q.length) return score
            }
        }
        return -1
    }

    private fun cleanupOldTrash() {
        queryPool.execute {
            try {
                TrashStore.cleanupOld(this)
            } catch (_: Throwable) {}
        }
    }

    private fun updateScrollThumbAndBubble(
        showBubble: Boolean,
        forcedPos: Int = -1,
        forcedFrac: Float = -1f
    ) {
        val total = adapter.rows.size
        if (total < 12) return

        val topBound = recycler.paddingTop.toFloat()
        val botBound = (recycler.height - recycler.paddingBottom - scrollThumb.height).toFloat().coerceAtLeast(topBound + 1f)
        val frac = if (forcedFrac >= 0f) {
            forcedFrac
        } else {
            val range = (recycler.computeVerticalScrollRange() - recycler.computeVerticalScrollExtent()).coerceAtLeast(1)
            (recycler.computeVerticalScrollOffset().toFloat() / range.toFloat()).coerceIn(0f, 1f)
        }
        val thumbY = topBound + frac * (botBound - topBound)
        scrollThumb.y = thumbY
        scrollThumb.animate().cancel()
        scrollThumb.alpha = 1f

        if (showBubble) {
            val topChild = recycler.getChildAt(0)
            val pos = if (topChild != null) {
                recycler.getChildAdapterPosition(topChild).coerceIn(0, adapter.rows.lastIndex)
            } else if (forcedPos >= 0) {
                forcedPos
            } else 0
            val row = adapter.rows.getOrNull(pos)
            val dateMs = when (row) {
                is RiverRow.Media -> row.item.dateTakenMs
                is RiverRow.Header -> row.dayKey
                null -> 0L
            }
            if (dateMs > 0L) {
                val label = monthFmt.format(Date(dateMs))
                if (label != lastScrubDate) {
                    if (lastScrubDate.isNotEmpty()) {
                        buzz(20L)
                    }
                    lastScrubDate = label
                }
                dateBubble.text = label
                dateBubble.y = thumbY + (scrollThumb.height - dateBubble.height) * 0.5f
                dateBubble.animate().cancel()
                dateBubble.visibility = View.VISIBLE
                dateBubble.alpha = 1f
            }
        }
        scheduleHideScrub()
    }

    @Suppress("DEPRECATION")
    private fun buzz(durationMs: Long) {
        try {
            val vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
            vibrator.vibrate(
                VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } catch (_: Exception) {
        }
    }

    private fun scheduleHideScrub() {
        mainHandler.removeCallbacks(hideScrubRunnable)
        mainHandler.postDelayed(hideScrubRunnable, 1100L)
    }

    private fun rebuildFolderPills() {
        val dp = resources.displayMetrics.density
        val usePrefs = getSharedPreferences("tiny_folder_uses", MODE_PRIVATE)
        val counts = allItems
            .map { it.folderPath.substringAfterLast('/', it.folderPath) }
            .filter { it.isNotEmpty() && !it.equals("dcim", ignoreCase = true) }
            .groupingBy { it }
            .eachCount()

        val folderNames = counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { usePrefs.getInt(it.key, 0) }
                    .thenByDescending { it.value }
            )
            .map { it.key }

        if (folderNames.size <= 1) {
            folderScroll.visibility = View.GONE
            return
        }

        folderScroll.visibility = View.VISIBLE
        folderRow.removeAllViews()
        val options = listOf(FOLDER_ALL) + folderNames
        options.forEach { name ->
            val selected = name == activeFolder
            val pill = TextView(this).apply {
                text = name
                setTextColor(if (selected) Color.BLACK else Color.parseColor("#A1A1AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = if (selected) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT
                setPadding((11 * dp).toInt(), (4 * dp).toInt(), (11 * dp).toInt(), (4 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.parseColor("#E5E5E5") else Color.argb(140, 28, 28, 30))
                    cornerRadius = 999f
                }
                setOnClickListener {
                    if (activeFolder != name) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        if (name != FOLDER_ALL) {
                            val prev = usePrefs.getInt(name, 0)
                            usePrefs.edit().putInt(name, prev + 1).apply()
                        }
                        activeFolder = name
                        applyFilter()
                        rebuildFolderPills()
                    }
                }
            }
            folderRow.addView(pill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (6 * dp).toInt() })
        }
    }

    private fun buildSectionedRows(items: List<MediaItem>): List<RiverRow> {
        if (items.isEmpty()) return emptyList()
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val todayStart = todayCal.timeInMillis
        val thisYear = todayCal.get(Calendar.YEAR)
        val dayMs = 86_400_000L

        val cal = Calendar.getInstance()
        val out = ArrayList<RiverRow>(items.size + 16)
        var currentKey = Long.MIN_VALUE
        var headerIndex = -1
        var groupIds = ArrayList<Long>()

        fun flushGroup() {
            if (headerIndex >= 0) {
                val old = out[headerIndex] as RiverRow.Header
                out[headerIndex] = RiverRow.Header(old.label, old.dayKey, groupIds)
            }
        }

        items.forEachIndexed { idx, item ->
            cal.timeInMillis = item.dateTakenMs
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            val key = cal.timeInMillis

            if (key != currentKey) {
                flushGroup()
                currentKey = key
                groupIds = ArrayList()
                val diffDays = ((todayStart - key) / dayMs).toInt()
                val label = when {
                    diffDays == 0 -> "Today"
                    diffDays == 1 -> "Yesterday"
                    diffDays in 2..6 -> weekdayFmt.format(Date(key))
                    cal.get(Calendar.YEAR) == thisYear -> shortDateFmt.format(Date(key))
                    else -> fullDateFmt.format(Date(key))
                }
                headerIndex = out.size
                out.add(RiverRow.Header(label, key, groupIds))
            }
            groupIds.add(item.id)
            out.add(RiverRow.Media(item, idx))
        }
        flushGroup()
        return out
    }

    private fun applyFilter() {
        val baseFiltered = if (activeFolder == FOLDER_ALL) {
            allItems
        } else {
            allItems.filter { it.folderPath.substringAfterLast('/', it.folderPath) == activeFolder }
        }
        val filtered = if (searchQuery.isEmpty()) {
            baseFiltered
        } else {
            val q = searchQuery.lowercase(Locale.ROOT)
            val isExtQuery = q.startsWith(".") && !q.contains(" ")
            baseFiltered.filter { item ->
                val name = item.filePath.substringAfterLast('/', "").lowercase(Locale.ROOT)
                val folder = item.folderPath.lowercase(Locale.ROOT)
                val mime = item.mimeType.lowercase(Locale.ROOT)
                val dateLabel = monthFmt.format(Date(item.dateTakenMs)).lowercase(Locale.ROOT)
                val kind = if (item.isVideo) "video" else "photo"
                if (isExtQuery) {
                    name.endsWith(q) || mime.endsWith(q.removePrefix("."))
                } else {
                    name.contains(q) || folder.contains(q) || mime.contains(q) ||
                        dateLabel.contains(q) || kind.contains(q) ||
                        fuzzyMatchScore(name, q) >= 0
                }
            }.sortedByDescending { it.dateTakenMs }
        }
        val sig = filtered.fold(filtered.size * 31) { acc, it ->
            acc * 31 + it.id.hashCode() + (it.dateTakenMs / 60_000L).hashCode()
        } + searchQuery.hashCode()
        visibleMedia = filtered
        MediaStoreRepo.items = filtered
        trashButton.text = if (lastTrashCount > 0) "Trash · $lastTrashCount" else "Trash"
        if (sig != lastFilterSignature) {
            lastFilterSignature = sig
            adapter.rows = buildSectionedRows(filtered)
            adapter.notifyDataSetChanged()
        }
        if (filtered.isEmpty()) {
            recycler.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyTitle.text = if (allItems.isEmpty()) {
                "No photos yet.\nTake a shot or sync with Syncthing."
            } else {
                "No photos in $activeFolder."
            }
            emptyButton.visibility = View.GONE
        } else {
            emptyView.visibility = View.GONE
            recycler.visibility = View.VISIBLE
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

    private fun handleDragSelect(rv: RecyclerView, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val child = rv.findChildViewUnder(e.x, e.y)
                val pos = if (child != null) rv.getChildAdapterPosition(child) else RecyclerView.NO_POSITION
                if (pos != RecyclerView.NO_POSITION && pos != dragLastPos && dragStartPos != -1) {
                    dragLastPos = pos
                    val low = minOf(dragStartPos, pos)
                    val high = maxOf(dragStartPos, pos)
                    adapter.selectedIds.clear()
                    adapter.selectedIds.addAll(dragPreSelected)
                    for (i in low..high) {
                        val r = adapter.rows.getOrNull(i)
                        if (r is RiverRow.Media) adapter.selectedIds.add(r.item.id)
                    }
                    updateSelectionBar()
                    adapter.notifyDataSetChanged()
                    rv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }

                // Soft auto-scroll near top or bottom edge
                val edgePx = 72f * resources.displayMetrics.density
                val maxSpeed = (14f * resources.displayMetrics.density).toInt().coerceAtLeast(8)
                val newVel = when {
                    e.y < rv.paddingTop + edgePx -> -maxSpeed
                    e.y > rv.height - rv.paddingBottom - edgePx -> maxSpeed
                    else -> 0
                }
                if (newVel != 0 && dragAutoScrollVel == 0) {
                    dragAutoScrollVel = newVel
                    mainHandler.post(dragScrollRunnable)
                } else {
                    dragAutoScrollVel = newVel
                    if (newVel == 0) mainHandler.removeCallbacks(dragScrollRunnable)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragSelecting = false
                dragStartPos = -1
                dragLastPos = -1
                dragAutoScrollVel = 0
                mainHandler.removeCallbacks(dragScrollRunnable)
                rv.parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
    }

    private fun toggleMediaSelection(mediaIdx: Int) {
        val item = visibleMedia.getOrNull(mediaIdx) ?: return
        if (!adapter.selectedIds.add(item.id)) {
            adapter.selectedIds.remove(item.id)
        }
        if (adapter.selectedIds.isEmpty()) {
            exitSelection()
        } else {
            updateSelectionBar()
            adapter.notifyDataSetChanged()
        }
    }

    private fun toggleSelectAll() {
        if (adapter.selectedIds.size == visibleMedia.size) {
            adapter.selectedIds.clear()
            exitSelection()
        } else {
            adapter.selectedIds.clear()
            visibleMedia.forEach { adapter.selectedIds.add(it.id) }
            updateSelectionBar()
            adapter.notifyDataSetChanged()
        }
    }

    private fun exitSelection() {
        adapter.selectionMode = false
        adapter.selectedIds.clear()
        unregisterBackCallback()
        selBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        if (folderRow.childCount > 1) folderScroll.visibility = View.VISIBLE
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        header.visibility = View.GONE
        folderScroll.visibility = View.GONE
        selBar.visibility = View.VISIBLE
        selCountLabel.text = "${adapter.selectedIds.size} selected"
    }

    private fun selectedItems(): List<MediaItem> =
        visibleMedia.filter { adapter.selectedIds.contains(it.id) }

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
        recycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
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

        val topChild = recycler.getChildAt(0)
        val topPos = if (topChild != null) {
            recycler.getChildAdapterPosition(topChild).coerceAtLeast(0)
        } else 0

        spanCount = clamped
        getSharedPreferences("tiny_prefs", MODE_PRIVATE).edit().putInt("cols", spanCount).apply()
        updateColumnWidth()

        // Fresh LayoutManager + reattach adapter guarantees zero stale span assignments or left-shifted tiles
        val freshLm = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL).apply {
            gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE
        }
        layoutManager = freshLm
        recycler.recycledViewPool.clear()
        recycler.layoutManager = freshLm
        recycler.adapter = adapter
        recycler.invalidateItemDecorations()
        if (topPos in adapter.rows.indices) {
            freshLm.scrollToPositionWithOffset(topPos, 0)
        }

        // Tactile tick + transient fade-out pill
        recycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        pinchPill.text = if (spanCount == 1) "1 col" else "$spanCount cols"
        pinchPill.animate().cancel()
        pinchPill.visibility = View.VISIBLE
        pinchPill.alpha = 1f
        mainHandler.removeCallbacks(hidePinchRunnable)
        mainHandler.postDelayed(hidePinchRunnable, 650L)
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
    }

    private fun reloadMedia() {
        queryPool.execute {
            val data = MediaStoreRepo.queryAll(contentResolver)
            val trashCount = try { TrashStore.count() } catch (_: Throwable) { 0 }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                lastTrashCount = trashCount
                allItems = data
                rebuildFolderPills()
                applyFilter()
            }
        }
    }

    companion object {
        private const val REQ_PERM = 101
        private const val FOLDER_ALL = "All"
        private const val RELEASES_URL = "https://github.com/cutbypham/tiny-photos/releases/latest"
    }
}
