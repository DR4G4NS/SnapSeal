package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnLayout
import kotlin.math.abs

internal fun coverDirection(dx: Float, dy: Float, width: Int, density: Float, ms: Long): Int {
    if (!dx.isFinite() || !dy.isFinite() || width <= 0 || abs(dx) <= 1.25f * abs(dy)) return 0
    val threshold = if (ms in 1..230) 34 * density else minOf(width * .30f, 90 * density)
    if (abs(dx) < threshold) return 0
    return if (dx < 0) 1 else -1
}

/** A drawable from the previous page, never an extra network thumbnail. */
internal data class TurningCover(val drawable: Drawable, val direction: Int, val offset: Float)

/**
 * The previous artwork slides out as the new one reaches full size. Dragging
 * never prepares another item before release. A vertical drag belongs to the
 * parent scroll view, and a simple tap continues to open the lyrics.
 */
@SuppressLint("ViewConstructor")
internal class AudioCover(
    private val screen: PlayerScreen, val image: ImageView, turning: TurningCover?,
    private val lyrics: () -> Unit
) : FrameLayout(screen.activity) {
    private val activity = screen.activity
    private val service = screen.svc
    private val item = screen.selected
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var index = service.index
    private var expected = 0
    private var x = 0f
    private var y = 0f
    private var moved = false
    private var dragging = false
    private var scaleTarget = 1f
    private var animation: ValueAnimator? = null
    private var previous: ImageView? = null

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true
        contentDescription = activity.uiText(if (screen.live) "Reproducir o pausar" else "Ver letra")
        image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        place(image)
        if (turning != null) doOnLayout {
            if (isAttachedToWindow && !screen.pip && !screen.showLyrics) animateTurn(turning)
        }
    }

    fun transition(): TurningCover? {
        if (screen.pip || screen.showLyrics || item === service.current || item !in service.queue) return null
        val old = image.drawable?.constantState?.newDrawable(resources)?.mutate() ?: return null
        val delta = service.index - index
        val direction = when {
            expected != 0 -> expected
            delta == 1 -> 1
            delta == -1 -> -1
            index == service.queue.lastIndex && service.index == 0 -> 1
            index == 0 && service.index == service.queue.lastIndex -> -1
            else -> return null
        }
        return TurningCover(old, direction, image.translationX)
    }

    private fun animateTurn(turn: TurningCover) {
        val old = ImageView(activity).apply {
            setImageDrawable(turn.drawable)
            scaleType = image.scaleType
            background = activity.shape(activity.surface, 10)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        previous = old
        val forward = turn.direction > 0
        if (forward) place(old) else addView(old, 0, LayoutParams(full, full))
        val distance = (width + ((parent as? View)?.width ?: width)) / 2f
        fun position(fraction: Float) {
            val top = if (forward) old else image
            val back = if (forward) image else old
            val from = if (forward) turn.offset else -distance
            val to = if (forward) -distance else 0f
            top.translationX = from + (to - from) * fraction
            if (!forward) old.translationX = turn.offset * (1f - fraction)
            val scale = if (forward) .9f + (scaleTarget - .9f) * fraction else 1f - .1f * fraction
            back.scaleX = scale
            back.scaleY = scale
        }
        position(0f)
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { position(it.animatedFraction) }
            doOnEnd { finishTurn() }
        }
        animation?.start()
    }

    private fun finishTurn() {
        animation?.removeAllListeners()
        animation?.cancel()
        animation = null
        previous?.let { removeView(it) }
        previous = null
        image.translationX = 0f
        image.scaleX = scaleTarget
        image.scaleY = scaleTarget
    }

    fun update() {
        if (item !== service.current) return
        index = service.index
        val scale = if (service.loading || service.player.playWhenReady) 1f else .9f
        if (scale == scaleTarget) return
        scaleTarget = scale
        if (animation == null && !dragging) image.animate().scaleX(scale).scaleY(scale).setDuration(300).start()
    }

    fun skip(direction: Int) {
        if (item !== service.current || !activity.isTop(screen.root) || !service.canSkip(direction)) {
            restore()
            return
        }
        expected = direction
        service.advance(direction)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = service.canSkip(-1) || service.canSkip(1)
        if (service.canSkip(-1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (service.canSkip(1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && service.canSkip(1)) {
            skip(1)
            return true
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && service.canSkip(-1)) {
            skip(-1)
            return true
        }
        return super.performAccessibilityAction(action, args)
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (service.current === item && activity.isTop(screen.root)) lyrics()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.x - x
        val dy = event.y - y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = event.x
                y = event.y
                image.animate().cancel()
                finishTurn()
                dragging = false
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                moved = true
                restore()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && maxOf(abs(dx), abs(dy)) > slop) {
                    moved = true
                    dragging = abs(dx) > abs(dy) * 1.25f
                    if (dragging) parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    val distance = if (service.canSkip(if (dx < 0) 1 else -1)) dx else dx * .16f
                    image.translationX = distance.coerceIn(-width.toFloat(), width.toFloat())
                }
            }
            MotionEvent.ACTION_CANCEL -> restore()
            MotionEvent.ACTION_UP -> {
                val direction = coverDirection(dx, dy, width, resources.displayMetrics.density,
                    event.eventTime - event.downTime)
                when {
                    dragging && direction != 0 -> skip(direction)
                    !moved -> performClick()
                    else -> restore()
                }
            }
        }
        return true
    }

    private fun restore() {
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        image.animate().translationX(0f).scaleX(scaleTarget).scaleY(scaleTarget).setDuration(140).start()
    }

    fun suspendWork() {
        if (dragging) parent?.requestDisallowInterceptTouchEvent(false)
        dragging = false
        moved = true
        image.animate().cancel()
        finishTurn()
    }

    override fun onDetachedFromWindow() {
        suspendWork()
        super.onDetachedFromWindow()
    }
}
