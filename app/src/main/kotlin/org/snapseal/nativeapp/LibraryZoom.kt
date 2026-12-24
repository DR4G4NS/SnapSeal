package org.snapseal.nativeapp

import android.content.Context
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import androidx.core.view.ViewCompat

/** Fit first. Translation is measured relative to the centre of the viewport. */
internal class PhotoBounds {
    var factor = 1f
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var width = 0f
    private var height = 0f
    private var naturalWidth = 0f
    private var naturalHeight = 0f
    private val fit get() = minOf(width / naturalWidth, height / naturalHeight)
    val scale get() = factor * fit
    private val limitX get() = ((naturalWidth * scale - width) / 2f).coerceAtLeast(0f)
    private val limitY get() = ((naturalHeight * scale - height) / 2f).coerceAtLeast(0f)
    val left get() = x + (width - naturalWidth * scale) / 2f
    val top get() = y + (height - naturalHeight * scale) / 2f

    fun frame(w: Int, h: Int, imageW: Int, imageH: Int) {
        require(minOf(w, h, imageW, imageH) > 0)
        width = w.toFloat()
        height = h.toFloat()
        naturalWidth = imageW.toFloat()
        naturalHeight = imageH.toFloat()
        pan(0f, 0f)
    }

    fun pan(dx: Float, dy: Float) {
        x = (x + dx).coerceIn(-limitX, limitX)
        y = (y + dy).coerceIn(-limitY, limitY)
    }

    fun zoom(amount: Float, focusX: Float, focusY: Float) {
        if (!amount.isFinite() || amount <= 0f) return
        val previous = factor
        factor = (previous * amount).coerceIn(1f, 5f)
        val relative = 1f - factor / previous
        pan((focusX - width / 2f - x) * relative, (focusY - height / 2f - y) * relative)
        if (factor == 1f) reset()
    }

    fun canPan(direction: Int): Boolean = factor > 1f &&
        if (direction > 0) x > -limitX + .5f else x < limitX - .5f

    fun reset() {
        factor = 1f
        x = 0f
        y = 0f
    }
}

/** Let the parent pager take horizontal gestures at the crop boundary. */
internal class LibraryZoom @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : ImageView(context, attrs) {
    private val bounds = PhotoBounds()
    private val transform = Matrix()
    private var multiple = false
    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            bounds.zoom(detector.scaleFactor, detector.focusX, detector.focusY)
            drawBounds()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent) = if (isAttachedToWindow) performClick() else false
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (bounds.factor > 1f) bounds.reset() else bounds.zoom(2.5f, e.x, e.y)
            drawBounds()
            return true
        }
        override fun onScroll(first: MotionEvent?, next: MotionEvent, dx: Float, dy: Float): Boolean {
            if (multiple || bounds.factor <= 1f) return false
            bounds.pan(-dx, -dy)
            drawBounds()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        ViewCompat.addAccessibilityAction(this, context.uiText("Ampliar imagen")) { _, _ ->
            bounds.zoom(2f, width / 2f, height / 2f)
            drawBounds()
            true
        }
        ViewCompat.addAccessibilityAction(this, context.uiText("Ajustar")) { _, _ ->
            bounds.reset()
            drawBounds()
            true
        }
    }

    fun fitImage() {
        bounds.reset()
        drawBounds()
    }

    private fun drawBounds() {
        val image = drawable ?: return
        if (minOf(width, height, image.intrinsicWidth, image.intrinsicHeight) <= 0) return
        bounds.frame(width, height, image.intrinsicWidth, image.intrinsicHeight)
        transform.setScale(bounds.scale, bounds.scale)
        transform.postTranslate(bounds.left, bounds.top)
        imageMatrix = transform
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawBounds()
    }

    override fun canScrollHorizontally(direction: Int) = drawable != null && bounds.canPan(direction)

    // A tap is dispatched by onSingleTapConfirmed after the double-tap window.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> multiple = false
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiple = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        if (drawable != null) pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
