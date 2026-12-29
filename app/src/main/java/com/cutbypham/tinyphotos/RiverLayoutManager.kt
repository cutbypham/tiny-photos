package com.cutbypham.tinyphotos

import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

/**
 * Deterministic left-to-right sectioned masonry LayoutManager.
 * Computes exact (left, top, right, bottom) coordinates from row 0 so items never shift right
 * on data updates, column changes, or upward scrolling.
 */
class RiverLayoutManager(
    initialSpanCount: Int,
    private val gapPx: Int,
    private val rowsProvider: () -> List<RiverRow>
) : RecyclerView.LayoutManager() {

    var spanCount: Int = initialSpanCount.coerceIn(1, 5)
        private set

    private var scrollY = 0
    private var totalHeight = 0
    private var measuredHeaderH = 0
    private var lastAvailWidth = 0
    private var lastSpanCount = 0
    private var geometryDirty = true
    private var pendingScrollPos = RecyclerView.NO_POSITION
    private var pendingScrollOffset = 0

    private var itemLeft = IntArray(0)
    private var itemTop = IntArray(0)
    private var itemRight = IntArray(0)
    private var itemBottom = IntArray(0)
    private var maxBottomSoFar = IntArray(0)

    private val attachedPositions = HashSet<Int>(64)

    fun setSpanCount(newCount: Int, anchorPos: Int) {
        val clamped = newCount.coerceIn(1, 5)
        if (clamped == spanCount) return
        spanCount = clamped
        geometryDirty = true
        pendingScrollPos = anchorPos
        pendingScrollOffset = 0
        requestLayout()
    }

    fun invalidateGeometry(resetHeaderMeasure: Boolean = false) {
        geometryDirty = true
        if (resetHeaderMeasure) measuredHeaderH = 0
    }

    fun scrollToTop() {
        scrollY = 0
        pendingScrollPos = RecyclerView.NO_POSITION
        requestLayout()
    }

    fun scrollToPositionWithOffset(position: Int, offset: Int) {
        pendingScrollPos = position
        pendingScrollOffset = offset
        requestLayout()
    }

    fun findFirstVisiblePosition(): Int {
        val n = itemLeft.size
        if (n == 0) return 0
        val idx = firstIndexWithMaxBottomGreaterThan(scrollY - paddingTop)
        return idx.coerceIn(0, n - 1)
    }

    override fun canScrollVertically(): Boolean = true

    override fun generateDefaultLayoutParams(): RecyclerView.LayoutParams =
        RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    override fun computeVerticalScrollOffset(state: RecyclerView.State): Int = scrollY

    override fun computeVerticalScrollExtent(state: RecyclerView.State): Int = height

    override fun computeVerticalScrollRange(state: RecyclerView.State): Int =
        (paddingTop + totalHeight + paddingBottom).coerceAtLeast(height)

    override fun onItemsChanged(recyclerView: RecyclerView) {
        geometryDirty = true
    }

    override fun onItemsAdded(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        geometryDirty = true
    }

    override fun onItemsRemoved(recyclerView: RecyclerView, positionStart: Int, itemCount: Int) {
        geometryDirty = true
    }

    override fun onItemsMoved(recyclerView: RecyclerView, from: Int, to: Int, itemCount: Int) {
        geometryDirty = true
    }

    private fun maxScrollOffset(): Int =
        (paddingTop + totalHeight + paddingBottom - height).coerceAtLeast(0)

    private fun ensureGeometry(
        recycler: RecyclerView.Recycler,
        rows: List<RiverRow>,
        availWidth: Int
    ) {
        val n = rows.size
        if (!geometryDirty &&
            availWidth == lastAvailWidth &&
            spanCount == lastSpanCount &&
            itemLeft.size == n
        ) {
            return
        }

        if (measuredHeaderH <= 0) {
            val headerIdx = rows.indexOfFirst { it is RiverRow.Header }
            if (headerIdx >= 0) {
                val hv = recycler.getViewForPosition(headerIdx)
                addView(hv)
                hv.measure(
                    MeasureSpec.makeMeasureSpec(availWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                )
                measuredHeaderH = hv.measuredHeight.coerceAtLeast(1)
                detachAndScrapView(hv, recycler)
            } else {
                measuredHeaderH = 96
            }
        }

        if (itemLeft.size != n) {
            itemLeft = IntArray(n)
            itemTop = IntArray(n)
            itemRight = IntArray(n)
            itemBottom = IntArray(n)
            maxBottomSoFar = IntArray(n)
        }

        val colW = ((availWidth - gapPx * (spanCount - 1)) / spanCount).coerceAtLeast(120)
        val colBottom = IntArray(spanCount)
        var runningMaxBottom = 0

        for (i in 0 until n) {
            when (val row = rows[i]) {
                is RiverRow.Header -> {
                    var y = 0
                    for (c in 0 until spanCount) {
                        if (colBottom[c] > y) y = colBottom[c]
                    }
                    itemLeft[i] = 0
                    itemTop[i] = y
                    itemRight[i] = availWidth
                    val b = y + measuredHeaderH
                    itemBottom[i] = b
                    for (c in 0 until spanCount) colBottom[c] = b
                }
                is RiverRow.Media -> {
                    var best = 0
                    for (c in 1 until spanCount) {
                        if (colBottom[c] < colBottom[best]) best = c
                    }
                    val y = colBottom[best]
                    val h = (colW * row.item.heightRatio).toInt().coerceAtLeast(100)
                    val l = best * (availWidth + gapPx) / spanCount
                    val r = (best + 1) * (availWidth + gapPx) / spanCount - gapPx
                    itemLeft[i] = l
                    itemTop[i] = y
                    itemRight[i] = r.coerceAtLeast(l + 1)
                    val b = y + h
                    itemBottom[i] = b
                    colBottom[best] = b + gapPx
                }
            }
            if (itemBottom[i] > runningMaxBottom) runningMaxBottom = itemBottom[i]
            maxBottomSoFar[i] = runningMaxBottom
        }

        totalHeight = runningMaxBottom
        lastAvailWidth = availWidth
        lastSpanCount = spanCount
        geometryDirty = false
    }

    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val rows = rowsProvider()
        if (rows.isEmpty() || state.itemCount == 0) {
            detachAndScrapAttachedViews(recycler)
            totalHeight = 0
            scrollY = 0
            itemLeft = IntArray(0)
            itemTop = IntArray(0)
            itemRight = IntArray(0)
            itemBottom = IntArray(0)
            maxBottomSoFar = IntArray(0)
            geometryDirty = false
            return
        }

        val availWidth = width - paddingLeft - paddingRight
        if (availWidth <= 0) return

        detachAndScrapAttachedViews(recycler)
        ensureGeometry(recycler, rows, availWidth)

        if (pendingScrollPos != RecyclerView.NO_POSITION) {
            val p = pendingScrollPos.coerceIn(0, rows.lastIndex)
            scrollY = itemTop[p] - pendingScrollOffset
            pendingScrollPos = RecyclerView.NO_POSITION
        }
        scrollY = scrollY.coerceIn(0, maxScrollOffset())

        val visibleTop = scrollY - paddingTop
        val visibleBottom = scrollY + height - paddingTop
        val startIdx = firstIndexWithMaxBottomGreaterThan(visibleTop)

        for (i in startIdx until rows.size) {
            if (itemTop[i] >= visibleBottom) break
            if (itemBottom[i] <= visibleTop) continue
            val v = recycler.getViewForPosition(i)
            addView(v)
            measureAndLayout(v, i)
        }
    }

    override fun scrollVerticallyBy(
        dy: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State
    ): Int {
        if (itemLeft.isEmpty() || totalHeight == 0) return 0
        val newScrollY = (scrollY + dy).coerceIn(0, maxScrollOffset())
        val consumed = newScrollY - scrollY
        if (consumed == 0) return 0

        scrollY = newScrollY
        offsetChildrenVertical(-consumed)

        attachedPositions.clear()
        for (i in childCount - 1 downTo 0) {
            val child = getChildAt(i) ?: continue
            if (getDecoratedBottom(child) < 0 || getDecoratedTop(child) > height) {
                removeAndRecycleViewAt(i, recycler)
            } else {
                attachedPositions.add(getPosition(child))
            }
        }

        val visibleTop = scrollY - paddingTop
        val visibleBottom = scrollY + height - paddingTop
        val startIdx = firstIndexWithMaxBottomGreaterThan(visibleTop)

        for (i in startIdx until itemLeft.size) {
            if (itemTop[i] >= visibleBottom) break
            if (itemBottom[i] <= visibleTop) continue
            if (!attachedPositions.contains(i)) {
                val v = recycler.getViewForPosition(i)
                addView(v)
                measureAndLayout(v, i)
            }
        }
        return consumed
    }

    private fun measureAndLayout(view: View, pos: Int) {
        val l = paddingLeft + itemLeft[pos]
        val r = paddingLeft + itemRight[pos]
        val t = paddingTop + itemTop[pos] - scrollY
        val b = paddingTop + itemBottom[pos] - scrollY
        view.measure(
            MeasureSpec.makeMeasureSpec(r - l, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(b - t, MeasureSpec.EXACTLY)
        )
        layoutDecorated(view, l, t, r, b)
    }

    private fun firstIndexWithMaxBottomGreaterThan(targetY: Int): Int {
        val n = maxBottomSoFar.size
        if (n == 0) return 0
        var lo = 0
        var hi = n - 1
        var ans = n
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (maxBottomSoFar[mid] > targetY) {
                ans = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return ans
    }
}
