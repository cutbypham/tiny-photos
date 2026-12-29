package com.cutbypham.tinyphotos

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import android.os.VibratorManager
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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private lateinit var loader: ThumbLoader
    private lateinit var adapter: RiverAdapter
    private lateinit var recycler: RecyclerView
    private lateinit var layoutManager: RiverLayoutManager
    private lateinit var rootView: FrameLayout
    private lateinit var topContainer: LinearLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCountLabel: TextView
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
    private lateinit var undoPill: LinearLayout
    private lateinit var undoLabel: TextView

    private val queryPool = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val filterGen = AtomicInteger(0)
    private val monthFmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
    private val weekdayFmt = SimpleDateFormat("EEEE", Locale.getDefault())
    private val shortDateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault())
    private val fullDateFmt = SimpleDateFormat("EEE, MMM d, yyyy", Locale.getDefault())
    private var visibleMedia: List<MediaItem> = emptyList()
    private var lastTrashedForUndo: List<TrashedItem> = emptyList()
    private var normalTopPad = 0
    private var navBottomInset = 0
    private var statusTopInset = 0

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
    private val hideUndoRunnable = Runnable {
        undoPill.animate().alpha(0f).setDuration(220).withEndAction {
            undoPill.visibility = View.GONE
            lastTrashedForUndo = emptyList()
        }.start()
    }
    private val reloadDebouncedRunnable = Runnable {
        if (hasPermission()) reloadMedia()
    }
    private val filterDebouncedRunnable = Runnable {
        applyFilter()
    }
    private var lastFilterSignature: Int = 0
    private var lastAppliedFolder: String = FOLDER_ALL
    private var lastAppliedQuery: String = ""
    private var twoFingerScaleActive = false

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
    private var lastDragX = 0f
    private var lastDragY = 0f
    private var dragAutoScrollVel = 0
    private val dragPreSelected = HashSet<Long>()
    private val dragScrollRunnable = object : Runnable {
        override fun run() {
            if (!isDragSelecting || dragAutoScrollVel == 0) return
            recycler.scrollBy(0, dragAutoScrollVel)
            updateDragSelectionAt(recycler, lastDragX, lastDragY)
            mainHandler.postDelayed(this, 16L)
        }
    }
    private lateinit var scaleDetector: ScaleGestureDetector
    private var backCallback: OnBackInvokedCallback? = null
    private var lastTrashCount = 0
    private var wasImeVisible = false
    private val searchBarLoc = IntArray(2)
    private val searchBarRect = Rect()
    private val rootLoc = IntArray(2)

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            MediaStoreRepo.dirty = true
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
        loader = ThumbLoader.get(this)

        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (!twoFingerScaleActive) return false
                pinchAccum = 1f
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!twoFingerScaleActive) return false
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
        }).apply {
            isQuickScaleEnabled = false
            isStylusScaleEnabled = false
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        rootView = root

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
                notifySelectionChanged()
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
                notifySelectionChanged()
            }
        )

        layoutManager = RiverLayoutManager(spanCount, gapPx) { adapter.rows }

        recycler = RecyclerView(this).apply {
            layoutManager = this@MainActivity.layoutManager
            adapter = this@MainActivity.adapter
            clipToPadding = false
            setHasFixedSize(false)
            itemAnimator = null
            setItemViewCacheSize(24)
            addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                    if (isDragSelecting) {
                        handleDragSelect(rv, e)
                        return true
                    }
                    when (e.actionMasked) {
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoFingerScaleActive = false
                        MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount <= 2) twoFingerScaleActive = false
                        else -> if (e.pointerCount >= 2) twoFingerScaleActive = true
                    }
                    if (twoFingerScaleActive || e.pointerCount >= 2 || scaleDetector.isInProgress) {
                        scaleDetector.onTouchEvent(e)
                    }
                    return twoFingerScaleActive && (e.pointerCount >= 2 || scaleDetector.isInProgress)
                }

                override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
                    if (isDragSelecting) {
                        handleDragSelect(rv, e)
                        return
                    }
                    if (twoFingerScaleActive || e.pointerCount >= 2 || scaleDetector.isInProgress) {
                        scaleDetector.onTouchEvent(e)
                    }
                    when (e.actionMasked) {
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoFingerScaleActive = false
                        MotionEvent.ACTION_POINTER_UP -> if (e.pointerCount <= 2) twoFingerScaleActive = false
                    }
                }
            })
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (!isScrubbing && abs(dy) > 2) {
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
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (!adapter.selectionMode && height > 0 && height != normalTopPad) {
                    normalTopPad = height
                    applyRecyclerPadding()
                }
            }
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
                        searchCountLabel.visibility = if (searchMode) View.VISIBLE else View.GONE
                        if (searchMode) registerBackCallback() else unregisterBackCallback()
                        mainHandler.removeCallbacks(filterDebouncedRunnable)
                        if (searchQuery.isEmpty()) {
                            applyFilter()
                        } else {
                            mainHandler.postDelayed(filterDebouncedRunnable, 90L)
                        }
                    }
                })
            }
            addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            searchCountLabel = TextView(this@MainActivity).apply {
                setTextColor(Color.parseColor("#71717A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding((4 * dp).toInt(), 0, (2 * dp).toInt(), 0)
                visibility = View.GONE
            }
            addView(searchCountLabel)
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
                            buzz(isInitial = true)
                        }
                        isScrubbing = true
                        scrollThumb.animate().cancel()
                        scrollThumb.alpha = 1f
                        root.getLocationOnScreen(rootLoc)
                        val localY = ev.rawY - rootLoc[1]
                        val topBound = recycler.paddingTop.toFloat()
                        val botBound = (root.height - recycler.paddingBottom - thumbH).toFloat().coerceAtLeast(topBound + 1f)
                        val frac = ((localY - topBound) / (botBound - topBound)).coerceIn(0f, 1f)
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
            undoLabel = TextView(this@MainActivity).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            addView(undoLabel)
            addView(TextView(this@MainActivity).apply {
                text = "Undo"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((12 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
                setOnClickListener { undoLastTrash() }
            })
        }
        root.addView(undoPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = (24 * dp).toInt() })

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
            statusTopInset = top
            navBottomInset = bottom
            topContainer.setPadding(0, top, 0, 0)
            header.setPadding((12 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
            selBar.setPadding((12 * dp).toInt(), top + (8 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt())
            applyRecyclerPadding()
            (updatePill.layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = bottom + (18 * dp).toInt()
                updatePill.layoutParams = this
            }
            (undoPill.layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = bottom + (18 * dp).toInt()
                undoPill.layoutParams = this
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

    private fun applyRecyclerPadding() {
        val dp = resources.displayMetrics.density
        val topPad = if (normalTopPad > 0) normalTopPad else statusTopInset + (62 * dp).toInt()
        recycler.setPadding(gapPx, topPad, gapPx, navBottomInset + (16 * dp).toInt())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateColumnWidth()
        layoutManager.invalidateGeometry(resetHeaderMeasure = true)
        adapter.notifyDataSetChanged()
        rootView.requestApplyInsets()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        loader.trimMemory(level)
    }

    private fun checkForUpdate() {
        val prefs = getSharedPreferences("tiny_prefs", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong("last_update_check", 0L)
        if (now - lastCheck < UPDATE_CHECK_INTERVAL_MS) return
        prefs.edit().putLong("last_update_check", now).apply()

        Thread {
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
                    return@Thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val latestTag = JSONObject(body).optString("tag_name", "").trim()
                val currentVer = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
                if (latestTag.isNotEmpty() && isNewerVersion(latestTag, currentVer)) {
                    mainHandler.post {
                        if (isFinishing || isDestroyed) return@post
                        if (undoPill.visibility != View.VISIBLE) {
                            updateLabel.text = "Update $latestTag"
                            updatePill.visibility = View.VISIBLE
                        }
                    }
                }
            } catch (_: Throwable) {
                // Silently ignore when offline
            }
        }.apply {
            isDaemon = true
            start()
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

    private fun unregisterBackCallback(force: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 && (force || (!adapter.selectionMode && !searchMode))) {
            backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backCallback = null
        }
    }

    override fun onResume() {
        super.onResume()
        if (!hasPermission()) return
        if (MediaStoreRepo.dirty || allItems.isEmpty()) {
            reloadMedia()
        } else {
            queryPool.execute {
                val trashCount = try { TrashStore.count() } catch (_: Throwable) { 0 }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    lastTrashCount = trashCount
                    trashButton.text = if (lastTrashCount > 0) "Trash · $lastTrashCount" else "Trash"
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(hidePinchRunnable)
        mainHandler.removeCallbacks(hideScrubRunnable)
        mainHandler.removeCallbacks(hideUndoRunnable)
        mainHandler.removeCallbacks(dragScrollRunnable)
        mainHandler.removeCallbacks(reloadDebouncedRunnable)
        mainHandler.removeCallbacks(filterDebouncedRunnable)
        unregisterBackCallback(force = true)
        contentResolver.unregisterContentObserver(observer)
        queryPool.shutdownNow()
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
        mainHandler.removeCallbacks(filterDebouncedRunnable)
        searchInput.setText("")
        clearSearchFocus(hideKeyboard = true)
        clearSearchBtn.visibility = View.GONE
        searchCountLabel.visibility = View.GONE
        unregisterBackCallback()
        applyFilter()
    }

    /** Returns true if query matches target via substring or ordered fuzzy subsequence. */
    private fun fuzzyMatchScore(targetLower: String, queryLower: String): Int {
        if (queryLower.isEmpty()) return 1
        val subIdx = targetLower.indexOf(queryLower)
        if (subIdx >= 0) {
            return 1000 - subIdx.coerceAtMost(500)
        }
        var qi = 0
        var lastMatch = -2
        var score = 0
        for (ti in targetLower.indices) {
            if (targetLower[ti] == queryLower[qi]) {
                score += if (ti == lastMatch + 1) 12 else 4
                lastMatch = ti
                qi++
                if (qi == queryLower.length) return score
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
            val pos = if (forcedPos >= 0) {
                forcedPos.coerceIn(0, adapter.rows.lastIndex)
            } else {
                layoutManager.findFirstVisiblePosition().coerceIn(0, adapter.rows.lastIndex)
            }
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
                        buzz(isInitial = false)
                    }
                    lastScrubDate = label
                }
                dateBubble.text = label
                val bubbleH = if (dateBubble.height > 0) dateBubble.height else (30 * resources.displayMetrics.density).toInt()
                dateBubble.y = thumbY + (scrollThumb.height - bubbleH) * 0.5f
                dateBubble.animate().cancel()
                dateBubble.visibility = View.VISIBLE
                dateBubble.alpha = 1f
            }
        }
        scheduleHideScrub()
    }

    private fun buzz(isInitial: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            val effect = if (isInitial) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            } else {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            }
            vibrator.vibrate(effect)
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

        if (activeFolder != FOLDER_ALL && activeFolder !in folderNames) {
            activeFolder = FOLDER_ALL
        }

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

    private fun todayStartMs(): Long {
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun buildSectionedRows(items: List<MediaItem>, todayStart: Long): List<RiverRow> {
        if (items.isEmpty()) return emptyList()
        val todayCal = Calendar.getInstance().apply { timeInMillis = todayStart }
        val thisYear = todayCal.get(Calendar.YEAR)
        val dayMs = 86_400_000.0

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
                val diffDays = ((todayStart - key).toDouble() / dayMs).roundToInt()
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
        val gen = filterGen.incrementAndGet()
        val snapshotItems = allItems
        val folderSnap = activeFolder
        val querySnap = searchQuery
        val todayStart = todayStartMs()

        queryPool.execute {
            val baseFiltered = if (folderSnap == FOLDER_ALL) {
                snapshotItems
            } else {
                snapshotItems.filter { it.folderPath.substringAfterLast('/', it.folderPath) == folderSnap }
            }
            val filtered = if (querySnap.isEmpty()) {
                baseFiltered
            } else {
                val tokens = querySnap.lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
                baseFiltered.filter { item ->
                    val kind = if (item.isVideo) "video" else "photo"
                    tokens.all { tok ->
                        if (tok.startsWith(".")) {
                            item.fileNameLower.endsWith(tok) || item.mimeLower.endsWith(tok.removePrefix("."))
                        } else {
                            item.fileNameLower.contains(tok) ||
                                item.folderLower.contains(tok) ||
                                item.mimeLower.contains(tok) ||
                                item.monthLabelLower.contains(tok) ||
                                kind.contains(tok) ||
                                fuzzyMatchScore(item.fileNameLower, tok) >= 0
                        }
                    }
                }.sortedByDescending { it.dateTakenMs }
            }

            val sig = filtered.fold(filtered.size * 31) { acc, it ->
                acc * 31 + it.id.hashCode() + (it.dateTakenMs / 60_000L).hashCode()
            } + querySnap.hashCode() * 17 + folderSnap.hashCode() * 13 + todayStart.hashCode()

            val newRows = if (sig != lastFilterSignature) buildSectionedRows(filtered, todayStart) else null

            mainHandler.post {
                if (isFinishing || isDestroyed || gen != filterGen.get()) return@post
                visibleMedia = filtered
                MediaStoreRepo.items = filtered
                trashButton.text = if (lastTrashCount > 0) "Trash · $lastTrashCount" else "Trash"
                if (searchMode) {
                    searchCountLabel.text = "${filtered.size}"
                    searchCountLabel.visibility = View.VISIBLE
                } else {
                    searchCountLabel.visibility = View.GONE
                }
                if (newRows != null && sig != lastFilterSignature) {
                    val filterChanged = folderSnap != lastAppliedFolder || querySnap != lastAppliedQuery
                    lastFilterSignature = sig
                    lastAppliedFolder = folderSnap
                    lastAppliedQuery = querySnap
                    adapter.rows = newRows
                    layoutManager.invalidateGeometry()
                    if (filterChanged) layoutManager.scrollToTop()
                    adapter.notifyDataSetChanged()
                }
                if (filtered.isEmpty()) {
                    recycler.visibility = View.GONE
                    emptyView.visibility = View.VISIBLE
                    emptyTitle.text = when {
                        querySnap.isNotEmpty() -> "No matches for \"$querySnap\"."
                        snapshotItems.isEmpty() -> "No photos yet.\nTake a shot or sync with Syncthing."
                        else -> "No photos in $folderSnap."
                    }
                    emptyButton.visibility = View.GONE
                } else {
                    emptyView.visibility = View.GONE
                    recycler.visibility = View.VISIBLE
                }
            }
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

    private fun updateDragSelectionAt(rv: RecyclerView, x: Float, y: Float) {
        val child = rv.findChildViewUnder(x, y) ?: return
        val pos = rv.getChildAdapterPosition(child)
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
            notifySelectionChanged()
            rv.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun handleDragSelect(rv: RecyclerView, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastDragX = e.x
                lastDragY = e.y
                updateDragSelectionAt(rv, e.x, e.y)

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

    private fun notifySelectionChanged() {
        adapter.notifyItemRangeChanged(0, adapter.itemCount, RiverAdapter.PAYLOAD_SELECTION)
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
            notifySelectionChanged()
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
            notifySelectionChanged()
        }
    }

    private fun exitSelection() {
        adapter.selectionMode = false
        adapter.selectedIds.clear()
        unregisterBackCallback()
        selBar.visibility = View.GONE
        header.visibility = View.VISIBLE
        if (folderRow.childCount > 1) folderScroll.visibility = View.VISIBLE
        notifySelectionChanged()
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

    private fun showUndoTrashPill(trashed: List<TrashedItem>) {
        lastTrashedForUndo = trashed
        updatePill.visibility = View.GONE
        undoLabel.text = "Moved ${trashed.size} to trash"
        undoPill.animate().cancel()
        undoPill.visibility = View.VISIBLE
        undoPill.alpha = 1f
        mainHandler.removeCallbacks(hideUndoRunnable)
        mainHandler.postDelayed(hideUndoRunnable, 4500L)
    }

    private fun undoLastTrash() {
        val toRestore = lastTrashedForUndo
        if (toRestore.isEmpty()) return
        lastTrashedForUndo = emptyList()
        mainHandler.removeCallbacks(hideUndoRunnable)
        undoPill.visibility = View.GONE
        queryPool.execute {
            var restored = 0
            toRestore.forEach { if (TrashStore.restore(this, it)) restored++ }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                Toast.makeText(this, "Restored $restored", Toast.LENGTH_SHORT).show()
                reloadMedia()
            }
        }
    }

    private fun deleteSelected() {
        val chosen = selectedItems()
        if (chosen.isEmpty()) return
        recycler.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        exitSelection()

        if (TrashStore.canDirectTrash()) {
            queryPool.execute {
                val trashed = ArrayList<TrashedItem>()
                chosen.forEach { item ->
                    TrashStore.moveToTrash(this, item)?.let { trashed.add(it) }
                }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    reloadMedia()
                    if (trashed.isNotEmpty()) {
                        showUndoTrashPill(trashed)
                    } else {
                        Toast.makeText(this, "Could not move to trash", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else if (Build.VERSION.SDK_INT >= 30) {
            val uris = chosen.map { it.uri }.filter { it.authority == MediaStore.AUTHORITY }
            if (uris.isEmpty()) {
                Toast.makeText(this, "Could not delete selected items", Toast.LENGTH_SHORT).show()
                return
            }
            try {
                val pi = MediaStore.createDeleteRequest(contentResolver, uris)
                startIntentSenderForResult(pi.intentSender, REQ_BULK_DELETE, null, 0, 0, 0)
            } catch (_: Throwable) {
                Toast.makeText(this, "Could not delete selected items", Toast.LENGTH_SHORT).show()
            }
        } else {
            queryPool.execute {
                var count = 0
                chosen.forEach { item ->
                    try {
                        if (contentResolver.delete(item.uri, null, null) > 0) count++
                    } catch (_: Throwable) {}
                }
                MediaStoreRepo.dirty = true
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    Toast.makeText(this, "Deleted $count", Toast.LENGTH_SHORT).show()
                    reloadMedia()
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_BULK_DELETE && resultCode == RESULT_OK) {
            MediaStoreRepo.dirty = true
            reloadMedia()
        }
    }

    private fun setColumns(newCount: Int) {
        val clamped = newCount.coerceIn(1, 5)
        if (clamped == spanCount) return

        val topPos = layoutManager.findFirstVisiblePosition()
        spanCount = clamped
        getSharedPreferences("tiny_prefs", MODE_PRIVATE).edit().putInt("cols", spanCount).apply()
        updateColumnWidth()
        layoutManager.setSpanCount(spanCount, topPos)
        adapter.notifyDataSetChanged()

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
        private const val REQ_BULK_DELETE = 102
        private const val FOLDER_ALL = "All"
        private const val UPDATE_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val RELEASES_URL = "https://github.com/cutbypham/tiny-photos/releases/latest"
    }
}
