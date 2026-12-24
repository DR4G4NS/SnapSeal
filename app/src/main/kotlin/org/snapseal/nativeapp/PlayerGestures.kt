package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.roundToInt

/** Gesture target behind the transport buttons. Brightness is scoped to this
 * window and audio gain to this player, so neither modifies system settings. */
@SuppressLint("ViewConstructor") // Programmatic only, needs the current PlayerScreen.
internal class PlayerGestures(
    private val screen: PlayerScreen,
    private val locked: () -> Boolean,
    private val tap: () -> Unit,
    private val mask: PlayerGestureMask,
    private val zoom: (Boolean) -> Unit
) : View(screen.activity) {
    private enum class Mode { IDLE, SEEK, BRIGHTNESS, VOLUME, SCALE, HOLD }
    private val player get() = screen.player
    private val window get() = screen.activity.window
    private val short = screen.selected.short
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var mode = Mode.IDLE
    private var interrupted = false
    val canPage get() = mode == Mode.IDLE
    private var startX = 0f
    private var startY = 0f
    private var initial = 0L
    private var seek = 0L
    private var brightness = 0f
    private var volume = 0f
    private var speed = 1f
    private var factor = 1f

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (locked()) return performClick()
            if (screen.live || !player.isCurrentMediaItemSeekable || player.duration <= 0) return performClick()
            if (e.x < width * .4f) {
                player.seekBack()
                mask.fastSeek(false)
            } else if (e.x > width * .6f) {
                player.seekForward()
                mask.fastSeek(true)
            } else screen.svc.toggle()
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (!screen.live && !locked() && mode == Mode.IDLE && player.isPlaying) {
                speed = player.playbackParameters.speed
                mode = Mode.HOLD
                player.setPlaybackSpeed(2f)
                mask.message("2×", hold = true)
            }
        }
    })

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            if (locked() || mode == Mode.HOLD) return false
            mask.finishSeek()
            mode = Mode.SCALE
            factor = 1f
            return true
        }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            factor *= detector.scaleFactor
            if (factor > 1.12f || factor < .88f) zoom(factor > 1f)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.uiText(if (short) "Reproducir o pausar" else "Mostrar u ocultar controles")
    }

    override fun performClick(): Boolean {
        super.performClick()
        tap()
        return true
    }

    // Single-tap detection is deferred by GestureDetector, which calls performClick above.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (screen.pip) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) interrupted = false
        if (interrupted) return true
        val dx = event.x - startX
        val dy = event.y - startY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.IDLE
                startX = event.x
                startY = event.y
                initial = player.currentPosition
                seek = initial
            }
            MotionEvent.ACTION_MOVE -> if (!locked() && event.pointerCount == 1) {
                if (mode == Mode.IDLE && maxOf(abs(dx), abs(dy)) > slop) {
                    mode = when {
                        abs(dx) > abs(dy) -> if (screen.live) Mode.IDLE else Mode.SEEK
                        short -> Mode.IDLE // vertical movement is intercepted by the pager
                        startX < width / 2 -> {
                            brightness = window.attributes.screenBrightness.takeIf { it >= 0 }
                                ?: runCatching {
                                    Settings.System.getInt(context.contentResolver,
                                        Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
                                }.getOrDefault(.5f)
                            Mode.BRIGHTNESS
                        }
                        else -> { volume = player.volume; Mode.VOLUME }
                    }
                }
                val change = -dy / height.coerceAtLeast(1)
                when (mode) {
                    Mode.SEEK -> if (player.isCurrentMediaItemSeekable && player.duration > 0) {
                        val delta = dx / width.coerceAtLeast(1) * minOf(180_000L, player.duration)
                        seek = (initial + delta.toLong()).coerceIn(0L, player.duration)
                        mask.seek(seek, player.duration, seek - initial, screen.chapterAt(seek))
                    }
                    Mode.VOLUME -> {
                        player.volume = (volume + change).coerceIn(0f, 1f)
                        mask.level(R.drawable.player_volume, "Volumen", player.volume)
                    }
                    Mode.BRIGHTNESS -> {
                        val adjusted = (brightness + change).coerceIn(.02f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = adjusted }
                        mask.level(R.drawable.player_sun, "Brillo", adjusted)
                    }
                    else -> Unit
                }
            }
            MotionEvent.ACTION_UP -> {
                mask.finishSeek()
                when (mode) {
                    Mode.SEEK -> if (!screen.svc.live && seek != initial && player.isCurrentMediaItemSeekable)
                        player.seekTo(seek)
                    Mode.HOLD -> restoreSpeed()
                    else -> Unit
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                mask.finishSeek()
                restoreSpeed()
            }
        }
        scale.onTouchEvent(event)
        taps.onTouchEvent(event)
        return true
    }

    private fun restoreSpeed() {
        if (mode == Mode.HOLD) {
            player.setPlaybackSpeed(speed)
            mask.clear()
            mode = Mode.IDLE
        }
    }

    fun cancelHold() {
        interrupted = true
        // A sheet, PiP or rotation may interrupt a press without ACTION_UP.
        // Cancel deferred single taps and long presses along with the 2× hold.
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            taps.onTouchEvent(cancel)
            scale.onTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        restoreSpeed()
        mask.finishSeek()
        mode = Mode.IDLE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) cancelHold()
    }

    override fun onDetachedFromWindow() {
        cancelHold()
        super.onDetachedFromWindow()
    }
}
/** Transient, non-interactive overlays never obscure the transport touch targets. */
internal class PlayerGestureMask(
    private val activity: MainActivity, private val frame: PlayerFramePreview? = null
) {
    private val text = activity.label("", 14, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        pad(18, 9)
        background = activity.shape(0xa6000000.toInt(), 22)
    }
    private val icon = activity.icon(R.drawable.player_volume, Color.WHITE)
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(0x66ffffff)
    }
    private val levels = activity.column().apply {
        gravity = Gravity.CENTER
        background = activity.shape(0xb8000000.toInt(), 10)
        put(icon, 30, 30, top = 15)
        put(bar, full, 5, left = 16, top = 10, right = 16, bottom = 16)
    }
    private val position = activity.label("", 15, Color.WHITE, true).apply { gravity = Gravity.CENTER }
    private val delta = activity.label("", 13, yellow).apply { gravity = Gravity.CENTER }
    private val chapter = activity.label("", 12, Color.WHITE, true, 2).apply { gravity = Gravity.CENTER }
    private val progress = activity.column().apply {
        gravity = Gravity.CENTER
        background = activity.shape(0xb8000000.toInt(), 10)
        frame?.let { put(it.view, 120, 75, top = 10) }
        put(chapter, left = 10, top = 12, right = 10)
        put(position, top = 12)
        put(delta, top = 4, bottom = 12)
    }
    private var lastTap = 0L
    private var direction = false
    private var seconds = 0
    private val arrows = activity.row().apply {
        gravity = Gravity.CENTER
        repeat(3) { put(activity.icon(R.drawable.ic_play, Color.WHITE), 12, 15) }
    }
    private val amount = activity.label("", 14, Color.WHITE, true).apply { gravity = Gravity.CENTER }
    private val fast = activity.column().apply {
        gravity = Gravity.CENTER
        background = activity.shape(0x66000000, 48)
        put(arrows)
        put(amount, top = 6)
    }
    val view = FrameLayout(activity).apply {
        place(text, wrap, wrap)
        place(levels, 128, wrap)
        place(progress, 200, wrap)
        place(fast, 94, 94, Gravity.CENTER_VERTICAL or Gravity.END, 10)
        visibility = View.GONE
    }
    private val hide = Runnable { view.visibility = View.GONE }
    private var previewing = false

    private fun show(target: View, timeout: Long = 850) {
        if (target !== progress) finishSeek()
        view.removeCallbacks(hide)
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            child.visibility = if (child === target) View.VISIBLE else View.GONE
        }
        view.visibility = View.VISIBLE
        if (timeout > 0) view.postDelayed(hide, timeout)
    }

    fun message(value: String, hold: Boolean = false) {
        text.text = value
        show(text, if (hold) 0 else 850)
    }

    fun level(resource: Int, name: String, value: Float) {
        icon.setImageResource(resource)
        bar.progress = (value * 1000).roundToInt()
        levels.contentDescription = "${activity.uiText(name)} ${(value * 100).roundToInt()} %"
        show(levels)
    }

    fun seek(current: Long, duration: Long, change: Long, title: String = "") {
        chapter.visibility = if (title.isEmpty()) View.GONE else View.VISIBLE
        if (chapter.text != title) chapter.text = title
        position.text = activity.getString(R.string.player_seek_position, current.playerTime(), duration.playerTime())
        delta.text = activity.getString(if (change < 0) R.string.player_seek_back else R.string.player_seek_forward,
            abs(change).playerTime())
        if (frame != null) {
            val labels = position.lineHeight + delta.lineHeight +
                if (title.isEmpty()) 0 else chapter.lineHeight * 2 + activity.dp(12)
            previewing = frame.seek(current, duration, view.height - labels - activity.dp(46))
        }
        show(progress, if (previewing) 0 else 850)
    }

    fun finishSeek() {
        if (!previewing) return
        previewing = false
        frame?.stop()
        view.removeCallbacks(hide)
        view.postDelayed(hide, 350)
    }

    fun fastSeek(forward: Boolean) {
        val now = SystemClock.uptimeMillis()
        seconds = if (now - lastTap < 950 && direction == forward) seconds + 10 else 10
        direction = forward
        lastTap = now
        val layout = fast.layoutParams as FrameLayout.LayoutParams
        layout.gravity = Gravity.CENTER_VERTICAL or if (forward) Gravity.END else Gravity.START
        fast.layoutParams = layout
        arrows.rotation = if (forward) 0f else 180f
        for (i in 0 until arrows.childCount) {
            val arrow = arrows.getChildAt(i)
            arrow.animate().cancel()
            arrow.alpha = .25f
            arrow.animate().alpha(1f).setStartDelay(i * 80L).setDuration(160).start()
        }
        amount.text = activity.getString(R.string.player_skip_seconds, seconds)
        show(fast)
    }

    fun clear() {
        finishSeek()
        view.removeCallbacks(hide)
        view.visibility = View.GONE
    }
}
