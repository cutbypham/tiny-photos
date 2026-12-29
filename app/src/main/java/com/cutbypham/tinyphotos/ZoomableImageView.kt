package com.cutbypham.tinyphotos

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.OverScroller
import kotlin.math.abs

/** Lightweight pinch/double-tap zoomable ImageView with fling, edge handoff, and swipe gestures. */
class ZoomableImageView(context: Context) : ImageView(context) {

    var onSingleTap: (() -> Unit)? = null
    var onSwipeDownDismiss: (() -> Unit)? = null
    var onSwipeDownProgress: ((Float) -> Unit)? = null
    var onSwipeUp: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val dismissThresholdPx = 52f * context.resources.displayMetrics.density
    private val swipeUpThresholdPx = 44f * context.resources.displayMetrics.density

    private val matrixValues = FloatArray(9)
    private val imgMatrix = Matrix()
    private val tempRect = RectF()
    private var currentScale = 1f
    private val minScale = 1f
    private val maxScale = 4f
    private var baseScale = 1f

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var isDragging = false
    private var isSwipingDown = false
    private var isSwipingUp = false
    private var dismissTicked = false

    private var zoomAnimator: ValueAnimator? = null
    private var swipeResetAnimator: ValueAnimator? = null
    private val scroller = OverScroller(context)
    private var lastFlingX = 0
    private var lastFlingY = 0

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (scroller.computeScrollOffset()) {
                val curX = scroller.currX
                val curY = scroller.currY
                val dx = (curX - lastFlingX).toFloat()
                val dy = (curY - lastFlingY).toFloat()
                lastFlingX = curX
                lastFlingY = curY
                imgMatrix.postTranslate(dx, dy)
                fixTranslation()
                imageMatrix = imgMatrix
                postOnAnimation(this)
            }
        }
    }

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelAnimations()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val target = (currentScale * factor).coerceIn(minScale, maxScale)
                val applied = target / currentScale
                currentScale = target
                imgMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
                fixTranslation()
                imageMatrix = imgMatrix
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onSingleTap?.invoke()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val target = if (currentScale > 1.05f) 1f else 2.5f
                animateZoom(target, e.x, e.y)
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (currentScale <= 1.02f || isSwipingDown || isSwipingUp) return false
                val rect = getMappedRect() ?: return false
                val vw = width.toFloat()
                val vh = height.toFloat()
                val minX = if (rect.width() > vw) (vw - rect.right).toInt() else 0
                val maxX = if (rect.width() > vw) (-rect.left).toInt() else 0
                val minY = if (rect.height() > vh) (vh - rect.bottom).toInt() else 0
                val maxY = if (rect.height() > vh) (-rect.top).toInt() else 0
                if (minX >= maxX && minY >= maxY) return false
                scroller.forceFinished(true)
                lastFlingX = 0
                lastFlingY = 0
                scroller.fling(0, 0, velocityX.toInt(), velocityY.toInt(), minX, maxX, minY, maxY)
                postOnAnimation(flingRunnable)
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        if (width > 0 && height > 0) fitToView() else post { fitToView() }
    }

    /** Upgrades a preview bitmap to full-res without resetting zoom if the user already zoomed in. */
    fun setImageBitmapUpgrade(bm: Bitmap) {
        val oldDrawable = drawable
        if (currentScale <= 1.02f || oldDrawable == null || width <= 0 || height <= 0) {
            setImageBitmap(bm)
            return
        }
        val oldW = oldDrawable.intrinsicWidth.toFloat()
        val oldH = oldDrawable.intrinsicHeight.toFloat()
        if (oldW <= 0f || oldH <= 0f || bm.width <= 0 || bm.height <= 0) {
            setImageBitmap(bm)
            return
        }
        super.setImageBitmap(bm)
        val s = minOf(oldW / bm.width.toFloat(), oldH / bm.height.toFloat())
        baseScale = minOf(width.toFloat() / bm.width.toFloat(), height.toFloat() / bm.height.toFloat())
        imgMatrix.preScale(s, s)
        fixTranslation()
        imageMatrix = imgMatrix
        imgMatrix.getValues(matrixValues)
        currentScale = (matrixValues[Matrix.MSCALE_X] / baseScale).coerceIn(minScale, maxScale)
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        if (width > 0 && height > 0) fitToView() else post { fitToView() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToView()
    }

    override fun onDetachedFromWindow() {
        cancelAnimations()
        stopAnimationIfAny()
        super.onDetachedFromWindow()
    }

    fun stopAnimationIfAny() {
        val d = drawable
        if (d is AnimatedImageDrawable && d.isRunning) {
            try { d.stop() } catch (_: Throwable) {}
        }
    }

    fun resetZoom() {
        cancelAnimations()
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        isSwipingDown = false
        fitToView()
    }

    private fun cancelAnimations() {
        zoomAnimator?.cancel()
        zoomAnimator = null
        swipeResetAnimator?.cancel()
        swipeResetAnimator = null
        scroller.forceFinished(true)
        removeCallbacks(flingRunnable)
    }

    private fun animateZoom(targetScale: Float, focusX: Float, focusY: Float) {
        val d = drawable ?: return
        if (width <= 0 || height <= 0) return
        cancelAnimations()

        val startScale = currentScale
        val startMatrix = Matrix(imgMatrix)
        val endMatrix = Matrix()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()

        if (targetScale <= 1.01f) {
            val dx = (width - dw * baseScale) * 0.5f
            val dy = (height - dh * baseScale) * 0.5f
            endMatrix.postScale(baseScale, baseScale)
            endMatrix.postTranslate(dx, dy)
        } else {
            endMatrix.set(startMatrix)
            val applied = targetScale / startScale
            endMatrix.postScale(applied, applied, focusX, focusY)
            val r = RectF(0f, 0f, dw, dh)
            endMatrix.mapRect(r)
            var dx = 0f
            var dy = 0f
            val vw = width.toFloat()
            val vh = height.toFloat()
            if (r.width() <= vw) dx = (vw - r.width()) * 0.5f - r.left
            else if (r.left > 0f) dx = -r.left
            else if (r.right < vw) dx = vw - r.right
            if (r.height() <= vh) dy = (vh - r.height()) * 0.5f - r.top
            else if (r.top > 0f) dy = -r.top
            else if (r.bottom < vh) dy = vh - r.bottom
            endMatrix.postTranslate(dx, dy)
        }

        val startVals = FloatArray(9)
        val endVals = FloatArray(9)
        val curVals = FloatArray(9)
        startMatrix.getValues(startVals)
        endMatrix.getValues(endVals)

        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                for (i in 0 until 9) {
                    curVals[i] = startVals[i] + (endVals[i] - startVals[i]) * f
                }
                imgMatrix.setValues(curVals)
                imageMatrix = imgMatrix
                currentScale = startScale + (targetScale - startScale) * f
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    zoomAnimator = null
                    if (!canceled && targetScale <= 1.01f) {
                        fitToView()
                    }
                }
            })
            start()
        }
    }

    private fun fitToView() {
        val d = drawable ?: return
        if (width <= 0 || height <= 0) return
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (dw <= 0f || dh <= 0f) return

        val sx = width.toFloat() / dw
        val sy = height.toFloat() / dh
        baseScale = minOf(sx, sy)
        currentScale = 1f

        val dx = (width - dw * baseScale) * 0.5f
        val dy = (height - dh * baseScale) * 0.5f

        imgMatrix.reset()
        imgMatrix.postScale(baseScale, baseScale)
        imgMatrix.postTranslate(dx, dy)
        imageMatrix = imgMatrix
    }

    private fun getMappedRect(): RectF? {
        val d = drawable ?: return null
        tempRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imgMatrix.mapRect(tempRect)
        return tempRect
    }

    private fun fixTranslation() {
        val rect = getMappedRect() ?: return
        var dx = 0f
        var dy = 0f
        val vw = width.toFloat()
        val vh = height.toFloat()

        if (rect.width() <= vw) {
            dx = (vw - rect.width()) * 0.5f - rect.left
        } else if (rect.left > 0f) {
            dx = -rect.left
        } else if (rect.right < vw) {
            dx = vw - rect.right
        }

        if (rect.height() <= vh) {
            dy = (vh - rect.height()) * 0.5f - rect.top
        } else if (rect.top > 0f) {
            dy = -rect.top
        } else if (rect.bottom < vh) {
            dy = vh - rect.bottom
        }

        imgMatrix.postTranslate(dx, dy)
        imgMatrix.getValues(matrixValues)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelAnimations()
            downX = event.x
            downY = event.y
            lastX = event.x
            lastY = event.y
            isDragging = false
            isSwipingDown = false
            isSwipingUp = false
            dismissTicked = false
            parent?.requestDisallowInterceptTouchEvent(currentScale > 1.02f)
        }

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        if (zoomAnimator?.isRunning == true) {
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isSwipingDown) cancelSwipeDown()
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.pointerCount == 2) {
                    val newIdx = if (event.actionIndex == 0) 1 else 0
                    lastX = event.getX(newIdx)
                    lastY = event.getY(newIdx)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress || event.pointerCount > 1) {
                    if (isSwipingDown) cancelSwipeDown()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isDragging = false
                    lastX = event.x
                    lastY = event.y
                } else if (currentScale > 1.02f) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    val rect = getMappedRect()
                    val atLeftEdge = rect != null && rect.left >= -1f
                    val atRightEdge = rect != null && rect.right <= width + 1f
                    val handoffToPager = abs(dx) > abs(dy) &&
                        ((dx > 0f && atLeftEdge) || (dx < 0f && atRightEdge))
                    if (handoffToPager) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    } else {
                        imgMatrix.postTranslate(dx, dy)
                        fixTranslation()
                        imageMatrix = imgMatrix
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    lastX = event.x
                    lastY = event.y
                } else {
                    val totalDx = event.x - downX
                    val totalDy = event.y - downY
                    if (!isSwipingDown && !isSwipingUp && abs(totalDy) > touchSlop && abs(totalDy) > abs(totalDx) * 1.35f) {
                        if (totalDy > 0f) {
                            isSwipingDown = true
                        } else {
                            isSwipingUp = true
                        }
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (isSwipingDown) {
                        val dragY = totalDy.coerceAtLeast(0f)
                        if (!dismissTicked && dragY >= dismissThresholdPx) {
                            dismissTicked = true
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        } else if (dismissTicked && dragY < dismissThresholdPx) {
                            dismissTicked = false
                        }
                        val progress = (dragY / (dismissThresholdPx * 2f)).coerceIn(0f, 1f)
                        translationY = dragY
                        val s = 1f - progress * 0.14f
                        scaleX = s
                        scaleY = s
                        onSwipeDownProgress?.invoke(progress)
                    } else if (!isSwipingUp) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isSwipingDown) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && translationY >= dismissThresholdPx) {
                        onSwipeDownDismiss?.invoke()
                    } else {
                        cancelSwipeDown()
                    }
                } else if (isSwipingUp && event.actionMasked == MotionEvent.ACTION_UP) {
                    if (downY - event.y >= swipeUpThresholdPx) {
                        onSwipeUp?.invoke()
                    }
                }
                isSwipingUp = false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun cancelSwipeDown() {
        isSwipingDown = false
        val startY = translationY
        val startS = scaleX
        val startProgress = (startY / (dismissThresholdPx * 2f)).coerceIn(0f, 1f)
        swipeResetAnimator?.cancel()
        swipeResetAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                translationY = startY * (1f - f)
                val s = startS + (1f - startS) * f
                scaleX = s
                scaleY = s
                onSwipeDownProgress?.invoke(startProgress * (1f - f))
            }
            start()
        }
    }
}
