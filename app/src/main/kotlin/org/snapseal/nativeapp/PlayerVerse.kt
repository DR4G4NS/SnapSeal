package org.snapseal.nativeapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import androidx.core.view.isVisible
import kotlin.math.abs

/** The reference's lyric cover carries a tiny four-bar playing indicator.
 * It reflects the player's state and does not capture device audio. */
internal class LyricSpectrum(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rates = intArrayOf(2, 3, 1, 2)

    init {
        isVisible = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled()
        val time = if (animate) (SystemClock.uptimeMillis() % 1500L) / 1500f else 0f
        val step = width / 4f
        val radius = step * .28f
        for (i in rates.indices) {
            val phase = (time * rates[i] + i * .27f + .1f) % 1f
            val top = height * (.08f + abs(phase - .5f) * 1.22f)
            val center = step * (i + .5f)
            canvas.drawRoundRect(center - radius, top, center + radius, height.toFloat(), radius, radius, paint)
        }
        if (animate && isShown && windowVisibility == VISIBLE) postInvalidateDelayed(45L)
    }
}

/** A seek target appears while dragging synchronized lyrics. Returning to the
 * current verse only scrolls the text and leaves the playback clock untouched. */
internal class VersePreview(private val activity: MainActivity, private val choose: (Int?) -> Unit) {
    private var index = -1
    private val stamp = activity.label("", 13, blackInk, true)
    private val words = activity.label("", 13, blackInk)
    private val seek = with(activity) {
        row().apply {
            background = shape(yellow, 18)
            put(icon(R.drawable.ic_play, blackInk), 18, 18, left = 12, right = 6)
            put(stamp, wrap, full, right = 8)
            put(words, 0, full, 1f, right = 12)
            action { if (index >= 0) choose(index) }
        }
    }
    val view = activity.row().apply {
        gravity = Gravity.CENTER_VERTICAL
        put(seek, 0, 36, 1f, left = 16)
        put(activity.buttonIcon(R.drawable.ic_reload, "Volver al verso actual") { choose(null) },
            44, 44, left = 8, right = 8)
        isVisible = false
    }

    fun show(position: Int, line: LyricLine) {
        val ms = line.ms ?: return
        if (index == position) return
        index = position
        stamp.text = ms.playerTime()
        words.text = line.words
        seek.contentDescription = activity.uiFormat("Ir al verso de {0}", stamp.text.toString()) +
            ". " + line.words.take(200)
        view.isVisible = true
    }

    fun hide() {
        index = -1
        view.isVisible = false
    }
}
