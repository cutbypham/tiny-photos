package com.cutbypham.tinyphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.widget.ImageView
import kotlin.math.abs

/** Lightweight pinch/double-tap zoomable ImageView with swipe-down-to-dismiss at 1x. */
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
    private var currentScale = 1f
    private var minScale = 1f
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

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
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
                if (currentScale > 1.05f) {
                    fitToView()
                } else {
                    val target = 2.5f
                    val applied = target / currentScale
                    currentScale = target
                    imgMatrix.postScale(applied, applied, e.x, e.y)
                    fixTranslation()
                    imageMatrix = imgMatrix
                }
                return true
            }
        }
    )

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageBitmap(bm: Bitmap?) {
        super.setImageBitmap(bm)
        post { fitToView() }
    }

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        post { fitToView() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitToView()
    }

    fun resetZoom() {
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        isSwipingDown = false
        fitToView()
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

    private fun fixTranslation() {
        val d = drawable ?: return
        val rect = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        imgMatrix.mapRect(rect)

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
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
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
            MotionEvent.ACTION_MOVE -> {
                if (scaleDetector.isInProgress || event.pointerCount > 1) {
                    if (isSwipingDown) cancelSwipeDown()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isDragging = false
                } else if (currentScale > 1.02f) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    imgMatrix.postTranslate(dx, dy)
                    fixTranslation()
                    imageMatrix = imgMatrix
                    lastX = event.x
                    lastY = event.y
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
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
        animate().translationY(0f).scaleX(1f).scaleY(1f).setDuration(140).start()
        onSwipeDownProgress?.invoke(0f)
    }
}
