package org.snapseal.nativeapp

import android.graphics.Color
import android.widget.FrameLayout
import android.widget.ImageView

/** The secure VaultScreen owns this bar. It is never attached to the app's
 * regular mini player or shown over another page after the vault closes.
 */
internal class VaultMini(
    private val owner: MainActivity, expand: () -> Unit, toggle: () -> Unit,
    advance: () -> Unit, close: () -> Unit
) {
    val image = ImageView(owner).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    val title = owner.label("", 14, Color.WHITE, true)
    private val play = owner.buttonIcon(R.drawable.ic_play, "Reproducir", Color.WHITE, toggle)
    private val next = owner.buttonIcon(R.drawable.player_next, "Siguiente", Color.WHITE, advance)
    val view = with(owner) {
        row().apply {
            setBackgroundColor(0xff282828.toInt())
            put(row().apply {
                put(FrameLayout(owner).apply {
                    background = shape(0xff383838.toInt(), 4)
                    clipToOutline = true
                    place(icon(R.drawable.ic_music, yellow), 24, 24)
                    place(image)
                }, 48, 48, left = 16)
                put(this@VaultMini.title, 0, full, 1f, left = 16, right = 8)
                contentDescription = uiText("Volver al reproductor")
                action(expand)
            }, 0, full, 1f)
            put(play, 44, 48)
            put(next, 44, 48)
            put(buttonIcon(R.drawable.ic_close, "Cerrar reproductor", Color.LTGRAY, close), 44, 48, right = 8)
        }
    }

    fun update(ready: Boolean, playing: Boolean, after: Boolean) {
        play.isEnabled = ready
        if (play.isActivated != playing) {
            play.isActivated = playing
            play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = owner.uiText(if (playing) "Pausar" else "Reproducir")
        }
        next.isEnabled = after
        next.alpha = if (after) 1f else .35f
    }

    fun clear() {
        image.setImageDrawable(null)
        title.text = ""
    }
}
