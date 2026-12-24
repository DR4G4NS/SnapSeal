package org.snapseal.nativeapp

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keep all adjustments scoped to this player/window. */
@SuppressLint("ViewConstructor") // Gesture surface created with a session, never inflated from XML.
internal class VaultGestures(
    private val owner: MainActivity,
    private val media: LibraryStreamPlayer,
    private val overlay: PlayerGestureMask,
    private val expanded: () -> Boolean,
    private val boostAllowed: () -> Boolean,
    private val tap: () -> Unit
) : View(owner) {
    private enum class Mode { NONE, SEEK, VOLUME, BRIGHTNESS, HOLD }
    private var mode = Mode.NONE
    private var base = 0
    private var preview = 0
    private var initial = 0f
    private val original = owner.window.attributes.screenBrightness
    private val detector = GestureDetector(owner, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            finishHold()
            mode = Mode.NONE
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent) = isAttachedToWindow && performClick()

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!isAttachedToWindow || !media.ready || media.duration <= 0) return false
            if (e.x in width * .35f..width * .65f) media.toggle()
            else jump(e.x > width / 2f)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!isShown || !boostAllowed() || mode != Mode.NONE || !media.playing) return
            if (media.holdDoubleRate()) {
                mode = Mode.HOLD
                overlay.message(VaultRate.DOUBLE.label(owner.uiLanguage), hold = true)
            } else overlay.message(owner.uiText("Esta velocidad no está disponible para este vídeo."))
        }

        override fun onScroll(
            down: MotionEvent?, current: MotionEvent, distanceX: Float, distanceY: Float
        ): Boolean {
            if (down == null || !media.ready || width == 0 || height == 0) return false
            val dx = current.x - down.x
            val dy = down.y - current.y
            if (mode == Mode.NONE) {
                mode = when {
                    abs(dx) >= abs(dy) && media.duration > 0 -> Mode.SEEK
                    !expanded() -> return false
                    down.x >= width / 2f -> Mode.VOLUME
                    else -> Mode.BRIGHTNESS
                }
                base = media.position
                initial = if (mode == Mode.BRIGHTNESS)
                    owner.window.attributes.screenBrightness.takeIf { it >= 0f } ?: runCatching {
                        Settings.System.getInt(owner.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
                    }.getOrDefault(.5f)
                else media.gain
            }
            when (mode) {
                Mode.SEEK -> {
                    val span = minOf(media.duration, 120_000)
                    val delta = (span * (dx / width)).roundToInt()
                    preview = (base.toLong() + delta).coerceIn(0L, media.duration.toLong()).toInt()
                    overlay.seek(preview.toLong(), media.duration.toLong(), (preview - base).toLong())
                }
                Mode.VOLUME -> {
                    media.gain = initial + dy / height
                    overlay.level(R.drawable.player_volume, "Volumen", media.gain)
                }
                Mode.BRIGHTNESS -> {
                    val next = (initial + dy / height).coerceIn(.02f, 1f)
                    owner.window.attributes = owner.window.attributes.apply { screenBrightness = next }
                    overlay.level(R.drawable.player_sun, "Brillo", next)
                }
                Mode.NONE, Mode.HOLD -> return false
            }
            return true
        }
    })

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun jump(forward: Boolean): Boolean {
        if (!isShown || !media.ready || media.duration <= 0) return false
        val delta = if (forward) 10_000L else -10_000L
        val target = (media.position + delta).coerceIn(0L, media.duration.toLong()).toInt()
        if (target == media.position) return false
        media.seek(target)
        overlay.fastSeek(forward)
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Button::class.java.name
        if (!media.ready || media.duration <= 0) return
        info.isScrollable = true
        if (media.position > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, owner.uiText("Retroceder 10 segundos")))
        if (media.position < media.duration) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, owner.uiText("Avanzar 10 segundos")))
    }

    override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> jump(false)
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> jump(true)
        else -> super.performAccessibilityAction(action, args)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_REWIND -> jump(false)
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> jump(true)
        KeyEvent.KEYCODE_SPACE -> performClick()
        else -> super.onKeyDown(keyCode, event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        tap()
        return true
    }

    // GestureDetector invokes performClick from onSingleTapConfirmed. Dispatching
    // another click on ACTION_UP would also toggle playback for double taps.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            reset()
            return true
        }
        detector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (event.actionMasked == MotionEvent.ACTION_UP && mode == Mode.SEEK) media.seek(preview)
            finishHold()
            mode = Mode.NONE
        }
        return true
    }

    fun finishHold() {
        if (mode != Mode.HOLD) return
        mode = Mode.NONE
        overlay.clear()
        media.releaseRate()
    }

    fun reset() {
        finishHold()
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { detector.onTouchEvent(cancel) } finally { cancel.recycle() }
        mode = Mode.NONE
        overlay.clear()
    }

    fun restoreBrightness() {
        if (owner.window.attributes.screenBrightness != original)
            owner.window.attributes = owner.window.attributes.apply { screenBrightness = original }
    }

    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }
}
