package com.example.bandoora

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.min

/** Matrix-based fullscreen image gestures; no additional image or gesture dependency is required. */
class ZoomablePhotoImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatImageView(context, attrs, defStyleAttr) {
    private val matrix = Matrix()
    private val imageBounds = RectF()
    private var relativeScale = PhotoZoomPolicy.MIN_SCALE
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val targetScale = PhotoZoomPolicy.clampScale(relativeScale * detector.scaleFactor)
            val appliedFactor = targetScale / relativeScale
            matrix.postScale(appliedFactor, appliedFactor, detector.focusX, detector.focusY)
            relativeScale = targetScale
            constrainTranslation()
            imageMatrix = matrix
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(event: MotionEvent): Boolean {
            zoomTo(PhotoZoomPolicy.doubleTapTarget(relativeScale), event.x, event.y)
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
    }

    /** Call after a new bitmap is bound, including after a failed/loading state. */
    fun resetZoom() {
        relativeScale = PhotoZoomPolicy.MIN_SCALE
        fitDrawable()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) resetZoom()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return false
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                lastX = event.x
                lastY = event.y
                parent?.requestDisallowInterceptTouchEvent(relativeScale > PhotoZoomPolicy.MIN_SCALE)
            }
            MotionEvent.ACTION_POINTER_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (!scaleDetector.isInProgress && relativeScale > PhotoZoomPolicy.MIN_SCALE && pointerIndex >= 0) {
                    val x = event.getX(pointerIndex)
                    val y = event.getY(pointerIndex)
                    matrix.postTranslate(x - lastX, y - lastY)
                    constrainTranslation()
                    imageMatrix = matrix
                    lastX = x
                    lastY = y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val liftedIndex = event.actionIndex
                if (event.getPointerId(liftedIndex) == activePointerId) {
                    val replacement = if (liftedIndex == 0) 1 else 0
                    if (replacement < event.pointerCount) {
                        activePointerId = event.getPointerId(replacement)
                        lastX = event.getX(replacement)
                        lastY = event.getY(replacement)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun zoomTo(target: Float, focusX: Float, focusY: Float) {
        val bounded = PhotoZoomPolicy.clampScale(target)
        if (bounded == relativeScale) {
            resetZoom()
            return
        }
        val factor = bounded / relativeScale
        matrix.postScale(factor, factor, focusX, focusY)
        relativeScale = bounded
        constrainTranslation()
        imageMatrix = matrix
    }

    private fun fitDrawable() {
        val image = drawable ?: run {
            matrix.reset()
            imageMatrix = matrix
            return
        }
        val viewportWidth = width - paddingLeft - paddingRight
        val viewportHeight = height - paddingTop - paddingBottom
        if (viewportWidth <= 0 || viewportHeight <= 0 || image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0) return
        val fitScale = min(
            viewportWidth.toFloat() / image.intrinsicWidth,
            viewportHeight.toFloat() / image.intrinsicHeight
        )
        matrix.setScale(fitScale, fitScale)
        matrix.postTranslate(
            paddingLeft + (viewportWidth - image.intrinsicWidth * fitScale) / 2f,
            paddingTop + (viewportHeight - image.intrinsicHeight * fitScale) / 2f
        )
        imageMatrix = matrix
    }

    private fun constrainTranslation() {
        val image = drawable ?: return
        imageBounds.set(0f, 0f, image.intrinsicWidth.toFloat(), image.intrinsicHeight.toFloat())
        matrix.mapRect(imageBounds)
        val viewportLeft = paddingLeft.toFloat()
        val viewportTop = paddingTop.toFloat()
        val viewportRight = (width - paddingRight).toFloat()
        val viewportBottom = (height - paddingBottom).toFloat()
        val dx = when {
            imageBounds.width() <= viewportRight - viewportLeft -> (viewportLeft + viewportRight) / 2f - imageBounds.centerX()
            imageBounds.left > viewportLeft -> viewportLeft - imageBounds.left
            imageBounds.right < viewportRight -> viewportRight - imageBounds.right
            else -> 0f
        }
        val dy = when {
            imageBounds.height() <= viewportBottom - viewportTop -> (viewportTop + viewportBottom) / 2f - imageBounds.centerY()
            imageBounds.top > viewportTop -> viewportTop - imageBounds.top
            imageBounds.bottom < viewportBottom -> viewportBottom - imageBounds.bottom
            else -> 0f
        }
        if (dx != 0f || dy != 0f) matrix.postTranslate(dx, dy)
    }
}
