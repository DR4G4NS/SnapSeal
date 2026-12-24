package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.animation.doOnEnd
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Thresholds are proportional to the viewport except for a quick flick. */
internal fun shortSwipe(distance: Float, height: Int, density: Float, elapsedMs: Long): Int {
    if (height <= 0 || !distance.isFinite()) return 0
    val threshold = minOf(height * .20f, density * 120)
    val flick = elapsedMs in 1..230 && abs(distance) > density * 32
    if (abs(distance) < threshold && !flick) return 0
    return if (distance < 0) 1 else -1
}

internal fun MainActivity.shortFooter(
    clip: Clip, description: (() -> Unit)? = null, download: (() -> Unit)? = null
) = row().apply {
    background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.TRANSPARENT, 0xb0000000.toInt()))
    val author = clip.author.ifBlank { "SnapSeal" }
    val current = clip.takeIf { description != null }
    put(playerAvatar(author, current?.avatar.orEmpty(), channel = current), 32, 32, left = 16)
    put(label(clip.title, 14, Color.WHITE, lines = 2).apply {
        if (description != null) action(description)
    }, 0, wrap, 1f, left = 16, right = 24)
    val icon = icon(R.drawable.ic_download, Color.WHITE).apply {
        pad(8, 8)
        if (download != null) {
            contentDescription = uiText("Descargar")
            action(download)
        }
    }
    if (!clip.live) put(icon, 40, 40, right = 8)
}

/**
 * Only the settled page owns an ExoPlayer surface. Adjacent pages are static
 * posters, which means a cancelled swipe cannot start a second track or visit.
 */
