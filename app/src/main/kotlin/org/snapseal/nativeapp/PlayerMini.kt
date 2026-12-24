package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.media3.common.Player
import kotlin.math.abs

/** The position is relative to the safe content area, including after rotation. */
internal data class MusicAnchor(val right: Boolean = false, val vertical: Float = .68f) {
    fun x(space: Int) = if (right) space.coerceAtLeast(0).toFloat() else 0f
    fun y(top: Int, bottom: Int) = top + vertical.coerceIn(0f, 1f) * (bottom - top).coerceAtLeast(0)

    companion object {
        fun snap(x: Float, space: Int, y: Float, top: Int, bottom: Int): MusicAnchor {
            val ratio = (y - top) / (bottom - top).coerceAtLeast(1)
            return MusicAnchor(x > space / 2f, ratio.coerceIn(0f, 1f))
        }
    }
}

/**
 * An in-app overlay for online music. The compact cover only consumes touches
 * in its own bounds. The expanded controls consume outside taps to collapse.
 */
@SuppressLint("ViewConstructor")
internal class PlayerMini(
    private val activity: MainActivity,
    private val open: (PlaybackService) -> Unit,
    private val queue: () -> Unit,
    private val stop: () -> Unit,
    private val resume: () -> Unit,
    private val forget: () -> Unit,
    initialAnchor: MusicAnchor = MusicAnchor()
) : FrameLayout(activity) {
    private var service: PlaybackService? = null
    private var saved: SavedMusic? = null
    private var entry: PlayEntry? = null
    private var image: String? = null
    var anchor = initialAnchor
        private set
    private var moving = false
    private val topY get() = context.dp(6)
    private val bottomY get() = (height - context.dp(54 + 64)).coerceAtLeast(topY)
    private val spaceX get() = (width - bubble.width).coerceAtLeast(0)
    private var bubbleRight: Boolean? = null
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { expand(false) }
    }

    private inner class Progress : View(activity) {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = resources.displayMetrics.density
            color = yellow
            strokeCap = Paint.Cap.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            val svc = service?.takeIf { it === PlaybackService.instance }
            val player = svc?.player
            val waiting = svc?.loading == true || player?.playbackState == Player.STATE_BUFFERING
            val duration = player?.duration ?: (saved?.entry?.clip?.seconds ?: 0) * 1000L
            val elapsed = player?.currentPosition ?: saved?.positionMs ?: 0L
            val live = svc?.live == true
            stroke.color = if (live) 0xffcf2b35.toInt() else yellow
            val arc = when {
                waiting -> 88f
                live -> 360f
                duration > 0 -> (360f * elapsed / duration).coerceIn(0f, 360f)
                else -> 0f
            }
            val angle = if (waiting) SystemClock.uptimeMillis() % 900 * .4f else -90f
            val inset = stroke.strokeWidth * .5f
            canvas.drawArc(inset, inset, width - inset, height - inset, angle, arc, false, stroke)
            if (isShown && windowVisibility == VISIBLE && (player?.isPlaying == true && !live || waiting))
                postInvalidateDelayed(if (waiting) 32L else 240L)
        }
    }

    private val artwork = FrameLayout(activity)
    private val coverRing = Progress()
    private val playRing = Progress()
    private val notice = activity.icon(R.drawable.ic_info, blackInk).apply {
        background = activity.shape(yellow, 10)
        pad(2, 2)
        isVisible = false
    }
    private val bubble: FrameLayout = object : FrameLayout(activity) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var leftAtDown = 0f
        private var topAtDown = 0f

        init {
            place(artwork, 44, 44)
            place(coverRing, 46, 46)
            place(notice, 20, 20, Gravity.END or Gravity.BOTTOM)
            isClickable = true
            isFocusable = true
            elevation = context.dp(2).toFloat()
        }

        override fun performClick(): Boolean {
            super.performClick()
            val active = service
            if (active != null && active.dataWarning) open(active) else expand(true)
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    downX = event.rawX
                    downY = event.rawY
                    leftAtDown = translationX
                    topAtDown = translationY
                    moving = false
                    isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (maxOf(abs(dx), abs(dy)) > slop) {
                        isPressed = false
                        moving = true
                    }
                    if (moving) {
                        translationX = (leftAtDown + dx).coerceIn(0f, spaceX.toFloat())
                        translationY = (topAtDown + dy).coerceIn(topY.toFloat(), bottomY.toFloat())
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                    isPressed = false
                    if (moving) {
                        moving = false
                        anchor = MusicAnchor.snap(translationX, spaceX, translationY, topY, bottomY)
                        align(animated = true)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
            }
            return true
        }
    }
    private val name = activity.label("", 14, activity.ink, true).apply {
        marquee()
        action { service?.let(open) ?: queue() }
    }
    private val play = activity.buttonIcon(R.drawable.ic_play, "Reproducir") {
        if (saved != null) resume() else service?.toggle()
    }.apply { pad(9, 9) }
    private val count = activity.label("", 10, blackInk, true).apply {
        background = activity.shape(yellow, 8)
        gravity = Gravity.CENTER
        pad(3)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val list = activity.buttonIcon(R.drawable.player_queue, "Cola de reproducción") {
        expand(false)
        queue()
    }.apply { pad(8, 8) }
    private val close = activity.buttonIcon(R.drawable.ic_close, "Detener", activity.soft) {
        expand(false)
        if (saved != null) forget() else stop()
    }
    private val controls = with(activity) {
        row().apply {
            background = shape(page, 22, line)
            elevation = dp(8).toFloat()
            clipToOutline = true
            isClickable = true
            put(name, 0, full, 1f, left = 12, right = 14)
            put(FrameLayout(activity).apply {
                place(play, 40, 40)
                place(playRing, 28, 28)
            }, 40, 44)
            put(FrameLayout(activity).apply {
                place(list, 40, 42)
                place(count, wrap, 16, Gravity.END or Gravity.TOP)
            }, 40, 42)
            put(close, 40, 44, right = 6)
            isVisible = false
        }
    }

    init {
        activity.onBackPressedDispatcher.addCallback(activity, back)
        place(bubble, 57, 54, Gravity.TOP or Gravity.START)
        place(controls, 256, 44, Gravity.TOP or Gravity.START, 8)
        setOnClickListener { expand(false) }
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun align(animated: Boolean = false) {
        if (width == 0 || moving) return
        val x = anchor.x(spaceX)
        val y = anchor.y(topY, bottomY)
        if (bubbleRight != anchor.right) {
            bubbleRight = anchor.right
            val radius = context.dp(28).toFloat()
            bubble.background = activity.shape((activity.page and 0xffffff) or 0x33000000, 0).apply {
                cornerRadii = if (anchor.right) floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
                    else floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
            }
            val extra = context.dp(5)
            bubble.setPadding(if (anchor.right) 0 else extra, 0, if (anchor.right) extra else 0, 0)
        }
        bubble.animate().cancel()
        if (animated) bubble.animate().translationX(x).translationY(y).setDuration(185)
            .setInterpolator(DecelerateInterpolator()).start()
        else {
            bubble.translationX = x
            bubble.translationY = y
        }
        controls.translationX = anchor.x(width - controls.measuredWidth - context.dp(16))
        controls.translationY = y - context.dp(3)
        controls.pivotX = if (anchor.right) controls.measuredWidth.toFloat() else 0f
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) {
            moving = false
            align()
        } else if (controls.isVisible) align()
    }

    private fun expand(show: Boolean) {
        if (show == controls.isVisible) return
        back.isEnabled = show
        controls.animate().cancel()
        controls.isVisible = show
        bubble.isVisible = !show
        isClickable = show
        setBackgroundColor(if (show) 0x33000000 else 0)
        if (show) {
            val params = controls.layoutParams
            params.width = minOf(context.dp(256), (width - context.dp(16)).coerceAtLeast(0))
            controls.layoutParams = params
            align()
            controls.alpha = 0f
            controls.scaleX = .18f
            controls.animate().scaleX(1f).alpha(1f).setDuration(285)
                .setInterpolator(DecelerateInterpolator()).start()
            playRing.invalidate()
        } else {
            align()
            coverRing.invalidate()
        }
    }

    fun show(parent: FrameLayout, active: PlaybackService?, item: PlayEntry, restored: SavedMusic?) {
        service = active
        saved = restored
        if (this.parent !== parent) {
            (this.parent as? ViewGroup)?.removeView(this)
            parent.place(this)
        } else if (parent.indexOfChild(this) < parent.childCount - 1) {
            bringToFront()
        }
        val clip = active?.media?.clip ?: item.clip
        val snapshot = if (active != null) activity.playback.feedSnapshot(item) else null
        val cover = clip?.cover.takeIf { snapshot == null }
        if (entry !== item || image != cover) {
            artwork.removeAllViews()
            artwork.place(activity.playerCover(item, clip, 44, 22, snapshot))
            entry = item
            image = cover
        }
        val warning = when {
            active == null -> null
            active.dataWarning -> activity.getString(R.string.player_data_warning_audio)
            active.waitingForNetwork -> activity.uiText("Sin conexión. Se reanudará si vuelve una red sin límite de datos.")
            active.failure != null -> active.failure?.let(activity::uiText)
            else -> active.player.playerError?.let { activity.uiText(playbackMessage(it.errorCode)) }
        }
        notice.contentDescription = warning
        notice.isVisible = warning != null
        val label = clip?.title ?: item.title
        val title = if (item.live) activity.uiText("EN DIRECTO") + " · " + label else label
        if (name.text.toString() != title || bubble.contentDescription == null) {
            name.text = title
            bubble.contentDescription = activity.uiFormat("Opciones de {0}", title)
        }
        if (active != null) {
            play.playIcon(active)
            close.contentDescription = activity.uiText("Detener")
        } else {
            play.isEnabled = true
            play.tag = null
            play.setImageResource(R.drawable.ic_play)
            play.contentDescription = activity.uiText("Reanudar cola")
            close.contentDescription = activity.uiText("Descartar cola")
        }
        val size = active?.queue?.size ?: checkNotNull(restored).clips.size
        val index = active?.index ?: checkNotNull(restored).selected
        count.text = if (size > 99) "99+" else size.toString()
        list.contentDescription = activity.getString(R.string.player_queue_details, index + 1, size)
        playRing.invalidate()
        coverRing.invalidate()
    }

    fun remove() {
        expand(false)
        bubble.animate().cancel()
        (parent as? ViewGroup)?.removeView(this)
        moving = false
        service = null
        if (saved != null || entry?.recordHistory == false) {
            entry = null
            artwork.removeAllViews()
            image = null
            name.text = ""
            bubble.contentDescription = null
            notice.contentDescription = null
            notice.isVisible = false
        }
        saved = null
    }

    fun dispose() {
        remove()
        back.remove()
    }
}
