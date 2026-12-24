package org.snapseal.nativeapp

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.core.view.ViewCompat

internal fun Int.vaultTime() = durationText(coerceAtLeast(0) / 1000).ifBlank { "0:00" }

/** Both control strips use the same player. Scrubbing previews a time, and only
 * the final position is sent to the decoder. Accessibility changes seek directly.
 */
internal class VaultTransport(
    private val owner: MainActivity,
    private val media: LibraryStreamPlayer,
    private val video: Boolean,
    private val expanded: Boolean,
    private val step: (Int) -> Unit,
    private val toggleFull: () -> Unit,
    private val chooseSpeed: () -> Unit,
    private val used: () -> Unit
) {
    private val start = owner.label("0:00", if (expanded) 12 else 10, Color.LTGRAY)
    private val end = owner.label("0:00", if (expanded) 12 else 10, Color.LTGRAY).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }
    private val previous = owner.buttonIcon(R.drawable.player_previous, "Anterior", Color.WHITE) {
        step(-1)
    }
    private val next = owner.buttonIcon(R.drawable.player_next, "Siguiente", Color.WHITE) {
        step(1)
    }
    private val play = owner.buttonIcon(R.drawable.ic_play, "Reproducir",
        if (expanded) Color.WHITE else blackInk) {
        media.toggle()
        used()
    }.apply {
        pad(if (expanded) 10 else 16, if (expanded) 10 else 16)
        background = owner.shape(if (expanded) 0x66000000 else yellow, 34)
    }
    var dragging = false
        private set
    private val seek = SeekBar(owner).apply {
        contentDescription = owner.uiText("Posición de reproducción")
        progressTintList = ColorStateList.valueOf(yellow)
        progressBackgroundTintList = ColorStateList.valueOf(0x55ffffff)
        thumbTintList = ColorStateList.valueOf(yellow)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
                used()
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                media.seek(bar.progress)
                used()
            }
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (user) {
                    start.text = value.vaultTime()
                    if (!dragging) media.seek(value)
                }
            }
        })
    }

    val speed = owner.label("", 14, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        contentDescription = owner.uiText("Velocidad")
        action(chooseSpeed)
    }
    private var shownRate: VaultRate? = null

    private fun fullButton() = owner.buttonIcon(
        if (expanded) R.drawable.player_shrink else R.drawable.player_fullscreen,
        if (expanded) "Salir de pantalla completa" else "Pantalla completa", Color.WHITE, toggleFull)

    private val buttons = owner.row().apply {
        gravity = Gravity.CENTER
        val size = if (expanded) 58 else 66
        if (video && !expanded) put(speed, 52, 48)
        put(previous, 56, 54)
        put(play, size, size, left = if (expanded) 16 else 10, right = if (expanded) 16 else 10)
        put(next, 56, 54)
        if (video && !expanded) put(fullButton(), 46, 46)
    }

    val view: View = with(owner) {
        if (expanded) FrameLayout(owner).apply {
            setBackgroundColor(0x45000000)
            place(buttons, full, 66)
            place(row().apply {
                pad(16)
                put(start, wrap, full)
                put(seek, 0, full, 1f)
                put(end, wrap, full)
                put(fullButton(), 48, 48, left = 4)
            }, full, 56, Gravity.BOTTOM)
        } else column().apply {
            put(seek, full, 36, left = 16, right = 16)
            put(row().apply {
                put(start, 0, full, 1f)
                put(end, 0, full, 1f)
            }, full, 16, left = 32, right = 32)
            put(buttons, full, 70, top = 6, bottom = 12)
        }
    }

    fun update(before: Boolean, after: Boolean) {
        if (video) {
            speed.isEnabled = media.ready
            speed.alpha = if (media.ready) 1f else .35f
            if (shownRate != media.rate) {
                shownRate = media.rate
                val value = media.rate.label(owner.uiLanguage)
                speed.text = value
                speed.setTextColor(if (media.rate == VaultRate.NORMAL) Color.WHITE else yellow)
                ViewCompat.setStateDescription(speed, value)
            }
        }
        previous.isEnabled = before
        previous.alpha = if (before) 1f else .35f
        next.isEnabled = after
        next.alpha = if (after) 1f else .35f
        play.isEnabled = media.ready
        if (play.isActivated != media.playing) {
            play.isActivated = media.playing
            play.setImageResource(if (media.playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = owner.uiText(if (media.playing) "Pausar" else "Reproducir")
        }
        seek.isEnabled = media.ready && media.duration > 0
        if (!dragging) {
            seek.max = media.duration.coerceAtLeast(1)
            seek.progress = media.position
            start.text = media.position.vaultTime()
            end.text = media.duration.vaultTime()
        }
    }
}