@SuppressLint("ViewConstructor")
internal class PlayerShortPager(
    private val screen: PlayerScreen,
    private val page: View,
    private val canDrag: () -> Boolean
) : FrameLayout(screen.activity) {
    private val activity = screen.activity
    private val svc = screen.svc
    private val origin = screen.selected
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val density = resources.displayMetrics.density
    private val poster = FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isVisible = false
    }
    private val edge = activity.row().apply {
        gravity = Gravity.CENTER
        background = activity.shape(0xdd171717.toInt(), 24)
        pad(8, 4)
        isVisible = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var firstX = 0f
    private var firstY = 0f
    private var allow = false
    private var dragging = false
    private var neighbor: PlayEntry? = null
    private var direction = 0
    private var animation: ValueAnimator? = null
    private var loading: Job? = null
    private var startPlaying = 0L
    private var nextCheck = 0L

    init {
        setBackgroundColor(Color.BLACK)
        place(page)
        place(poster)
        place(edge, wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 12, 80)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun focused() = isAttachedToWindow && !screen.pip && svc.current === origin &&
        activity.isTop(screen.root) && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = true
        if (svc.canSkip(-1)) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (focused() && animation == null) {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { navigate(1); return true }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { navigate(-1); return true }
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstX = event.x
                firstY = event.y
                allow = focused() && animation == null
                dragging = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> allow = false
            MotionEvent.ACTION_MOVE -> if (allow && event.pointerCount == 1) {
                val dx = abs(event.x - firstX)
                val dy = abs(event.y - firstY)
                if (maxOf(dx, dy) > slop) {
                    allow = false
                    if (dy > dx && canDrag()) {
                        dragging = true
                        if (loading?.isActive != true) edge.isVisible = false
                        drag(event.y - firstY)
                        return true
                    }
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility") // Taps belong to the player or its buttons.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!dragging) return false
        val dy = event.y - firstY
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(dy)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> settle(0)
            MotionEvent.ACTION_UP -> {
                drag(dy)
                settle(shortSwipe(dy, height, density, event.eventTime - event.downTime))
            }
        }
        return true
    }

    private fun drag(distance: Float) {
        val sign = if (distance < 0f) 1 else -1
        val next = svc.queue.getOrNull(svc.index + sign)
        if (direction != sign || neighbor !== next) {
            direction = sign
            neighbor = next
            poster.removeAllViews()
            poster.isVisible = next != null
            if (next != null) {
                val clip = next.clip
                // A swipe on a metered connection never requests even a new thumbnail.
                if (clip == null || next.recordHistory && activity.unmeteredWifi())
                    poster.place(activity.playerCover(next, size = 240, radius = 0))
                else poster.place(activity.icon(R.drawable.ic_video, 0xff404040.toInt()), 76, 76)
                if (clip != null) poster.place(activity.shortFooter(clip), full, 72, Gravity.BOTTOM)
            }
        }
        val limit = height.toFloat()
        val move = if (next == null) (distance * .22f).coerceIn(-limit / 8, limit / 8)
            else distance.coerceIn(-limit, limit)
        translate(move)
    }

    private fun translate(distance: Float) {
        page.translationY = distance
        poster.translationY = distance + direction * height
    }

    private fun settle(request: Int) {
        dragging = false
        val target = neighbor
        val slide = request != 0 && target != null && direction == request
        val end = if (slide) -request * height.toFloat() else 0f
        animation = ValueAnimator.ofFloat(page.translationY, end).apply {
            duration = if (slide) 195 else 145
            interpolator = DecelerateInterpolator()
            addUpdateListener { translate(it.animatedValue as Float) }
            doOnEnd {
                animation = null
                if (request != 0 && focused() && target === svc.queue.getOrNull(svc.index + request))
                    navigate(request)
                if (origin === svc.current) reset()
            }
        }
        animation?.start()
    }

    private fun reset() {
        animation?.removeAllListeners()
        animation?.cancel()
        animation = null
        dragging = false
        allow = false
        direction = 0
        neighbor = null
        page.translationY = 0f
        poster.isVisible = false
        poster.removeAllViews()
    }

    private fun navigate(delta: Int) {
        if (!focused()) return
        if (svc.canSkip(delta)) {
            svc.advance(delta)
            return
        }
        if (delta < 0 || loading?.isActive == true) return
        val source = svc.shortsContinuation
        when {
            source == null -> showEnd()
            activity.unmeteredWifi() -> load(source)
            else -> prompt(null, "Cargar más") { load(source) }
        }
    }

    private fun showEnd() {
        // Going beyond the requested search/channel is always a separate action.
        val title = screen.clip?.title.orEmpty().trim().take(140)
        if (title.isEmpty() || !origin.recordHistory) {
            activity.message("No hay más vídeos")
            return
        }
        prompt("No hay más vídeos", "Relacionados") {
            load(ShortsContinuation(query = title, from = 0))
        }
    }

    private fun prompt(message: String?, button: String, action: () -> Unit) = with(activity) {
        edge.removeAllViews()
        if (message != null) edge.put(uiLabel(message, 12, Color.WHITE, lines = 2), 118, wrap, left = 6)
        edge.put(pill(button) { if (focused()) action() }, wrap, 40)
        edge.put(buttonIcon(R.drawable.ic_close, "Cerrar", Color.WHITE) {
            edge.isVisible = false
        }, 36, 40)
        edge.isVisible = true
    }

    private fun load(source: ShortsContinuation) {
        if (loading?.isActive == true || !focused()) return
        edge.removeAllViews()
        edge.put(activity.spinner(), 30, 30, left = 10, top = 5, right = 10, bottom = 5)
        edge.isVisible = true
        loading = screen.scope.launch {
            try {
                val result = source.nextDistinct(svc.queue.toList()) {
                    if (!focused()) return@nextDistinct ShortPage(emptyList(), null)
                    it.load(activity.app.engine)
                }
                edge.isVisible = false
                if (!focused()) return@launch
                if (svc.appendShorts(origin, result)) {
                    drag(-1f)
                    settle(1)
                } else if (source.from == 0) {
                    activity.message("No hay vídeos relacionados disponibles.")
                } else showEnd()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (focused()) {
                    activity.message(e.userMessage())
                    prompt(null, "Reintentar") { load(source) }
                }
            }
        }
    }

    fun tick() {
        if (!focused()) {
            suspendWork()
            return
        }
        if (!screen.player.isPlaying) {
            startPlaying = 0
            svc.shortPreload.clear()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (startPlaying == 0L) startPlaying = now
        if (now - startPlaying < 1500 || now < nextCheck) return
        nextCheck = now + 1000
        val next = svc.queue.getOrNull(svc.index + 1)
        if (next?.short == true && !next.live && !origin.live && next.recordHistory &&
            origin.recordHistory && activity.unmeteredWifi()) {
            svc.shortPreload.offer(next, activity.app.engine)
        } else svc.shortPreload.clear()
    }

    fun suspendWork() {
        if (animation != null || dragging) reset()
        loading?.cancel()
        loading = null
        edge.isVisible = false
        startPlaying = 0L
        svc.shortPreload.clear()
    }
}
